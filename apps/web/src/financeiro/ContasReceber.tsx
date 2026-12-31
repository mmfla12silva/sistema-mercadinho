import {
  ErroApi,
  type BaixaContaReceber,
  type ComprovanteRecebimento,
  type ContaReceber,
  type DivergenciaContaReceber,
  type FaixasAtrasoReceber,
  type MeioRecebimento,
  type NovoRecebimentoContaReceber,
  type NovoTituloDePagamento,
  type OrigemContaReceber,
  type ParcelaContaReceber,
  type ResultadoBaixaContaReceber,
  type ResultadoDivergenciaContaReceber,
  type ResumoContaReceber,
  type SituacaoContaReceber,
  type TransacaoConciliacao,
  type VendaRegistrada,
} from '@mercadinho/contracts';
import { useCallback, useEffect, useMemo, useRef, useState, type FormEvent } from 'react';
import { hojeNaLoja } from '../loja/hoje';
import { Janela } from '../layout/Janela';
import { AvisoListaParcial, buscarTodas, useListaPaginada } from '../layout/listaPaginada';
import { centavosParaCampo, formatarMoeda, lerValorEmCentavos, paraCentavos } from '../pdv/dinheiro';
import { novaChaveOperacao } from '../pdv/venda';

export interface ServicoContasReceber {
  contas: (filtro?: { situacao?: SituacaoContaReceber; origem?: OrigemContaReceber; limite?: number; deslocamento?: number }) => Promise<ResumoContaReceber[]>;
  conta: (id: string) => Promise<ContaReceber>;
  comprovante: (contaId: string, baixaId: string) => Promise<ComprovanteRecebimento>;
  receber: (contaId: string, parcelaId: string, recebimento: NovoRecebimentoContaReceber) => Promise<ResultadoBaixaContaReceber>;
  estornar: (contaId: string, baixaId: string, estorno: { chaveOperacao: string; motivo: string; turnoId?: string }) => Promise<ResultadoBaixaContaReceber>;
  faixasDeAtraso: () => Promise<FaixasAtrasoReceber>;
  /** Vendas que têm um pagamento com esta referência (NSU, autorização ou txid). */
  vendasPorReferencia: (referencia: string) => Promise<VendaRegistrada[]>;
  gerarDePagamento: (titulo: NovoTituloDePagamento) => Promise<ContaReceber>;
  registrarDivergencia: (
    contaId: string,
    parcelaId: string,
    divergencia: { chaveOperacao: string; valorRecebido: number; motivo: string; conciliacaoTransacaoId?: string },
  ) => Promise<ResultadoDivergenciaContaReceber>;
  resolverDivergencia: (contaId: string, divergenciaId: string, resolucao: string) => Promise<ResultadoDivergenciaContaReceber>;
  /** Transações de venda já conciliadas desta venda; ausente quando o perfil não consulta a conciliação. */
  transacoesConciliadas?: (vendaId: string) => Promise<TransacaoConciliacao[]>;
  /** Nome do cliente do título de fiado; ausente quando o perfil não lê o cadastro de clientes (a tela mostra "Cliente cadastrado"). */
  nomeCliente?: (clienteId: string) => Promise<string>;
}

export interface PermissoesContasReceber {
  /** RECEBIVEL_RECEBER ou FINANCEIRO_GERENCIAR. */
  receber: boolean;
  /** ESTORNO_APROVAR. */
  estornar: boolean;
  /** FINANCEIRO_GERENCIAR: gerar título de cartão ou Pix e tratar divergências de liquidação. */
  gerenciar: boolean;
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
  const [faixas, setFaixas] = useState<FaixasAtrasoReceber | null>(null);
  const [nomes, setNomes] = useState<Record<string, string>>({});
  const [ok, setOk] = useState<string | null>(null);
  const [aberta, setAberta] = useState<string | null>(null);
  const [novoTitulo, setNovoTitulo] = useState(false);

  // Em aberto é a lista de trabalho (e dos totais): vem inteira. O histórico cresce sem fim: vem em páginas.
  const fonte = useMemo(() => {
    const base = origem ? { origem } : {};
    if (situacao !== 'EM_ABERTO') {
      return (limite: number, deslocamento: number) =>
        servico.contas({ ...base, ...(situacao === 'TODAS' ? {} : { situacao }), limite, deslocamento });
    }
    const daSituacao = (s: 'ABERTA' | 'PARCIAL') => buscarTodas((limite, deslocamento) => servico.contas({ ...base, situacao: s, limite, deslocamento }));
    return { todas: async () => (await Promise.all([daSituacao('ABERTA'), daSituacao('PARCIAL')])).flat() };
  }, [servico, situacao, origem]);
  const pagina = useListaPaginada(fonte);
  const lista = pagina.lista && [...pagina.lista].sort((a, b) => b.numero - a.numero);
  const erro = pagina.falha ? mensagem(pagina.falha) : null;
  const carregarFaixas = useCallback(() => {
    servico.faixasDeAtraso().then(setFaixas, () => undefined);
  }, [servico]);
  useEffect(carregarFaixas, [carregarFaixas, situacao, origem]);
  const carregar = () => {
    carregarFaixas();
    pagina.recarregar();
  };

  useEffect(() => {
    const buscar = servico.nomeCliente;
    if (!buscar) return;
    const faltam = [...new Set((lista ?? []).map((c) => c.clienteId).filter((id): id is string => !!id && !(id in nomes)))];
    for (const id of faltam) buscar(id).then((n) => setNomes((atual) => ({ ...atual, [id]: n })), () => undefined);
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
        {permissoes.gerenciar && (
          <button
            type="button"
            onClick={() => {
              setNovoTitulo(true);
              setOk(null);
            }}
          >
            Novo título de cartão ou Pix
          </button>
        )}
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
                <span className="gestao__sku">{c.clienteId ? (nomes[c.clienteId] ?? 'Cliente cadastrado') : (c.intermediario ?? c.descricao)}</span>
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
      <AvisoListaParcial pagina={pagina} nome="títulos" />

      {novoTitulo && (
        <NovoTitulo
          servico={servico}
          aoFechar={() => setNovoTitulo(false)}
          aoGerar={(conta) => {
            setNovoTitulo(false);
            setOk(`Título ${conta.numero} gerado para a venda ${conta.vendaNumero}.`);
            carregar();
          }}
        />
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
  const [parcelaDivergencia, setParcelaDivergencia] = useState<string | null>(null);
  const [divergenciaResolvendo, setDivergenciaResolvendo] = useState<string | null>(null);
  const [conciliadas, setConciliadas] = useState<TransacaoConciliacao[]>([]);

  const recarregar = useCallback(() => {
    servico.conta(contaId).then(setConta, (e) => setErro(mensagem(e)));
  }, [servico, contaId]);
  useEffect(recarregar, [recarregar]);

  const vendaDaConta = conta?.vendaId;
  const origemDaConta = conta?.origem;
  useEffect(() => {
    if (!vendaDaConta || origemDaConta === 'FIADO' || !servico.transacoesConciliadas) return;
    servico.transacoesConciliadas(vendaDaConta).then(
      (t) => setConciliadas(t.filter((x) => x.tipo === 'VENDA' && x.status === 'CONCILIADA')),
      () => setConciliadas([]),
    );
  }, [servico, vendaDaConta, origemDaConta]);

  const depois = (texto: string) => {
    setOk(texto);
    setErro(null);
    setParcelaAberta(null);
    setBaixaEstorno(null);
    setParcelaDivergencia(null);
    setDivergenciaResolvendo(null);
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
            {conta.clienteId ? ` · ${nomes[conta.clienteId] ?? 'cliente cadastrado'}` : conta.intermediario ? ` · ${conta.intermediario}` : ''}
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
                {permissoes.gerenciar && (
                  <button type="button" onClick={() => setParcelaDivergencia(parcelaDivergencia === p.id ? null : p.id)}>
                    {parcelaDivergencia === p.id ? 'Cancelar divergência' : `Divergência parcela ${p.numero}`}
                  </button>
                )}
                {parcelaAberta === p.id && (
                  <FormRecebimento servico={servico} conta={conta} parcela={p} turnoId={turnoId} conciliadas={conciliadas} aoReceber={depois} />
                )}
                {parcelaDivergencia === p.id && <FormDivergencia servico={servico} conta={conta} parcela={p} conciliadas={conciliadas} aoRegistrar={depois} />}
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

          {conta.divergencias.length > 0 && (
            <>
              <h3>Divergências de liquidação</h3>
              <ul aria-label="Divergências do título">
                {conta.divergencias.map((d) => (
                  <li key={d.id}>
                    <span>
                      Parcela {conta.parcelas.find((p) => p.id === d.parcelaId)?.numero ?? '?'} · esperado {reais(d.valorEsperado)} · recebido {reais(d.valorRecebido)} ·
                      diferença {reais(d.diferenca)} · {d.motivo} · {d.situacao === 'ABERTA' ? 'aberta' : `resolvida: ${d.resolucao ?? ''}`}
                    </span>{' '}
                    {permissoes.gerenciar && d.situacao === 'ABERTA' && (
                      <button type="button" onClick={() => setDivergenciaResolvendo(divergenciaResolvendo === d.id ? null : d.id)}>
                        {divergenciaResolvendo === d.id ? 'Cancelar resolução' : 'Resolver divergência'}
                      </button>
                    )}
                    {divergenciaResolvendo === d.id && <FormResolucao servico={servico} conta={conta} divergencia={d} aoResolver={depois} />}
                  </li>
                ))}
              </ul>
            </>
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
export function useChavePorConteudo() {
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
  conciliadas,
  aoReceber,
}: {
  servico: ServicoContasReceber;
  conta: ContaReceber;
  parcela: ParcelaContaReceber;
  turnoId: string | null;
  conciliadas: TransacaoConciliacao[];
  aoReceber: (texto: string) => void;
}) {
  const [meio, setMeio] = useState<MeioRecebimento>('DINHEIRO');
  const [valor, setValor] = useState(centavosParaCampo(paraCentavos(parcela.saldo)));
  const [referencia, setReferencia] = useState('');
  const [observacao, setObservacao] = useState('');
  const [transacaoId, setTransacaoId] = useState('');
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);
  const chavePara = useChavePorConteudo();
  const comConciliacao = meio !== 'DINHEIRO' && meio !== 'OUTRO' && meio !== 'TRANSFERENCIA' && conciliadas.length > 0;

  function escolherTransacao(id: string) {
    setTransacaoId(id);
    const t = conciliadas.find((x) => x.id === id);
    if (!t) return;
    setReferencia(t.referenciaExterna);
    setValor(centavosParaCampo(Math.min(paraCentavos(parcela.saldo), paraCentavos(t.valorLiquido))));
  }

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
        chaveOperacao: chavePara(JSON.stringify([parcela.id, meio, centavos, referencia.trim(), observacao.trim(), transacaoId])),
        valor: centavos / 100,
        meio,
        ...(referencia.trim() ? { referenciaExterna: referencia.trim() } : {}),
        ...(meio === 'DINHEIRO' && turnoId ? { turnoId } : {}),
        ...(comConciliacao && transacaoId ? { conciliacaoTransacaoId: transacaoId } : {}),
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
      {comConciliacao && (
        <label>
          Transação conciliada (opcional)
          <select value={transacaoId} onChange={(e) => escolherTransacao(e.target.value)}>
            <option value="">Sem vínculo com a conciliação</option>
            {conciliadas.map((t) => (
              <option key={t.id} value={t.id}>
                {t.referenciaExterna} · líquido {reais(t.valorLiquido)} · {dia(t.dataTransacao)}
              </option>
            ))}
          </select>
        </label>
      )}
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

function FormDivergencia({
  servico,
  conta,
  parcela,
  conciliadas,
  aoRegistrar,
}: {
  servico: ServicoContasReceber;
  conta: ContaReceber;
  parcela: ParcelaContaReceber;
  conciliadas: TransacaoConciliacao[];
  aoRegistrar: (texto: string) => void;
}) {
  const [valor, setValor] = useState('0,00');
  const [motivo, setMotivo] = useState('');
  const [transacaoId, setTransacaoId] = useState('');
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);
  const chavePara = useChavePorConteudo();

  async function enviar(e: FormEvent) {
    e.preventDefault();
    const centavos = lerValorEmCentavos(valor);
    if (centavos === null) return setErro('Valor inválido (ex.: 16,90).');
    if (motivo.trim().length < 3) return setErro('Informe o motivo da divergência (ao menos 3 caracteres).');
    setErro(null);
    setEnviando(true);
    try {
      const r = await servico.registrarDivergencia(conta.id, parcela.id, {
        chaveOperacao: chavePara(JSON.stringify([parcela.id, centavos, motivo.trim(), transacaoId])),
        valorRecebido: centavos / 100,
        motivo: motivo.trim(),
        ...(transacaoId ? { conciliacaoTransacaoId: transacaoId } : {}),
      });
      aoRegistrar(`Divergência registrada na parcela ${parcela.numero}: diferença de ${reais(r.divergencia.diferenca)}. O saldo não foi alterado.`);
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label={`Divergência da parcela ${parcela.numero}`}>
      <p>Esperado: saldo de {reais(parcela.saldo)}. Informe o que chegou de fato. O registro não altera o saldo.</p>
      <label>
        Valor que chegou (R$)
        <input value={valor} onChange={(e) => setValor(e.target.value)} inputMode="decimal" autoComplete="off" />
      </label>
      <label>
        Motivo da divergência
        <input value={motivo} onChange={(e) => setMotivo(e.target.value)} maxLength={200} autoComplete="off" />
      </label>
      {conciliadas.length > 0 && (
        <label>
          Transação do extrato (opcional)
          <select value={transacaoId} onChange={(e) => setTransacaoId(e.target.value)}>
            <option value="">Sem vínculo com a conciliação</option>
            {conciliadas.map((t) => (
              <option key={t.id} value={t.id}>
                {t.referenciaExterna} · líquido {reais(t.valorLiquido)}
              </option>
            ))}
          </select>
        </label>
      )}
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      <div className="gestao__acoes">
        <button type="submit" disabled={enviando}>
          {enviando ? 'Registrando…' : 'Registrar divergência'}
        </button>
      </div>
    </form>
  );
}

function FormResolucao({
  servico,
  conta,
  divergencia,
  aoResolver,
}: {
  servico: ServicoContasReceber;
  conta: ContaReceber;
  divergencia: DivergenciaContaReceber;
  aoResolver: (texto: string) => void;
}) {
  const [resolucao, setResolucao] = useState('');
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);

  async function enviar(e: FormEvent) {
    e.preventDefault();
    if (resolucao.trim().length < 3) return setErro('Informe a decisão tomada (ao menos 3 caracteres).');
    setErro(null);
    setEnviando(true);
    try {
      await servico.resolverDivergencia(conta.id, divergencia.id, resolucao.trim());
      aoResolver('Divergência resolvida.');
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label="Resolver divergência">
      <label>
        Decisão tomada
        <input value={resolucao} onChange={(e) => setResolucao(e.target.value)} maxLength={200} autoComplete="off" />
      </label>
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      <div className="gestao__acoes">
        <button type="submit" disabled={enviando}>
          {enviando ? 'Resolvendo…' : 'Confirmar resolução'}
        </button>
      </div>
    </form>
  );
}

export const hojeIso = () => hojeNaLoja();
/** Soma meses a uma data AAAA-MM-DD, mantendo o dia ou o último dia do mês de destino. */
export function somarMeses(iso: string, meses: number): string {
  const [a, m, d] = iso.split('-').map(Number) as [number, number, number];
  const ultimo = new Date(Date.UTC(a, m - 1 + meses + 1, 0)).getUTCDate();
  return new Date(Date.UTC(a, m - 1 + meses, Math.min(d, ultimo))).toISOString().slice(0, 10);
}
/** Divide `total` (centavos) em `n` partes; o resto vai nas primeiras parcelas. */
export function dividir(total: number, n: number): number[] {
  const base = Math.floor(total / n);
  const resto = total - base * n;
  return Array.from({ length: n }, (_, i) => base + (i < resto ? 1 : 0));
}

const MEIOS_TITULO = ['PIX', 'CARTAO_DEBITO', 'CARTAO_CREDITO'];

function NovoTitulo({ servico, aoFechar, aoGerar }: { servico: ServicoContasReceber; aoFechar: () => void; aoGerar: (conta: ContaReceber) => void }) {
  const [referencia, setReferencia] = useState('');
  const [venda, setVenda] = useState<VendaRegistrada | null>(null);
  const [pagamentoId, setPagamentoId] = useState('');
  const [intermediario, setIntermediario] = useState('');
  const [parcelas, setParcelas] = useState('1');
  const [vencimento, setVencimento] = useState(hojeIso());
  const [taxa, setTaxa] = useState('0,00');
  const [liquidado, setLiquidado] = useState(false);
  const [erro, setErro] = useState<string | null>(null);
  const [ocupado, setOcupado] = useState(false);
  const chavePara = useChavePorConteudo();

  const candidatos = (venda?.pagamentos ?? []).filter((p) => MEIOS_TITULO.includes(p.meio));
  const pagamento = candidatos.find((p) => p.id === pagamentoId) ?? null;

  async function localizar(e: FormEvent) {
    e.preventDefault();
    if (!referencia.trim()) return setErro('Informe a referência do pagamento (NSU, autorização ou txid).');
    setErro(null);
    setOcupado(true);
    try {
      const achadas = await servico.vendasPorReferencia(referencia.trim());
      const v = achadas[0] ?? null;
      setVenda(v);
      const escolhidos = (v?.pagamentos ?? []).filter((p) => MEIOS_TITULO.includes(p.meio));
      setPagamentoId((escolhidos.find((p) => p.referenciaExterna?.toLowerCase() === referencia.trim().toLowerCase()) ?? escolhidos[0])?.id ?? '');
      if (!v) setErro('Nenhuma venda encontrada com essa referência.');
      else if (escolhidos.length === 0) setErro('A venda não tem pagamento em cartão ou Pix.');
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setOcupado(false);
    }
  }

  async function gerar(e: FormEvent) {
    e.preventDefault();
    if (!pagamento) return;
    const n = pagamento.meio === 'CARTAO_CREDITO' ? Number(parcelas) : 1;
    if (!Number.isInteger(n) || n < 1 || n > 12) return setErro('O cartão de crédito aceita de 1 a 12 parcelas.');
    if (intermediario.trim().length < 2) return setErro('Informe o intermediário que paga a loja (adquirente ou PSP).');
    if (!/^\d{4}-\d{2}-\d{2}$/.test(vencimento)) return setErro('Informe a data do primeiro vencimento.');
    // A API aceita título sem taxa (parcela com taxa 0); `lerValorEmCentavos` recusa zero, então ele é tratado aqui.
    const taxaCentavos = /^0{1,7}(?:[.,]0{1,2})?$/.test(taxa.trim()) ? 0 : lerValorEmCentavos(taxa);
    if (taxaCentavos === null) return setErro('Taxa inválida (ex.: 1,50 ou 0,00 quando não há taxa).');
    const brutos = dividir(paraCentavos(pagamento.valor), n);
    const taxas = dividir(taxaCentavos, n);
    if (brutos.some((b, i) => (taxas[i] as number) >= b)) return setErro('A taxa de cada parcela deve ser menor que o valor da parcela.');
    setErro(null);
    setOcupado(true);
    try {
      const conta = await servico.gerarDePagamento({
        pagamentoId: pagamento.id,
        chaveOperacao: chavePara(JSON.stringify([pagamento.id, intermediario.trim(), n, vencimento, taxaCentavos, liquidado])),
        intermediario: intermediario.trim(),
        ...(liquidado ? { liquidado: true, dataLiquidacao: hojeIso() } : {}),
        parcelas: brutos.map((b, i) => ({
          vencimento: somarMeses(vencimento, i),
          valorBruto: b / 100,
          taxa: (taxas[i] as number) / 100,
        })),
      });
      aoGerar(conta);
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setOcupado(false);
    }
  }

  return (
    <Janela titulo="Novo título de cartão ou Pix" aoFechar={aoFechar}>
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      <form className="gestao__form" onSubmit={(e) => void localizar(e)} aria-label="Localizar pagamento">
        <label>
          Referência do pagamento (NSU, autorização ou txid)
          <input value={referencia} onChange={(e) => setReferencia(e.target.value)} autoComplete="off" />
        </label>
        <div className="gestao__acoes">
          <button type="submit" disabled={ocupado}>
            Localizar venda
          </button>
        </div>
      </form>
      {venda && candidatos.length > 0 && (
        <form className="gestao__form" onSubmit={(e) => void gerar(e)} aria-label="Dados do título">
          <p>
            Venda {venda.numero} · total {reais(venda.total)}
          </p>
          <label>
            Pagamento
            <select value={pagamentoId} onChange={(e) => setPagamentoId(e.target.value)}>
              {candidatos.map((p) => (
                <option key={p.id} value={p.id}>
                  {MEIOS[p.meio as MeioRecebimento] ?? p.meio} · {reais(p.valor)}
                  {p.referenciaExterna ? ` · ${p.referenciaExterna}` : ''}
                </option>
              ))}
            </select>
          </label>
          <label>
            Intermediário (adquirente ou PSP)
            <input value={intermediario} onChange={(e) => setIntermediario(e.target.value)} maxLength={40} autoComplete="off" />
          </label>
          {pagamento?.meio === 'CARTAO_CREDITO' && (
            <label>
              Parcelas
              <input value={parcelas} onChange={(e) => setParcelas(e.target.value)} inputMode="numeric" autoComplete="off" />
            </label>
          )}
          <label>
            Primeiro vencimento
            <input type="date" value={vencimento} onChange={(e) => setVencimento(e.target.value)} />
          </label>
          <label>
            Taxa total (R$)
            <input value={taxa} onChange={(e) => setTaxa(e.target.value)} inputMode="decimal" autoComplete="off" />
          </label>
          <label>
            <input type="checkbox" checked={liquidado} onChange={(e) => setLiquidado(e.target.checked)} /> Já liquidado (nasce quitado, sem saldo em aberto)
          </label>
          <div className="gestao__acoes">
            <button type="submit" disabled={ocupado}>
              {ocupado ? 'Gerando…' : 'Gerar título'}
            </button>
          </div>
        </form>
      )}
    </Janela>
  );
}
