import { useState } from 'react';
import type { ContingenciaCaixa } from './contingenciaCaixa';
import { classificarOperacoes, type Disponibilidade } from './contingencia';
import { ORIENTACAO, type EstadoVenda, type VendaGuardada } from './filaVendas';

const reais = (centavos: number) => (centavos / 100).toLocaleString('pt-BR', { style: 'currency', currency: 'BRL' });
const hora = (iso: string) => new Date(iso).toLocaleString('pt-BR', { dateStyle: 'short', timeStyle: 'short' });

/** Sempre texto além da cor: o estado nunca depende só de cor ou ícone. */
const ROTULO: Record<Disponibilidade, string> = { PERMITIDA: '✔ Permitida', BLOQUEADA: '✖ Bloqueada', PENDENTE: '⏳ Pendente' };

const ESTADO: Record<EstadoVenda, string> = {
  PENDENTE: '⏳ Aguardando envio',
  ENVIANDO: '⏳ Enviando…',
  ENVIADA: '✔ Enviada',
  CONFLITO: '⚠ Conflito: precisa de decisão',
  PAGAMENTO_INCERTO: '⚠ Pagamento incerto: conferir antes de repetir',
  REJEITADA: '✖ Recusada pela regra da loja',
  SEM_PERMISSAO: '✖ Sem permissão',
  DESCARTADA: '✖ Descartada (com motivo)',
};

const FISCAL: Record<NonNullable<VendaGuardada['fiscal']>['situacao'], string> = {
  NAO_EMITIDO: 'fiscal ainda não emitido',
  AUTORIZADO: 'fiscal autorizado',
  REJEITADO: 'fiscal REJEITADO',
  INCERTO: 'fiscal INCERTO (consulte antes de emitir de novo)',
  NAO_CONFIGURADO: 'fiscal não configurado na loja',
};

interface Props {
  contingencia: ContingenciaCaixa;
  online: boolean;
  turnoAberto: boolean;
  contagensPendentes?: number;
  /** Gerente com CAIXA_AUTORIZAR: só ele descarta uma venda. Quem opera o PDV pode tentar de novo. */
  podeDescartar: boolean;
}

/**
 * Situação do caixa em contingência (PDV-04): o que está permitido, bloqueado e pendente agora, as vendas guardadas
 * neste aparelho e o que fazer com cada ocorrência. Reflete a política da API; não decide nada por conta própria.
 */
export function PainelContingencia({ contingencia: c, online, turnoAberto, contagensPendentes, podeDescartar }: Props) {
  const [descartando, setDescartando] = useState<string | null>(null);
  const [motivo, setMotivo] = useState('');
  const [erro, setErro] = useState<string | null>(null);

  const r = c.resumo;
  const operacoes = classificarOperacoes({
    online,
    politica: c.politica,
    turnoAberto,
    sessaoInvalida: c.sessaoInvalida,
    vendasPendentes: r.pendentes,
    vendasComProblema: r.comProblema,
    contagensPendentes,
  });
  const visiveis = c.vendas.filter((v) => v.estado !== 'ENVIADA' || v.fiscal?.situacao === 'REJEITADO' || v.fiscal?.situacao === 'INCERTO');

  async function tentarDeNovo(v: VendaGuardada) {
    setErro(null);
    await c.fila.tentarDeNovo(v.chaveOperacao);
    if (online) await c.sincronizar();
  }

  async function confirmarDescarte(v: VendaGuardada) {
    setErro(null);
    try {
      await c.fila.descartar(v.chaveOperacao, motivo);
      setDescartando(null);
      setMotivo('');
    } catch (e) {
      setErro(e instanceof Error ? e.message : 'Não foi possível descartar.');
    }
  }

  return (
    <section className="contingencia" aria-label="Contingência do caixa">
      <h2>Contingência do caixa</h2>
      <p role="status" className={online ? 'estado estado--ok' : 'estado estado--alerta'}>
        {online ? '✔ Com conexão com o servidor.' : '⚠ Sem conexão com o servidor: o caixa opera só no que a loja permitiu.'}
        {c.politica === null
          ? ' Este aparelho ainda não recebeu a política de contingência: sem rede, nada é permitido.'
          : ` Política da loja v${c.politica.versao} · terminal ${c.politica.terminal || '—'}.`}
      </p>
      {c.aviso && (
        <p role={c.sessaoInvalida ? 'alert' : 'status'} className={c.sessaoInvalida ? 'estado estado--erro' : 'estado'}>
          {c.aviso}
        </p>
      )}

      <h3>O que o caixa pode fazer agora</h3>
      <ul aria-label="Operações do caixa" className="contingencia__operacoes">
        {operacoes.map((o) => (
          <li key={o.id} data-situacao={o.situacao}>
            <strong>{o.nome}</strong> — {ROTULO[o.situacao]}. <span>{o.motivo}</span>
          </li>
        ))}
      </ul>

      <h3>Vendas deste aparelho</h3>
      <p data-testid="resumo-contingencia">
        {r.pendentes} aguardando envio ({reais(r.valorPendente)}) · {r.comProblema} com problema ({reais(r.valorComProblema)}) · {r.enviadas} enviada(s) ·{' '}
        {r.descartadas} descartada(s) ({reais(r.valorDescartado)})
        {r.fiscalComProblema > 0 ? ` · ${r.fiscalComProblema} com fiscal pendente de tratamento` : ''}
      </p>
      {online && (r.pendentes > 0 || r.comProblema > 0) && (
        <button type="button" className="botao-primario" disabled={c.sincronizando} onClick={() => void c.sincronizar()}>
          {c.sincronizando ? 'Enviando…' : 'Enviar agora'}
        </button>
      )}
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      {visiveis.length === 0 ? (
        <p>Nenhuma venda guardada ou pendente de tratamento.</p>
      ) : (
        <ul aria-label="Vendas de contingência" className="contingencia__vendas">
          {visiveis.map((v) => (
            <li key={v.chaveOperacao} data-estado={v.estado}>
              <p>
                <strong>Contingência nº {v.numeroLocal}</strong> · {reais(v.totalCentavos)} · {v.meios.join(', ')} · terminal {v.terminal} · feita em {hora(v.realizadaEm)}
              </p>
              <p>
                {ESTADO[v.estado]}
                {v.registrada && ` — venda oficial nº ${v.registrada.numero}`}
                {v.estado === 'ENVIADA' && v.fiscal && ` · ${FISCAL[v.fiscal.situacao]}${v.fiscal.motivo ? `: ${v.fiscal.motivo}` : ''}`}
              </p>
              {v.erro && v.estado !== 'ENVIADA' && <p className="estado estado--erro">{v.erro}</p>}
              {v.classe && v.estado !== 'ENVIADA' && v.estado !== 'DESCARTADA' && <p>Como tratar: {ORIENTACAO[v.classe]}</p>}
              {v.estado === 'DESCARTADA' && <p>Motivo: {v.motivoDescarte}</p>}
              {(v.estado === 'CONFLITO' || v.estado === 'PAGAMENTO_INCERTO' || v.estado === 'REJEITADA' || v.estado === 'SEM_PERMISSAO') && (
                <div className="contingencia__acoes">
                  <button type="button" onClick={() => void tentarDeNovo(v)}>
                    Tentar de novo
                  </button>
                  {podeDescartar && (
                    <button type="button" className="botao-perigo" onClick={() => setDescartando(v.chaveOperacao)}>
                      Descartar com motivo
                    </button>
                  )}
                </div>
              )}
              {v.estado === 'ENVIADA' && (v.fiscal?.situacao === 'REJEITADO' || v.fiscal?.situacao === 'INCERTO') && (
                <button type="button" disabled={!online} onClick={() => void c.reemitirFiscal(v.chaveOperacao)}>
                  Consultar/emitir fiscal de novo
                </button>
              )}
              {descartando === v.chaveOperacao && (
                <div className="contingencia__descarte">
                  <label htmlFor={`motivo-${v.chaveOperacao}`}>Motivo do descarte (fica no histórico, com o valor de {reais(v.totalCentavos)})</label>
                  <input id={`motivo-${v.chaveOperacao}`} value={motivo} onChange={(e) => setMotivo(e.target.value)} autoComplete="off" />
                  <button type="button" className="botao-perigo botao-primario" onClick={() => void confirmarDescarte(v)}>
                    Confirmar descarte
                  </button>
                  <button type="button" onClick={() => setDescartando(null)}>
                    Cancelar
                  </button>
                </div>
              )}
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}
