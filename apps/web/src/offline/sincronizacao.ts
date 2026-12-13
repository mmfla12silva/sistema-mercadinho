import {
  ErroApi,
  clienteCatalogo,
  clienteEstoque,
  clientePromocoes,
  consultarSessao,
  type NovoAjusteEstoque,
  type SessaoResposta,
  type Produto,
} from '@mercadinho/contracts';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { Armazenamento, Escopo } from './armazenamento';
import { lerCatalogo, sincronizarCatalogo, type ApiCatalogo } from './catalogo';
import { sincronizarPromocoes } from './promocoes';
import { FilaOperacoes, type Enviar, type OperacaoFila } from './fila';

const brl = (n: number) => n.toLocaleString('pt-BR', { maximumFractionDigits: 3 });

export const MOTIVO_PADRAO_CONTAGEM = 'Contagem de estoque pelo app';

export function novaContagem(chaveOperacao: string, produto: Produto, quantidade: number, motivo: string) {
  const dados: NovoAjusteEstoque = {
    chaveOperacao,
    tipo: 'CONTAGEM',
    produtoId: produto.id,
    quantidade,
    motivo: motivo.trim() || MOTIVO_PADRAO_CONTAGEM,
  };
  return { dados, descricao: `Contagem de ${produto.descricao}: ${brl(quantidade)} ${produto.unidade}` };
}

/** Monta o `Enviar` da fila; o texto devolvido é o retorno mostrado ao usuário. */
export function enviadorContagem(api: Pick<ReturnType<typeof clienteEstoque>, 'registrarAjuste'>): Enviar {
  return async (op) => {
    const r = await api.registrarAjuste(op.dados);
    return r.status === 'SEM_DIVERGENCIA'
      ? `Sem divergência (saldo ${brl(r.saldoSistema)})`
      : `Divergência ${r.variacao > 0 ? '+' : ''}${brl(r.variacao)} (sistema ${brl(r.saldoSistema)}), aguardando aprovação`;
  };
}

export interface EstadoSincronizacao {
  sincronizando: boolean;
  pendentes: number;
  comProblema: number;
  ultimaSincronizacao?: string;
  catalogoAtualizadoEm?: string;
  /** Mensagem sobre o último ciclo (sessão revogada, falha de rede...). */
  aviso?: string;
  /** Sessão recusada pela API no último ciclo: nada é enviado até entrar de novo. */
  sessaoInvalida: boolean;
}

export interface Sincronizacao extends EstadoSincronizacao {
  operacoes: readonly OperacaoFila[];
  fila: FilaOperacoes;
  /** Revalida a sessão, envia as pendências e atualiza o catálogo. Só age com a API disponível. */
  sincronizar(): Promise<void>;
}

interface Entrada {
  arm: Armazenamento;
  escopo: Escopo;
  token: string;
  apiUrl: string;
  online: boolean;
  aoFalharRede?: () => void;
  /** Chamada com o perfil e as permissões atuais sempre que a API confirma a sessão (revalidação ao reconectar). */
  aoRevalidar?: (sessao: SessaoResposta) => void;
  /** Injeção para teste. */
  clientes?: {
    catalogo: ApiCatalogo;
    estoque: Pick<ReturnType<typeof clienteEstoque>, 'registrarAjuste'>;
    sessao: () => Promise<unknown>;
    /** Promoções do PDV (CAT-03). Sem ela, a sincronização injetada não as baixa. */
    promocoes?: Parameters<typeof sincronizarPromocoes>[0];
  };
}

/**
 * Orquestra a sincronização do aparelho: ao carregar e ao recuperar a conexão, primeiro valida a sessão
 * (revogação ou perda de permissão valem na hora), depois envia a fila, e só então traz o catálogo atual.
 * A API reconfere a autorização de cada envio; aqui nada é enviado com sessão recusada.
 */
export function useSincronizacao({ arm, escopo, token, apiUrl, online, aoFalharRede, aoRevalidar, clientes }: Entrada): Sincronizacao | null {
  const { lojaId, usuarioId } = escopo;
  const fila = useMemo(() => new FilaOperacoes(arm, { lojaId, usuarioId }), [arm, lojaId, usuarioId]);
  const [pronta, setPronta] = useState(false);
  const [, forcar] = useState(0);
  const [estado, setEstado] = useState<Pick<EstadoSincronizacao, 'sincronizando' | 'aviso' | 'sessaoInvalida' | 'catalogoAtualizadoEm'>>({
    sincronizando: false,
    sessaoInvalida: false,
  });
  const emCurso = useRef(false);
  const revalidarAtual = useRef(aoRevalidar);
  revalidarAtual.current = aoRevalidar;

  useEffect(() => {
    let ativo = true;
    setPronta(false);
    void Promise.all([fila.carregar(), lerCatalogo(arm, { lojaId, usuarioId })]).then(([, catalogo]) => {
      if (!ativo) return;
      setEstado((e) => ({ ...e, catalogoAtualizadoEm: catalogo?.atualizadoEm }));
      setPronta(true);
    });
    const parar = fila.assinar(() => ativo && forcar((n) => n + 1));
    return () => {
      ativo = false;
      parar();
    };
  }, [fila, arm, lojaId, usuarioId]);

  const sincronizar = useCallback(async () => {
    if (emCurso.current) return;
    emCurso.current = true;
    setEstado((e) => ({ ...e, sincronizando: true }));
    try {
      const sessao = clientes?.sessao ?? (() => consultarSessao(token, apiUrl));
      const catalogoApi = clientes?.catalogo ?? clienteCatalogo(lojaId, token, apiUrl);
      const estoque = clientes?.estoque ?? clienteEstoque(lojaId, token, apiUrl);
      try {
        const atual = await sessao();
        if (atual) revalidarAtual.current?.(atual as SessaoResposta);
      } catch (e) {
        if (e instanceof ErroApi && (e.status === 401 || e.status === 403)) {
          setEstado((s) => ({ ...s, sessaoInvalida: true, aviso: 'Sessão encerrada ou revogada. Entre de novo para enviar as pendências.' }));
        } else {
          aoFalharRede?.();
          setEstado((s) => ({ ...s, aviso: 'Sem conexão com o servidor. As pendências continuam salvas neste aparelho.' }));
        }
        return;
      }
      const envio = await fila.sincronizar(enviadorContagem(estoque));
      if (envio.interrompidaPor === 'sessao') {
        setEstado((s) => ({ ...s, sessaoInvalida: true, aviso: 'Sessão encerrada ou revogada. Entre de novo para enviar as pendências.' }));
        return;
      }
      if (envio.interrompidaPor === 'rede') {
        aoFalharRede?.();
        setEstado((s) => ({ ...s, sessaoInvalida: false, aviso: 'A conexão caiu durante o envio. O restante será reenviado.' }));
        return;
      }
      let aviso: string | undefined;
      let catalogoAtualizadoEm: string | undefined;
      try {
        catalogoAtualizadoEm = (await sincronizarCatalogo(catalogoApi, arm, { lojaId, usuarioId })).atualizadoEm;
      } catch (e) {
        aviso = e instanceof ErroApi ? `Catálogo não atualizado: ${e.message}` : 'Catálogo não atualizado: sem conexão.';
      }
      // Promoções vão junto do catálogo, para o PDV aplicar o preço também sem rede. Falha aqui não apaga a lista salva.
      const promocoesApi = clientes ? clientes.promocoes : clientePromocoes(lojaId, token, apiUrl);
      if (promocoesApi) {
        try {
          await sincronizarPromocoes(promocoesApi, arm, { lojaId, usuarioId });
        } catch {
          aviso ??= 'Promoções não atualizadas: o PDV usa a lista salva neste aparelho.';
        }
      }
      setEstado((s) => ({ ...s, sessaoInvalida: false, aviso, catalogoAtualizadoEm: catalogoAtualizadoEm ?? s.catalogoAtualizadoEm }));
    } finally {
      emCurso.current = false;
      setEstado((e) => ({ ...e, sincronizando: false }));
    }
  }, [fila, arm, lojaId, usuarioId, token, apiUrl, aoFalharRede, clientes]);

  // Sincroniza ao ficar pronta e a cada recuperação da conexão.
  useEffect(() => {
    if (pronta && online) void sincronizar();
  }, [pronta, online, sincronizar]);

  if (!pronta) return null;
  const { pendentes, comProblema } = fila.resumo();
  return { ...estado, pendentes, comProblema, ultimaSincronizacao: fila.ultimaSincronizacao, operacoes: fila.listar(), fila, sincronizar };
}
