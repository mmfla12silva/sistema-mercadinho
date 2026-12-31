import {
  ErroApi,
  type BaixaContaPagar,
  type ContaPagar,
  type MeioPagamentoContaPagar,
  type NovaDespesa,
  type NovoPagamentoContaPagar,
  type OrigemContaPagar,
  type ParcelaContaPagar,
  type ResultadoBaixaContaPagar,
  type ResumoContaPagar,
  type SituacaoContaPagar,
} from '@mercadinho/contracts';
import { useCallback, useEffect, useMemo, useState, type FormEvent } from 'react';
import { Janela } from '../layout/Janela';
import { AvisoListaParcial, buscarTodas, useListaPaginada } from '../layout/listaPaginada';
import { centavosParaCampo, formatarMoeda, lerValorEmCentavos, paraCentavos } from '../pdv/dinheiro';
import { dividir, hojeIso, somarMeses, useChavePorConteudo } from './ContasReceber';

export interface ServicoContasPagar {
  contas: (filtro?: { situacao?: SituacaoContaPagar; origem?: OrigemContaPagar; limite?: number; deslocamento?: number }) => Promise<ResumoContaPagar[]>;
  conta: (id: string) => Promise<ContaPagar>;
  pagar: (contaId: string, parcelaId: string, pagamento: NovoPagamentoContaPagar) => Promise<ResultadoBaixaContaPagar>;
  estornar: (contaId: string, baixaId: string, estorno: { chaveOperacao: string; motivo: string }) => Promise<ResultadoBaixaContaPagar>;
  gerarDespesa: (despesa: NovaDespesa) => Promise<ContaPagar>;
}

export interface PermissoesContasPagar {
  /** FINANCEIRO_GERENCIAR: pagar e lançar despesa. */
  gerenciar: boolean;
  /** ESTORNO_APROVAR. */
  estornar: boolean;
}

const mensagem = (e: unknown): string => (e instanceof ErroApi ? e.message : 'Não foi possível concluir. Confira a conexão e tente de novo.');
const reais = (valor: number) => formatarMoeda(paraCentavos(valor));
const dia = (iso: string | null | undefined) => (iso ? iso.slice(0, 10).split('-').reverse().join('/') : '—');

const ORIGENS: Record<OrigemContaPagar, string> = { COMPRA: 'Compra', DESPESA: 'Despesa', ABERTURA: 'Saldo de abertura' };
const SITUACOES: Record<SituacaoContaPagar, string> = { ABERTA: 'Aberta', PARCIAL: 'Parcialmente paga', QUITADA: 'Quitada' };
const MEIOS: Record<MeioPagamentoContaPagar, string> = {
  DINHEIRO: 'Dinheiro',
  PIX: 'Pix',
  TRANSFERENCIA: 'Transferência',
  BOLETO: 'Boleto',
  CARTAO: 'Cartão',
  CHEQUE: 'Cheque',
  OUTRO: 'Outro',
};

type FiltroSituacao = 'EM_ABERTO' | 'TODAS' | SituacaoContaPagar;

/**
 * Contas a pagar (FIN-01): obrigações de compra e despesas, com pagamento por parcela (total ou parcial), estorno e
 * despesa parcelada. A API é a autoridade: saldo, data não futura, período fechado e reenvio idempotente são
 * validados lá. Exige conexão.
 */
export function ContasPagar({ servico, permissoes }: { servico: ServicoContasPagar; permissoes: PermissoesContasPagar }) {
  const [situacao, setSituacao] = useState<FiltroSituacao>('EM_ABERTO');
  const [origem, setOrigem] = useState<OrigemContaPagar | ''>('');
  const [ok, setOk] = useState<string | null>(null);
  const [aberta, setAberta] = useState<string | null>(null);
  const [novaDespesa, setNovaDespesa] = useState(false);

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
  const lista = pagina.lista && [...pagina.lista].sort((a, b) => (a.proximoVencimento ?? '9999').localeCompare(b.proximoVencimento ?? '9999') || b.numero - a.numero);
  const erro = pagina.falha ? mensagem(pagina.falha) : null;
  const carregar = pagina.recarregar;

  const hoje = hojeIso();
  const emAberto = (lista ?? []).filter((c) => c.situacao !== 'QUITADA');
  const totalAberto = emAberto.reduce((s, c) => s + paraCentavos(c.saldo), 0);
  const vencido = emAberto.filter((c) => c.proximoVencimento && c.proximoVencimento.slice(0, 10) < hoje).reduce((s, c) => s + paraCentavos(c.saldo), 0);

  return (
    <section className="gestao" aria-label="Contas a pagar">
      <h2>Contas a pagar</h2>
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
      {lista && (
        <p data-testid="resumo-pagar">
          A pagar: <strong>{formatarMoeda(totalAberto)}</strong> · vencido: <strong>{formatarMoeda(vencido)}</strong>
          {pagina.temMais && ' · somando só as contas carregadas'}
        </p>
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
          <select value={origem} onChange={(e) => setOrigem(e.target.value as OrigemContaPagar | '')}>
            <option value="">Todas</option>
            {(Object.keys(ORIGENS) as OrigemContaPagar[]).map((o) => (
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
              setNovaDespesa(true);
              setOk(null);
            }}
          >
            Nova despesa
          </button>
        )}
      </div>

      {lista === null ? (
        <p>Carregando contas…</p>
      ) : lista.length === 0 ? (
        <p>Nenhuma conta encontrada.</p>
      ) : (
        <ul className="gestao__cartoes" aria-label="Lista de contas">
          {lista.map((c) => {
            const atrasada = c.situacao !== 'QUITADA' && !!c.proximoVencimento && c.proximoVencimento.slice(0, 10) < hoje;
            return (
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
                    Conta {c.numero} · {ORIGENS[c.origem]}
                  </strong>
                  <span className="gestao__sku">{c.fornecedorNome ?? c.descricao}</span>
                  <span className="gestao__preco">Saldo {reais(c.saldo)}</span>
                  <span className="gestao__sku">
                    {c.proximoVencimento ? `vence em ${dia(c.proximoVencimento)}` : 'sem vencimento em aberto'}
                    {atrasada ? ' · em atraso' : ''}
                  </span>
                  <span className={c.situacao === 'QUITADA' ? 'gestao__etiqueta gestao__etiqueta--ok' : 'gestao__etiqueta'}>{SITUACOES[c.situacao]}</span>
                </button>
              </li>
            );
          })}
        </ul>
      )}
      <AvisoListaParcial pagina={pagina} nome="contas" />

      {novaDespesa && (
        <NovaDespesaForm
          servico={servico}
          aoFechar={() => setNovaDespesa(false)}
          aoGerar={(conta) => {
            setNovaDespesa(false);
            setOk(`Despesa ${conta.numero} lançada: ${reais(conta.valorTotal)} em ${conta.parcelas.length} parcela(s).`);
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
  aoFechar,
  aoMudar,
}: {
  servico: ServicoContasPagar;
  contaId: string;
  permissoes: PermissoesContasPagar;
  aoFechar: () => void;
  aoMudar: (texto: string) => void;
}) {
  const [conta, setConta] = useState<ContaPagar | null>(null);
  const [erro, setErro] = useState<string | null>(null);
  const [ok, setOk] = useState<string | null>(null);
  const [parcelaAberta, setParcelaAberta] = useState<string | null>(null);
  const [baixaEstorno, setBaixaEstorno] = useState<string | null>(null);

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
  const estornadas = new Set((conta?.baixas ?? []).filter((b) => b.tipo === 'ESTORNO' && b.baixaOrigemId).map((b) => b.baixaOrigemId as string));
  const hoje = hojeIso();

  return (
    <Janela titulo={conta ? `Conta ${conta.numero}` : 'Conta'} aoFechar={aoFechar}>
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
        !erro && <p>Carregando conta…</p>
      ) : (
        <>
          <p>
            <strong>{conta.descricao}</strong>
            {conta.fornecedorNome ? ` · ${conta.fornecedorNome}` : ''}
          </p>
          <p className="gestao__sku">
            {ORIGENS[conta.origem]}
            {conta.categoria ? ` · ${conta.categoria}` : ''}
            {conta.documentoRef ? ` · doc. ${conta.documentoRef}` : ''}
          </p>
          <p>
            Total {reais(conta.valorTotal)} · pago {reais(conta.valorPago)} · <strong>saldo {reais(conta.saldo)}</strong> · {SITUACOES[conta.situacao]}
          </p>

          <h3>Parcelas</h3>
          <ul className="gestao__cartoes" aria-label="Parcelas">
            {conta.parcelas.map((p) => (
              <li key={p.id} className="gestao__cartao">
                <strong>
                  Parcela {p.numero} · vence em {dia(p.vencimento)}
                </strong>
                <span>
                  {reais(p.valor)} · pago {reais(p.valorPago)} · saldo {reais(p.saldo)}
                </span>
                {p.emAtraso && p.saldo > 0 && <span role="note">Em atraso</span>}
                <span className={p.situacao === 'QUITADA' ? 'gestao__etiqueta gestao__etiqueta--ok' : 'gestao__etiqueta'}>{SITUACOES[p.situacao]}</span>
                {permissoes.gerenciar && p.saldo > 0 && (
                  <div className="gestao__acoes">
                    <button type="button" onClick={() => setParcelaAberta(parcelaAberta === p.id ? null : p.id)}>
                      {parcelaAberta === p.id ? 'Cancelar pagamento' : `Pagar parcela ${p.numero}`}
                    </button>
                  </div>
                )}
                {parcelaAberta === p.id && <FormPagamento servico={servico} conta={conta} parcela={p} hoje={hoje} aoPagar={depois} />}
              </li>
            ))}
          </ul>

          <h3>Pagamentos e estornos</h3>
          {conta.baixas.length === 0 ? (
            <p>Nenhum pagamento registrado.</p>
          ) : (
            <ul className="gestao__cartoes" aria-label="Baixas">
              {conta.baixas.map((b) => (
                <li key={b.id} className="gestao__cartao">
                  <strong>
                    {b.tipo === 'PAGAMENTO' ? 'Pagamento' : 'Estorno'} · {reais(b.valor)}
                  </strong>
                  <span className="gestao__sku">
                    {dia(b.dataEfetiva)}
                    {b.meio ? ` · ${MEIOS[b.meio as MeioPagamentoContaPagar] ?? b.meio}` : ''}
                    {b.observacao ? ` · ${b.observacao}` : ''}
                  </span>
                  {b.tipo === 'PAGAMENTO' && estornadas.has(b.id) && <span className="gestao__etiqueta">Estornado</span>}
                  {permissoes.estornar && b.tipo === 'PAGAMENTO' && !estornadas.has(b.id) && (
                    <div className="gestao__acoes">
                      <button type="button" onClick={() => setBaixaEstorno(baixaEstorno === b.id ? null : b.id)}>
                        {baixaEstorno === b.id ? 'Cancelar estorno' : `Estornar pagamento de ${reais(b.valor)}`}
                      </button>
                    </div>
                  )}
                  {baixaEstorno === b.id && <FormEstorno servico={servico} conta={conta} baixa={b} aoEstornar={depois} />}
                </li>
              ))}
            </ul>
          )}
        </>
      )}
    </Janela>
  );
}

function FormPagamento({
  servico,
  conta,
  parcela,
  hoje,
  aoPagar,
}: {
  servico: ServicoContasPagar;
  conta: ContaPagar;
  parcela: ParcelaContaPagar;
  hoje: string;
  aoPagar: (texto: string) => void;
}) {
  const [valor, setValor] = useState(centavosParaCampo(paraCentavos(parcela.saldo)));
  const [data, setData] = useState(hoje);
  const [meio, setMeio] = useState<MeioPagamentoContaPagar>('PIX');
  const [obs, setObs] = useState('');
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);
  const chavePara = useChavePorConteudo();

  async function enviar(e: FormEvent) {
    e.preventDefault();
    const centavos = lerValorEmCentavos(valor);
    if (centavos === null || centavos <= 0) return setErro('Valor inválido (ex.: 16,90).');
    if (centavos > paraCentavos(parcela.saldo)) return setErro(`O valor passa do saldo da parcela (${reais(parcela.saldo)}).`);
    if (data > hoje) return setErro('A data do pagamento não pode ser futura.');
    setErro(null);
    setEnviando(true);
    try {
      const r = await servico.pagar(conta.id, parcela.id, {
        chaveOperacao: chavePara(JSON.stringify([parcela.id, centavos, data, meio, obs.trim()])),
        valor: centavos / 100,
        dataPagamento: data,
        meio,
        ...(obs.trim() ? { observacao: obs.trim() } : {}),
      });
      aoPagar(`Pagamento de ${reais(r.baixa.valor)} registrado. Saldo da conta: ${reais(r.conta.saldo)}.`);
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label={`Pagamento da parcela ${parcela.numero}`}>
      <label>
        Valor pago (R$)
        <input inputMode="decimal" value={valor} onChange={(e) => setValor(e.target.value)} autoComplete="off" />
      </label>
      <label>
        Data do pagamento
        <input type="date" value={data} max={hoje} onChange={(e) => setData(e.target.value)} />
      </label>
      <label>
        Meio
        <select value={meio} onChange={(e) => setMeio(e.target.value as MeioPagamentoContaPagar)}>
          {(Object.keys(MEIOS) as MeioPagamentoContaPagar[]).map((m) => (
            <option key={m} value={m}>
              {MEIOS[m]}
            </option>
          ))}
        </select>
      </label>
      <label>
        Observação
        <input value={obs} onChange={(e) => setObs(e.target.value)} maxLength={200} autoComplete="off" />
      </label>
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      <div className="gestao__acoes">
        <button type="submit" disabled={enviando}>
          {enviando ? 'Registrando…' : 'Confirmar pagamento'}
        </button>
      </div>
    </form>
  );
}

function FormEstorno({
  servico,
  conta,
  baixa,
  aoEstornar,
}: {
  servico: ServicoContasPagar;
  conta: ContaPagar;
  baixa: BaixaContaPagar;
  aoEstornar: (texto: string) => void;
}) {
  const [motivo, setMotivo] = useState('');
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);
  const chavePara = useChavePorConteudo();

  async function enviar(e: FormEvent) {
    e.preventDefault();
    if (!motivo.trim()) return setErro('Informe o motivo do estorno.');
    setErro(null);
    setEnviando(true);
    try {
      const r = await servico.estornar(conta.id, baixa.id, { chaveOperacao: chavePara(JSON.stringify([baixa.id, motivo.trim()])), motivo: motivo.trim() });
      aoEstornar(`Estorno de ${reais(r.baixa.valor)} registrado. Saldo da conta: ${reais(r.conta.saldo)}.`);
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label={`Estornar pagamento de ${reais(baixa.valor)}`}>
      <p>O pagamento original é preservado; o estorno devolve o valor ao saldo da parcela.</p>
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

function NovaDespesaForm({ servico, aoFechar, aoGerar }: { servico: ServicoContasPagar; aoFechar: () => void; aoGerar: (conta: ContaPagar) => void }) {
  const [descricao, setDescricao] = useState('');
  const [categoria, setCategoria] = useState('');
  const [documento, setDocumento] = useState('');
  const [total, setTotal] = useState('');
  const [parcelas, setParcelas] = useState('1');
  const [primeiro, setPrimeiro] = useState(somarMeses(hojeIso(), 1));
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);
  const chavePara = useChavePorConteudo();

  async function enviar(e: FormEvent) {
    e.preventDefault();
    const centavos = lerValorEmCentavos(total);
    const n = Number(parcelas);
    if (descricao.trim().length < 3) return setErro('Descreva a despesa (ao menos 3 caracteres).');
    if (centavos === null || centavos <= 0) return setErro('Informe o valor total (ex.: 350,00).');
    if (!Number.isInteger(n) || n < 1 || n > 24) return setErro('O número de parcelas deve ser de 1 a 24.');
    if (!primeiro) return setErro('Informe o primeiro vencimento.');
    if (centavos < n) return setErro('O valor é pequeno demais para esse número de parcelas.');
    const partes = dividir(centavos, n);
    const lista = partes.map((v, i) => ({ vencimento: somarMeses(primeiro, i), valor: v / 100 }));
    setErro(null);
    setEnviando(true);
    try {
      const conta = await servico.gerarDespesa({
        chaveOperacao: chavePara(JSON.stringify([descricao.trim(), categoria.trim(), documento.trim(), centavos, n, primeiro])),
        descricao: descricao.trim(),
        ...(categoria.trim() ? { categoria: categoria.trim() } : {}),
        ...(documento.trim() ? { documentoRef: documento.trim() } : {}),
        parcelas: lista,
      });
      aoGerar(conta);
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <Janela titulo="Nova despesa" aoFechar={aoFechar}>
      <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label="Nova despesa">
        <label>
          Descrição
          <input value={descricao} onChange={(e) => setDescricao(e.target.value)} maxLength={120} autoComplete="off" />
        </label>
        <label>
          Categoria
          <input value={categoria} onChange={(e) => setCategoria(e.target.value)} maxLength={60} autoComplete="off" />
        </label>
        <label>
          Documento
          <input value={documento} onChange={(e) => setDocumento(e.target.value)} maxLength={60} autoComplete="off" />
        </label>
        <label>
          Valor total (R$)
          <input inputMode="decimal" value={total} onChange={(e) => setTotal(e.target.value)} autoComplete="off" />
        </label>
        <label>
          Parcelas
          <input inputMode="numeric" value={parcelas} onChange={(e) => setParcelas(e.target.value)} autoComplete="off" />
        </label>
        <label>
          Primeiro vencimento
          <input type="date" value={primeiro} onChange={(e) => setPrimeiro(e.target.value)} />
        </label>
        <p className="gestao__dica">As parcelas vencem a cada mês; o centavo que sobra vai nas primeiras.</p>
        {erro && (
          <p role="alert" className="estado estado--erro">
            ✖ {erro}
          </p>
        )}
        <div className="gestao__acoes">
          <button type="submit" disabled={enviando}>
            {enviando ? 'Lançando…' : 'Lançar despesa'}
          </button>
        </div>
      </form>
    </Janela>
  );
}
