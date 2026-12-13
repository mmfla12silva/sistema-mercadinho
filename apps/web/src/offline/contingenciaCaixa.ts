import {
  ErroApi,
  clienteContingencia,
  clienteFiscal,
  clienteVendas,
  consultarSessao,
  type SituacaoContingencia,
  type TurnoCaixa,
} from '@mercadinho/contracts';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { Armazenamento, Escopo } from './armazenamento';
import { guardarPolitica, lerPoliticaGuardada, lerTurnoGuardado } from './contingencia';
import { FilaVendas, type ApiEnvioVendas, type ResumoVendas, type VendaGuardada } from './filaVendas';

export interface ContingenciaCaixa {
  /** Política da loja guardada na última conexão; `null` se este aparelho nunca a recebeu. */
  politica: SituacaoContingencia | null;
  politicaConsultadaEm?: string;
  vendas: readonly VendaGuardada[];
  resumo: ResumoVendas;
  fila: FilaVendas;
  sincronizando: boolean;
  /** Sessão recusada pela API no último ciclo: nada é enviado até entrar de novo. */
  sessaoInvalida: boolean;
  aviso?: string;
  /** Revalida a sessão, atualiza a política e envia as vendas guardadas. Só age com a API disponível. */
  sincronizar(): Promise<void>;
  /** Busca a política do terminal do turno (ao abrir o caixa com rede). */
  atualizarPolitica(terminal: string): Promise<void>;
  /** Reemite o fiscal de uma venda enviada cujo documento foi rejeitado ou ficou incerto. */
  reemitirFiscal(chave: string): Promise<void>;
  api: ApiEnvioVendas;
}

interface Entrada {
  arm: Armazenamento;
  escopo: Escopo;
  token: string;
  apiUrl: string;
  online: boolean;
  /** Injeção para teste. */
  clientes?: {
    sessao: () => Promise<unknown>;
    situacao: (terminal?: string) => Promise<SituacaoContingencia>;
    envio: ApiEnvioVendas;
  };
}

/**
 * Orquestra a contingência do aparelho: ao reconectar, valida a sessão, atualiza a política e envia as vendas
 * guardadas, em ordem, com a mesma chave de operação (a API não duplica). Sem sessão válida nada é enviado.
 */
export function useContingenciaCaixa({ arm, escopo, token, apiUrl, online, clientes }: Entrada): ContingenciaCaixa | null {
  const { lojaId, usuarioId } = escopo;
  const fila = useMemo(() => new FilaVendas(arm, { lojaId, usuarioId }), [arm, lojaId, usuarioId]);
  const [pronta, setPronta] = useState(false);
  const [, forcar] = useState(0);
  const [politica, setPolitica] = useState<{ situacao: SituacaoContingencia | null; em?: string }>({ situacao: null });
  const [estado, setEstado] = useState<{ sincronizando: boolean; sessaoInvalida: boolean; aviso?: string }>({ sincronizando: false, sessaoInvalida: false });
  const emCurso = useRef(false);

  const api = useMemo<ApiEnvioVendas>(() => {
    if (clientes) return clientes.envio;
    const vendas = clienteVendas(lojaId, token, apiUrl);
    const fiscal = clienteFiscal(lojaId, token, apiUrl);
    return {
      finalizar: (v) => vendas.finalizar(v),
      localizarPorReferencia: (r) => vendas.localizarPorReferencia(r),
      emitirFiscal: (id) => fiscal.emitir(id),
    };
  }, [clientes, lojaId, token, apiUrl]);

  useEffect(() => {
    let ativo = true;
    setPronta(false);
    void Promise.all([fila.carregar(), lerPoliticaGuardada(arm, { lojaId, usuarioId })]).then(([, guardada]) => {
      if (!ativo) return;
      setPolitica({ situacao: guardada?.situacao ?? null, em: guardada?.consultadaEm });
      setPronta(true);
    });
    const parar = fila.assinar(() => ativo && forcar((n) => n + 1));
    return () => {
      ativo = false;
      parar();
    };
  }, [fila, arm, lojaId, usuarioId]);

  const consultarPolitica = useCallback(
    async (terminal?: string) => {
      const situacao = await (clientes?.situacao ?? clienteContingencia(lojaId, token, apiUrl).situacao)(terminal);
      await guardarPolitica(arm, { lojaId, usuarioId }, situacao);
      setPolitica({ situacao, em: new Date().toISOString() });
    },
    [clientes, lojaId, token, apiUrl, arm, usuarioId],
  );

  const atualizarPolitica = useCallback(
    async (terminal: string) => {
      try {
        await consultarPolitica(terminal);
      } catch {
        // Sem rede ou sem permissão de leitura: vale a política já guardada (ou nenhuma).
      }
    },
    [consultarPolitica],
  );

  const sincronizar = useCallback(async () => {
    if (emCurso.current) return;
    emCurso.current = true;
    setEstado((e) => ({ ...e, sincronizando: true }));
    try {
      const sessao = clientes?.sessao ?? (() => consultarSessao(token, apiUrl));
      try {
        await sessao();
      } catch (e) {
        if (e instanceof ErroApi && (e.status === 401 || e.status === 403)) {
          setEstado((s) => ({ ...s, sessaoInvalida: true, aviso: 'Sessão encerrada ou revogada. Entre de novo para enviar as vendas guardadas.' }));
        } else {
          // Quem derruba o estado de conexão é a sondagem da API e a sincronização do aparelho; reportar aqui poderia
          // sobrescrever uma reconexão já confirmada, porque este hook fica pronto depois de ler o armazenamento.
          setEstado((s) => ({ ...s, aviso: 'Sem conexão com o servidor. As vendas continuam guardadas neste aparelho.' }));
        }
        return;
      }
      // A política vale a do terminal do turno guardado; falha ao consultá-la não impede o envio.
      const turno = await lerTurnoGuardado(arm, { lojaId, usuarioId }).catch(() => null);
      if (turno?.terminal) await atualizarPolitica(turno.terminal);
      const envio = await fila.sincronizar(api);
      if (envio.interrompidaPor === 'sessao') {
        setEstado((s) => ({ ...s, sessaoInvalida: true, aviso: 'Sessão encerrada ou revogada. Entre de novo para enviar as vendas guardadas.' }));
        return;
      }
      if (envio.interrompidaPor === 'rede') {
        setEstado((s) => ({ ...s, sessaoInvalida: false, aviso: 'A conexão caiu durante o envio. O restante será reenviado.' }));
        return;
      }
      const r = fila.resumo();
      setEstado((s) => ({
        ...s,
        sessaoInvalida: false,
        aviso: envio.enviadas > 0 || r.comProblema > 0 ? `${envio.enviadas} venda(s) enviada(s)${r.comProblema > 0 ? `; ${r.comProblema} pedem decisão` : ''}.` : undefined,
      }));
    } finally {
      emCurso.current = false;
      setEstado((e) => ({ ...e, sincronizando: false }));
    }
  }, [clientes, token, apiUrl, arm, lojaId, usuarioId, fila, api, atualizarPolitica]);

  // Ao ficar pronta e a cada recuperação da conexão.
  useEffect(() => {
    if (pronta && online) void sincronizar();
  }, [pronta, online, sincronizar]);

  const reemitirFiscal = useCallback((chave: string) => fila.reemitirFiscal(chave, api), [fila, api]);

  if (!pronta) return null;
  return {
    politica: politica.situacao,
    politicaConsultadaEm: politica.em,
    vendas: fila.listar(),
    resumo: fila.resumo(),
    fila,
    ...estado,
    sincronizar,
    atualizarPolitica,
    reemitirFiscal,
    api,
  };
}

export type { TurnoCaixa };
