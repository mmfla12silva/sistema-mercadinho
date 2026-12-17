import { ErroApi, type ApuracaoFinanceira, type FluxoCaixa } from '@mercadinho/contracts';
import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { formatarMoeda, paraCentavos } from '../pdv/dinheiro';
import { Fechamento, type PermissoesFechamento, type ServicoFechamento } from './Fechamento';

export interface ServicoFinanceiro {
  apurar: (de: string, ate: string) => Promise<ApuracaoFinanceira>;
  fluxoCaixa: (periodo: { de?: string; ate?: string }) => Promise<FluxoCaixa>;
  /** Fechamento, critério de custo e classificação de despesas; sem ele a tela fica só de leitura. */
  fechamento?: ServicoFechamento;
}

const SEM_PERMISSOES: PermissoesFechamento = { fechar: false, reabrir: false, classificar: false };

const reais = (valor: number) => formatarMoeda(paraCentavos(valor));
const dia = (d: Date) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
const dataCurta = (iso: string) => iso.split('-').reverse().join('/');
const mensagem = (e: unknown): string =>
  e instanceof ErroApi ? e.message : 'Não foi possível consultar o financeiro. Confira a conexão e tente de novo.';

/** Padrão: do primeiro dia do mês até hoje. */
function periodoInicial() {
  const hoje = new Date();
  return { de: dia(new Date(hoje.getFullYear(), hoje.getMonth(), 1)), ate: dia(hoje) };
}

/**
 * Financeiro (UX-03): resultado por competência separado do fluxo realizado de caixa, despesas por categoria e
 * saídas por dia, mais o fechamento do período (`Fechamento`) quando o serviço o oferece; a API decide a permissão por loja. Custo, lucro e resultado só aparecem
 * quando há critério de custo definido; do contrário a tela informa a fonte indisponível, sem inventar valor.
 */
export function Financeiro({ servico, permissoes = SEM_PERMISSOES }: { servico: ServicoFinanceiro; permissoes?: PermissoesFechamento }) {
  const inicial = periodoInicial();
  const [de, setDe] = useState(inicial.de);
  const [ate, setAte] = useState(inicial.ate);
  const [periodo, setPeriodo] = useState(inicial);
  const [apuracao, setApuracao] = useState<ApuracaoFinanceira | null>(null);
  const [fluxo, setFluxo] = useState<FluxoCaixa | null>(null);
  const [erro, setErro] = useState<string | null>(null);
  const [fluxoIndisponivel, setFluxoIndisponivel] = useState<string | null>(null);
  const [carregando, setCarregando] = useState(true);

  /** `silencioso` recarrega sem esconder a tela: ações do fechamento não podem perder o detalhe aberto nem o aviso. */
  const carregar = useCallback((silencioso: boolean) => {
    if (!silencioso) setCarregando(true);
    setErro(null);
    setFluxoIndisponivel(null);
    Promise.allSettled([servico.apurar(periodo.de, periodo.ate), servico.fluxoCaixa(periodo)]).then(([a, f]) => {
      if (a.status === 'fulfilled') setApuracao(a.value);
      else {
        setApuracao(null);
        setErro(mensagem(a.reason));
      }
      if (f.status === 'fulfilled') setFluxo(f.value);
      else {
        setFluxo(null);
        setFluxoIndisponivel(mensagem(f.reason));
      }
      setCarregando(false);
    });
  }, [servico, periodo]);
  useEffect(() => carregar(false), [carregar]);

  function aplicar(e: FormEvent) {
    e.preventDefault();
    if (!de || !ate) return setErro('Informe as datas inicial e final.');
    if (ate < de) return setErro('A data final não pode ser anterior à inicial.');
    setPeriodo({ de, ate });
  }

  const c = apuracao?.competencia;
  const cx = apuracao?.caixa;
  const semCusto = !!apuracao && (!apuracao.criterioCusto || c?.resultado === null);

  return (
    <section className="gestao" aria-label="Financeiro">
      <h2>Financeiro</h2>
      <form className="gestao__barra" onSubmit={aplicar} aria-label="Período do financeiro">
        <label>
          De
          <input type="date" value={de} onChange={(e) => setDe(e.target.value)} />
        </label>
        <label>
          Até
          <input type="date" value={ate} onChange={(e) => setAte(e.target.value)} />
        </label>
        <button type="submit">Consultar</button>
      </form>
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}{' '}
          <button type="button" onClick={() => carregar(false)}>
            Tentar de novo
          </button>
        </p>
      )}
      {carregando && !erro && <p role="status">Carregando financeiro…</p>}
      {!carregando && apuracao && c && cx && (
        <>
          <p>
            Período de {dataCurta(apuracao.de)} a {dataCurta(apuracao.ate)}.
          </p>
          <div className="gestao__duas">
            <section aria-label="Resultado por competência">
              <h3>Resultado por competência</h3>
              <table className="gestao__tabela">
                <tbody>
                  <tr><th scope="row">Vendas</th><td className="num">{reais(c.vendas)}</td></tr>
                  <tr><th scope="row">Devoluções</th><td className="num">{reais(c.devolucoes)}</td></tr>
                  <tr><th scope="row">Receita líquida</th><td className="num">{reais(c.receitaLiquida)}</td></tr>
                  <tr><th scope="row">Custo da mercadoria</th><td className="num">{c.custoMercadoria === null ? 'Indisponível' : reais(c.custoMercadoria)}</td></tr>
                  <tr><th scope="row">Lucro bruto</th><td className="num">{c.lucroBruto === null ? 'Indisponível' : reais(c.lucroBruto)}</td></tr>
                  <tr><th scope="row">Despesas</th><td className="num">{reais(c.totalDespesas)}</td></tr>
                  <tr><th scope="row">Resultado gerencial</th><td className="num">{c.resultado === null ? 'Indisponível' : reais(c.resultado)}</td></tr>
                </tbody>
              </table>
              {semCusto && (
                <p role="status" className="estado estado--alerta">
                  ⚠ Fonte de custo indisponível: defina o critério de custo para ver custo, lucro e resultado gerencial. A receita acima
                  não depende dele.
                </p>
              )}
            </section>
            <section aria-label="Fluxo realizado de caixa">
              <h3>Fluxo realizado de caixa</h3>
              <table className="gestao__tabela">
                <tbody>
                  <tr><th scope="row">Entradas</th><td className="num">{reais(cx.entradas)}</td></tr>
                  <tr><th scope="row">Saídas</th><td className="num">{reais(cx.saidas)}</td></tr>
                  <tr><th scope="row">Saldo do movimento</th><td className="num">{reais(cx.saldoMovimento)}</td></tr>
                </tbody>
              </table>
              <p className="gestao__suave">
                Saldo do caixa no período de {dataCurta(apuracao.de)} a {dataCurta(apuracao.ate)}: só dinheiro e recebimentos
                realizados. Venda fiada entra aqui apenas quando recebida.
              </p>
            </section>
          </div>
          <section aria-label="Despesas por categoria">
            <h3>Despesas por categoria</h3>
            {c.despesas.length === 0 ? (
              <p>Nenhuma despesa no período.</p>
            ) : (
              <div className="gestao__rolagem">
                <table className="gestao__tabela">
                  <thead>
                    <tr><th scope="col">Categoria</th><th scope="col" className="num">Valor</th></tr>
                  </thead>
                  <tbody>
                    {c.despesas.map((d) => (
                      <tr key={d.chave}><td>{d.descricao}</td><td className="num">{reais(d.valor)}</td></tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </section>
          {apuracao.pendencias.length > 0 && (
            <ul className="gestao__lista" aria-label="Pendências do período">
              {apuracao.pendencias.map((p) => (
                <li key={p.codigo}>⚠ {p.mensagem}</li>
              ))}
            </ul>
          )}
          {servico.fechamento && <Fechamento servico={servico.fechamento} apuracao={apuracao} permissoes={permissoes} aoMudar={() => carregar(true)} />}
        </>
      )}
      {!carregando && fluxoIndisponivel && (
        <p role="alert" className="estado estado--erro">
          ✖ Saídas por dia indisponíveis: {fluxoIndisponivel}
        </p>
      )}
      {!carregando && fluxo && (
        <section aria-label="Saídas por dia">
          <h3>Saídas por dia (contas a pagar)</h3>
          <p>
            Realizado {reais(fluxo.totais.saidaRealizada)} · Previsto {reais(fluxo.totais.saidaPrevista)} · Vencido antes do período{' '}
            {reais(fluxo.totais.vencidoAntesDoPeriodo)}
          </p>
          {fluxo.dias.length === 0 ? (
            <p>Nenhuma saída no período.</p>
          ) : (
            <div className="gestao__rolagem">
              <table className="gestao__tabela">
                <thead>
                  <tr><th scope="col">Data</th><th scope="col" className="num">Realizado</th><th scope="col" className="num">Previsto</th></tr>
                </thead>
                <tbody>
                  {fluxo.dias.map((d) => (
                    <tr key={d.data}><td>{dataCurta(d.data)}</td><td className="num">{reais(d.saidaRealizada)}</td><td className="num">{reais(d.saidaPrevista)}</td></tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </section>
      )}
    </section>
  );
}
