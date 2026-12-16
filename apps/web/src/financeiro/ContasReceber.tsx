import {
  ErroApi,
  type BaixaContaReceber,
  type ComprovanteRecebimento,
  type ContaReceber,
  type FaixasAtrasoReceber,
  type MeioRecebimento,
  type NovoRecebimentoContaReceber,
  type OrigemContaReceber,
  type ParcelaContaReceber,
  type ResultadoBaixaContaReceber,
  type ResumoContaReceber,
  type SituacaoContaReceber,
} from '@mercadinho/contracts';
import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import { Janela } from '../layout/Janela';
import { centavosParaCampo, formatarMoeda, lerValorEmCentavos, paraCentavos } from '../pdv/dinheiro';
import { novaChaveOperacao } from '../pdv/venda';

export interface ServicoContasReceber {
  contas: (filtro?: { situacao?: SituacaoContaReceber; origem?: OrigemContaReceber; limite?: number }) => Promise<ResumoContaReceber[]>;
  conta: (id: string) => Promise<ContaReceber>;
  comprovante: (contaId: string, baixaId: string) => Promise<ComprovanteRecebimento>;
  receber: (contaId: string, parcelaId: string, recebimento: NovoRecebimentoContaReceber) => Promise<ResultadoBaixaContaReceber>;
  estornar: (contaId: string, baixaId: string, estorno: { chaveOperacao: string; motivo: string; turnoId?: string }) => Promise<ResultadoBaixaContaReceber>;
  faixasDeAtraso: () => Promise<FaixasAtrasoReceber>;
  /** Nome do cliente do título de fiado (cadastro de clientes). */
  nomeCliente: (clienteId: string) => Promise<string>;
}

export interface PermissoesContasReceber {
  /** RECEBIVEL_RECEBER ou FINANCEIRO_GERENCIAR. */
  receber: boolean;
  /** ESTORNO_APROVAR. */
  estornar: boolean;
}

const mensagem = (e: unknown): string => (e instanceof ErroApi ? e.message : 'Não foi possível concluir. Confira a conexão e tente de novo.');
const reais = (valor: number) => formatarMoeda(paraCentavos(valor));
/** Data de calendário (AAAA-MM-DD) sem passar pelo fuso: o vencimento não muda de dia na tela. */
const dia = (iso: string | null) => (iso ? iso.slice(0, 10).split('-').reverse().join('/') : '—');
const dataHora = (iso: string) => new Date(iso).toLocaleString('pt-BR', { dateStyle: 'short', timeStyle: 'short' });

const ORIGENS: Record<OrigemContaReceber, string> = { FIADO: 'Fiado', CARTAO: 'Cartão', PIX: 'Pix' };
const SITUACOES: Record<SituacaoContaReceber, string> = { ABERTA: 'Aberta', PARCIAL: 'Parcialmente recebida', QUITADA: 'Quitada' };
const MEIOS: Record<MeioRecebimento, string> = {
  DINHEIRO: 'Dinheiro',
  PIX: 'Pix',
  TRANSFERENCIA: 'Transferência',
  CARTAO_DEBITO: 'Cartão de débito',
  CARTAO_CREDITO: 'Cartão de crédito',
  OUTRO: 'Outro',
};
const EXIGE_REFERENCIA: MeioRecebimento[] = ['PIX', 'CARTAO_DEBITO', 'CARTAO_CREDITO'];

type FiltroSituacao = 'EM_ABERTO' | 'TODAS' | SituacaoContaReceber;

/**
 * Contas a receber (FIN-03): títulos de fiado, cartão e Pix, com a agenda por faixa de atraso, baixa (total ou
 * parcial) e estorno com comprovante. A API é a autoridade: saldo, turno, referência única e reenvio idempotente são
 * validados lá. O recebimento em dinheiro entra no caixa do turno aberto do operador. Exige conexão.
 */
export function ContasReceber({
  servico,
  permissoes,
  turnoId,
}: {
  servico: ServicoContasReceber;
  permissoes: PermissoesContasReceber;
  /** Turno aberto do operador: onde o dinheiro recebido entra (e de onde sai no estorno). */
  turnoId: string | null;
}) {
  const [situacao, setSituacao] = useState<FiltroSituacao>('EM_ABERTO');
  const [origem, setOrigem] = useState<OrigemContaReceber | ''>('');
  const [lista, setLista] = useState<ResumoContaReceber[] | null>(null);
  const [faixas, setFaixas] = useState<FaixasAtrasoReceber | null>(null);
  const [nomes, setNomes] = useState<Record<string, string>>({});
  const [erro, setErro] = useState<string | null>(null);
  const [ok, setOk] = useState<string | null>(null);
  const [aberta, setAberta] = useState<string | null>(null);

  const carregar = useCallback(() => {
    const base = { ...(origem ? { origem } : {}), limite: 100 };
    const pedidos =
      situacao === 'EM_ABERTO'
        ? [servico.contas({ ...base, situacao: 'ABERTA' }), servico.contas({ ...base, situacao: 'PARCIAL' })]
        : [servico.contas({ ...base, ...(situacao === 'TODAS' ? {} : { situacao }) })];
    Promise.all(pedidos).then(
      (r) => {
        setLista(r.flat().sort((a, b) => b.numero - a.numero));
        setErro(null);
      },
      (e) => setErro(mensagem(e)),
    );
    servico.faixasDeAtraso().then(setFaixas, () => undefined);
  }, [servico, situacao, origem]);
  useEffect(carregar, [carregar]);

  useEffect(() => {
    const faltam = [...new Set((lista ?? []).map((c) => c.clienteId).filter((id): id is string => !!id && !(id in nomes)))];
    for (const id of faltam) servico.nomeCliente(id).then((n) => setNomes((atual) => ({ ...atual, [id]: n })), () => undefined);
  }, [lista, nomes, servico]);

  return (
    <section className="gestao" aria-label="Contas a receber">
      <h2>Contas a receber</h2>
      {ok && !aberta && (
        <p role="status" aria-live="polite" className="estado estado--ok">
          ✔ {ok}
        </p>
      )}
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}

      {faixas && (
        <section aria-label="Saldo por faixa de atraso">
          <p data-testid="resumo-receber">
            A receber: <strong>{reais(faixas.saldoTotal)}</strong> · vencido: <strong>{reais(faixas.saldoVencido)}</strong>
          </p>
          <ul className="gestao__cartoes" aria-label="Faixas de atraso">
            {faixas.faixas.map((f) => (
              <li key={f.faixa} className="gestao__cartao">
                <strong>{f.descricao}</strong>
                <span>{reais(f.saldo)}</span>
                <span className="gestao__sku">{f.parcelas} parcela(s)</span>
              </li>
            ))}
          </ul>
        </section>
      )}

      <div className="gestao__barra">
        <label>
          Situação
          <select value={situacao} onChange={(e) => setSituacao(e.target.value as FiltroSituacao)}>
            <option value="EM_ABERTO">Em aberto (abertas e parciais)</option>
            <option value="TODAS">Todas</option>
            <option value="QUITADA">Quitadas</option>
          </select>
        </label>
        <label>
          Origem
          <select value={origem} onChange={(e) => setOrigem(e.target.value as OrigemContaReceber | '')}>
            <option value="">Todas</option>
            {(Object.keys(ORIGENS) as OrigemContaReceber[]).map((o) => (
              <option key={o} value={o}>
                {ORIGENS[o]}
              </option>
            ))}
          </select>
        </label>
        <button type="button" onClick={carregar}>
          Atualizar
        </button>
      </div>

      {lista === null ? (
        <p>Carregando títulos…</p>
      ) : lista.length === 0 ? (
        <p>Nenhum título encontrado.</p>
      ) : (
        <ul className="gestao__cartoes" aria-label="Lista de títulos">
          {lista.map((c) => (
            <li key={c.id}>
              <button
                type="button"
                className="gestao__cartao"
                onClick={() => {
                  setAberta(c.id);
                  setOk(null);
                }}
              >
                <strong>
                  Título {c.numero} · {ORIGENS[c.origem]}
                </strong>
                <span className="gestao__sku">{c.clienteId ? (nomes[c.clienteId] ?? 'Cliente') : (c.intermediario ?? c.descricao)}</span>
                <span className="gestao__preco">Saldo {reais(c.saldo)}</span>
                <span className="gestao__sku">
                  {c.proximoVencimento ? `vence em ${dia(c.proximoVencimento)}` : 'sem vencimento em aberto'}
                  {c.parcelasEmAtraso > 0 ? ` · ${c.parcelasEmAtraso} em atraso` : ''}
                </span>
                <span className={c.situacao === 'QUITADA' ? 'gestao__etiqueta gestao__etiqueta--ok' : 'gestao__etiqueta'}>{SITUACOES[c.situacao]}</span>
              </button>
            </li>
          ))}
        </ul>
      )}

      {aberta && (
        <DetalheConta
          key={aberta}
          servico={servico}
          contaId={aberta}
          permissoes={permissoes}
          turnoId={turnoId}
          nomes={nomes}
          aoFechar={() => setAberta(null)}
          aoMudar={(texto) => {
            setOk(texto);
            carregar();
          }}
        />
      )}
    </section>
  );
}

function DetalheConta({
  servico,
  contaId,
  permissoes,
  turnoId,
  nomes,
  aoFechar,
  aoMudar,
}: {
  servico: ServicoContasReceber;
  contaId: string;
  permissoes: PermissoesContasReceber;
  turnoId: string | null;
  nomes: Record<string, string>;
  aoFechar: () => void;
  aoMudar: (texto: string) => void;
}) {
  const [conta, setConta] = useState<ContaReceber | null>(null);
  const [erro, setErro] = useState<string | null>(null);
  const [ok, setOk] = useState<string | null>(null);
  const [parcelaAberta, setParcelaAberta] = useState<string | null>(null);
  const [baixaEstorno, setBaixaEstorno] = useState<string | null>(null);
  const [comprovante, setComprovante] = useState<ComprovanteRecebimento | null>(null);

  const recarregar = useCallback(() => {
    servico.conta(contaId).then(setConta, (e) => setErro(mensagem(e)));
  }, [servico, contaId]);
  useEffect(recarregar, [recarregar]);

  const depois = (texto: string) => {
    setOk(texto);
    setErro(null);
    setParcelaAberta(null);
    setBaixaEstorno(null);
    recarregar();
    aoMudar(texto);
  };

  async function verComprovante(baixaId: string) {
    setErro(null);
    try {
      setComprovante(await servico.comprovante(contaId, baixaId));
    } catch (e) {
      setErro(mensagem(e));
    }
  }

  const estornadas = new Set((conta?.baixas ?? []).filter((b) => b.tipo === 'ESTORNO' && b.baixaOrigemId).map((b) => b.baixaOrigemId as string));

  return (
    <Janela titulo={conta ? `Título ${conta.numero}` : 'Título'} aoFechar={aoFechar}>
      {ok && (
        <p role="status" aria-live="polite" className="estado estado--ok">
          ✔ {ok}
        </p>
      )}
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      {!conta ? (
        <p>Carregando título…</p>
      ) : (
        <div className="gestao__detalhe">
          <p>
            <strong>
              Título {conta.numero} · {ORIGENS[conta.origem]}
            </strong>{' '}
            · venda {conta.vendaNumero}
            {conta.clienteId ? ` · ${nomes[conta.clienteId] ?? 'cliente'}` : conta.intermediario ? ` · ${conta.intermediario}` : ''}
            {conta.prazoDias ? ` · prazo de ${conta.prazoDias} dias` : ''}
          </p>
          <p data-testid="saldo-titulo">
            Líquido {reais(conta.valorLiquido)} · recebido {reais(conta.valorRecebido)}
            {conta.valorAbatido ? ` · abatido por devolução ${reais(conta.valorAbatido)}` : ''} · <strong>saldo {reais(conta.saldo)}</strong> ·{' '}
            {SITUACOES[conta.situacao]}
          </p>
          {conta.origem === 'FIADO' && conta.saldo > 0 && <p>Enquanto houver saldo, o cliente fica bloqueado para novas vendas. Só a quitação integral libera.</p>}

          <h3>Parcelas</h3>
          <ul aria-label="Parcelas do título">
            {conta.parcelas.map((p) => (
              <li key={p.id}>
                <span>
                  Parcela {p.numero} · vence em {dia(p.vencimento)} · valor {reais(p.valor)} · recebido {reais(p.valorRecebido)} ·{' '}
                  <strong>saldo {reais(p.saldo)}</strong>
                  {p.emAtraso ? ` · ${p.diasAtraso} dia(s) em atraso` : ''}
                </span>{' '}
                {permissoes.receber && p.saldo > 0 && (
                  <button type="button" onClick={() => setParcelaAberta(parcelaAberta === p.id ? null : p.id)}>
                    {parcelaAberta === p.id ? 'Cancelar recebimento' : `Receber parcela ${p.numero}`}
                  </button>
                )}
                {parcelaAberta === p.id && <FormRecebimento servico={servico} conta={conta} parcela={p} turnoId={turnoId} aoReceber={depois} />}
              </li>
            ))}
          </ul>

          <h3>Recebimentos e estornos</h3>
          {conta.baixas.length === 0 ? (
            <p>Nenhum recebimento registrado.</p>
          ) : (
            <ul aria-label="Baixas do título">
              {conta.baixas.map((b) => (
                <li key={b.id}>
                  <span>
                    {b.tipo === 'RECEBIMENTO' ? 'Recebimento' : 'Estorno'} {b.numeroComprovante} · {dia(b.dataEfetiva)} · {reais(b.valor)} · {MEIOS[b.meio]}
                    {b.referenciaExterna ? ` (${b.referenciaExterna})` : ''}
                    {estornadas.has(b.id) ? ' · estornado' : ''}
                  </span>{' '}
                  <button type="button" onClick={() => void verComprovante(b.id)}>
                    Comprovante {b.numeroComprovante}
                  </button>
                  {permissoes.estornar && b.tipo === 'RECEBIMENTO' && !estornadas.has(b.id) && (
                    <button type="button" onClick={() => setBaixaEstorno(baixaEstorno === b.id ? null : b.id)}>
                      {baixaEstorno === b.id ? 'Cancelar estorno' : `Estornar ${b.numeroComprovante}`}
                    </button>
                  )}
                  {baixaEstorno === b.id && <FormEstorno servico={servico} conta={conta} baixa={b} turnoId={turnoId} aoEstornar={depois} />}
                </li>
              ))}
            </ul>
          )}

          {comprovante && (
            <section aria-label="Comprovante" className="estado">
              <h3>
                {comprovante.tipo === 'RECEBIMENTO' ? 'Comprovante de recebimento' : 'Comprovante de estorno'} {comprovante.numero}
              </h3>
              <p>
                Título {comprovante.numeroTitulo} · parcela {comprovante.numeroParcela} · venda {comprovante.vendaNumero}
              </p>
              <p>
                {reais(comprovante.valor)} em {MEIOS[comprovante.meio]} · {dia(comprovante.dataEfetiva)} · operador {comprovante.operadorNome ?? comprovante.operadorId}
              </p>
              <p>
                Saldo da parcela {reais(comprovante.saldoAtualDaParcela)} · saldo do título {reais(comprovante.saldoAtualDoTitulo)} · emitido em{' '}
                {dataHora(comprovante.emitidoEm)}
              </p>
              <button type="button" onClick={() => setComprovante(null)}>
                Fechar comprovante
              </button>
            </section>
          )}
        </div>
      )}
    </Janela>
  );
}

/** Chave de idempotência por tentativa: o reenvio do mesmo conteúdo reaproveita a chave; mudou algo, nasce outra. */
function useChavePorConteudo() {
  const ultima = useRef<{ assinatura: string; chave: string } | null>(null);
  return (assinatura: string) => {
    if (!ultima.current || ultima.current.assinatura !== assinatura) ultima.current = { assinatura, chave: novaChaveOperacao() };
    return ultima.current.chave;
  };
}

function FormRecebimento({
  servico,
  conta,
  parcela,
  turnoId,
  aoReceber,
}: {
  servico: ServicoContasReceber;
  conta: ContaReceber;
  parcela: ParcelaContaReceber;
  turnoId: string | null;
  aoReceber: (texto: string) => void;
}) {
  const [meio, setMeio] = useState<MeioRecebimento>('DINHEIRO');
  const [valor, setValor] = useState(centavosParaCampo(paraCentavos(parcela.saldo)));
  const [referencia, setReferencia] = useState('');
  const [observacao, setObservacao] = useState('');
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);
  const chavePara = useChavePorConteudo();

  async function enviar(e: FormEvent) {
    e.preventDefault();
    const centavos = lerValorEmCentavos(valor);
    if (centavos === null) return setErro('Valor inválido (ex.: 16,90).');
    if (centavos > paraCentavos(parcela.saldo)) return setErro(`O valor passa do saldo da parcela (${reais(parcela.saldo)}).`);
    if (EXIGE_REFERENCIA.includes(meio) && !referencia.trim()) return setErro('Informe a referência (NSU, autorização ou txid).');
    if (meio === 'DINHEIRO' && !turnoId) return setErro('Para receber em dinheiro, abra o caixa: o valor entra no turno aberto do operador.');
    setErro(null);
    setEnviando(true);
    try {
      const resultado = await servico.receber(conta.id, parcela.id, {
        chaveOperacao: chavePara(JSON.stringify([parcela.id, meio, centavos, referencia.trim(), observacao.trim()])),
        valor: centavos / 100,
        meio,
        ...(referencia.trim() ? { referenciaExterna: referencia.trim() } : {}),
        ...(meio === 'DINHEIRO' && turnoId ? { turnoId } : {}),
        ...(observacao.trim() ? { observacao: observacao.trim() } : {}),
      });
      const quitou = resultado.conta.situacao === 'QUITADA';
      aoReceber(
        `Recebimento ${resultado.baixa.numeroComprovante} de ${reais(resultado.baixa.valor)} registrado${resultado.repetido ? ' (já estava registrado)' : ''}. ${
          quitou ? 'Título quitado.' : `Saldo do título: ${reais(resultado.conta.saldo)}.`
        }`,
      );
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label={`Receber parcela ${parcela.numero}`}>
      <label>
        Meio de recebimento
        <select value={meio} onChange={(e) => setMeio(e.target.value as MeioRecebimento)}>
          {(Object.keys(MEIOS) as MeioRecebimento[]).map((m) => (
            <option key={m} value={m}>
              {MEIOS[m]}
            </option>
          ))}
        </select>
      </label>
      <label>
        Valor recebido (R$)
        <input value={valor} onChange={(e) => setValor(e.target.value)} inputMode="decimal" autoComplete="off" />
      </label>
      {meio !== 'DINHEIRO' && (
        <label>
          Referência {EXIGE_REFERENCIA.includes(meio) ? '(NSU, autorização ou txid)' : '(opcional)'}
          <input value={referencia} onChange={(e) => setReferencia(e.target.value)} autoComplete="off" />
        </label>
      )}
      <label>
        Observação (opcional)
        <input value={observacao} onChange={(e) => setObservacao(e.target.value)} maxLength={200} autoComplete="off" />
      </label>
      {meio === 'DINHEIRO' && <p className="gestao__dica">{turnoId ? 'O dinheiro entra no caixa do seu turno aberto.' : 'Sem turno aberto: abra o caixa para receber em dinheiro.'}</p>}
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      <div className="gestao__acoes">
        <button type="submit" disabled={enviando}>
          {enviando ? 'Registrando…' : 'Registrar recebimento'}
        </button>
      </div>
    </form>
  );
}

function FormEstorno({
  servico,
  conta,
  baixa,
  turnoId,
  aoEstornar,
}: {
  servico: ServicoContasReceber;
  conta: ContaReceber;
  baixa: BaixaContaReceber;
  turnoId: string | null;
  aoEstornar: (texto: string) => void;
}) {
  const [motivo, setMotivo] = useState('');
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);
  const chavePara = useChavePorConteudo();

  async function enviar(e: FormEvent) {
    e.preventDefault();
    if (!motivo.trim()) return setErro('Informe o motivo do estorno.');
    if (baixa.meio === 'DINHEIRO' && !turnoId) return setErro('Para estornar um recebimento em dinheiro, abra o caixa: o valor sai do turno aberto do operador.');
    setErro(null);
    setEnviando(true);
    try {
      const resultado = await servico.estornar(conta.id, baixa.id, {
        chaveOperacao: chavePara(JSON.stringify([baixa.id, motivo.trim()])),
        motivo: motivo.trim(),
        ...(baixa.meio === 'DINHEIRO' && turnoId ? { turnoId } : {}),
      });
      aoEstornar(
        `Estorno ${resultado.baixa.numeroComprovante} de ${reais(resultado.baixa.valor)} registrado. Saldo do título: ${reais(resultado.conta.saldo)}${
          conta.origem === 'FIADO' ? '; o cliente volta a ficar bloqueado' : ''
        }.`,
      );
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label={`Estornar recebimento ${baixa.numeroComprovante}`}>
      <p>
        Estornar {reais(baixa.valor)} recebido em {MEIOS[baixa.meio]}: o saldo volta ao título.
      </p>
      <label>
        Motivo do estorno
        <input value={motivo} onChange={(e) => setMotivo(e.target.value)} maxLength={200} autoComplete="off" />
      </label>
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      <div className="gestao__acoes">
        <button type="submit" disabled={enviando}>
          {enviando ? 'Estornando…' : 'Confirmar estorno'}
        </button>
      </div>
    </form>
  );
}
