import {
  ErroApi,
  classificarFalhaDeAcesso,
  conferenciasDivergentes,
  formatarIndicador,
  frescorDoPainel,
  type DashboardGerencial,
  type GrupoIndicador,
  type IndicadorDashboard,
  type RelatorioOrigem,
} from '@mercadinho/contracts';
import { useEffect, useState, type FormEvent } from 'react';
import { reais } from './origem';

export interface PeriodoPainel {
  de: string;
  ate: string;
}

export interface PainelProps {
  loja: string;
  online: boolean;
  periodo: PeriodoPainel;
  /** Aplica um novo período (o pai o guarda para preservá-lo ao abrir um relatório e voltar). */
  aoMudarPeriodo: (p: PeriodoPainel) => void;
  consultar: (de: string, ate: string) => Promise<DashboardGerencial>;
  aoAbrirOrigem: (origem: RelatorioOrigem, periodo: PeriodoPainel) => void;
  /** Relógio injetável para os testes. */
  agora?: () => number;
}

type Falha = { mensagem: string; semAcesso: boolean };

const GRUPOS: { id: GrupoIndicador; titulo: string }[] = [
  { id: 'VENDAS', titulo: 'Vendas' },
  { id: 'CAIXA', titulo: 'Caixa' },
  { id: 'ESTOQUE', titulo: 'Estoque' },
  { id: 'FINANCEIRO', titulo: 'Financeiro' },
];

const horario = (iso: string, fuso?: string) =>
  new Date(iso).toLocaleString('pt-BR', { dateStyle: 'short', timeStyle: 'medium', ...(fuso ? { timeZone: fuso } : {}) });
const dataBr = (iso: string) => iso.split('-').reverse().join('/');

/** Leitura de um indicador em palavras: o estado nunca depende só de cor. */
function Valor({ i }: { i: IndicadorDashboard }) {
  if (i.estado === 'DISPONIVEL') return <p className="painel__valor">{formatarIndicador(i)}</p>;
  const rotulo = i.estado === 'SEM_DADOS' ? '○ Sem dados' : '✖ Fonte indisponível';
  return (
    <p className="painel__valor painel__valor--vazio" data-estado={i.estado}>
      {rotulo}
    </p>
  );
}

/**
 * Painel gerencial da loja da sessão (REL-02): filtra por período no fuso da loja, mostra cada indicador com a sua
 * fórmula, fonte e referência, distingue ausência de dados, fonte indisponível e números desatualizados, e abre o
 * relatório de origem com o período preservado. A API valida a loja e a permissão em toda consulta.
 */
export function Painel({ loja, online, periodo, aoMudarPeriodo, consultar, aoAbrirOrigem, agora = Date.now }: PainelProps) {
  const [dados, setDados] = useState<DashboardGerencial | null>(null);
  const [carregando, setCarregando] = useState(false);
  const [falha, setFalha] = useState<Falha | null>(null);
  const [rascunho, setRascunho] = useState<PeriodoPainel>(periodo);
  const [erroForm, setErroForm] = useState<string | null>(null);
  const [tentativa, setTentativa] = useState(0);
  const [relogio, setRelogio] = useState(() => agora());

  // Reavalia o frescor sem nova consulta: o número lido há mais de 5 minutos passa a "desatualizado".
  useEffect(() => {
    const t = setInterval(() => setRelogio(agora()), 30_000);
    return () => clearInterval(t);
  }, [agora]);

  useEffect(() => {
    if (!online) return;
    let ativo = true;
    setCarregando(true);
    consultar(periodo.de, periodo.ate).then(
      (d) => {
        if (!ativo) return;
        setDados(d);
        setFalha(null);
        setCarregando(false);
        setRelogio(agora());
      },
      (e: unknown) => {
        if (!ativo) return;
        const acesso = classificarFalhaDeAcesso(e);
        // Os números anteriores ficam na tela, marcados como desatualizados, em vez de sumirem na falha.
        setFalha({
          semAcesso: acesso.tipo === 'sem-acesso',
          mensagem: acesso.tipo === 'sem-acesso' ? acesso.mensagem : e instanceof ErroApi ? e.message : 'Não foi possível consultar a API. Tente novamente.',
        });
        setCarregando(false);
      },
    );
    return () => {
      ativo = false;
    };
  }, [consultar, periodo.de, periodo.ate, online, tentativa, agora]);

  function aplicar(e: FormEvent) {
    e.preventDefault();
    if (!rascunho.de || !rascunho.ate) return setErroForm('Informe a data inicial e a final.');
    if (rascunho.ate < rascunho.de) return setErroForm('A data final não pode ser anterior à inicial.');
    setErroForm(null);
    if (rascunho.de === periodo.de && rascunho.ate === periodo.ate) setTentativa((t) => t + 1);
    else aoMudarPeriodo(rascunho);
  }

  const frescor = frescorDoPainel(dados?.atualizadoEm, relogio);
  // Dados de outro período não valem como os do período pedido: só aparecem como "último lido".
  const periodoDosDados = dados ? dados.periodo.de === periodo.de && dados.periodo.ate === periodo.ate : false;
  const desatualizado = !!dados && (frescor === 'DESATUALIZADO' || !!falha || !online || !periodoDosDados);
  const divergentes = dados ? conferenciasDivergentes(dados.conferencias) : [];

  return (
    <section className="painel" aria-labelledby="painel-titulo">
      <h2 id="painel-titulo">Painel gerencial</h2>
      <form className="painel__filtros" onSubmit={aplicar} aria-label="Filtros do painel" noValidate>
        <p className="painel__loja">
          Loja: <strong>{loja}</strong> <span className="painel__ajuda">(loja da sua sessão)</span>
        </p>
        <label>
          De
          <input type="date" value={rascunho.de} max={rascunho.ate || undefined} onChange={(e) => setRascunho({ ...rascunho, de: e.target.value })} required />
        </label>
        <label>
          Até
          <input type="date" value={rascunho.ate} min={rascunho.de || undefined} onChange={(e) => setRascunho({ ...rascunho, ate: e.target.value })} required />
        </label>
        <button type="submit" className="botao-primario" disabled={!online || carregando}>
          {carregando ? 'Atualizando…' : 'Atualizar'}
        </button>
      </form>
      {erroForm && (
        <p role="alert" className="estado estado--erro">
          ✖ {erroForm}
        </p>
      )}

      {!online && (
        <p role="status" className="estado estado--alerta">
          ⚠ Sem conexão: o painel precisa da API.{dados ? ' Os números abaixo são os últimos lidos.' : ''}
        </p>
      )}
      {falha && (
        <p role="alert" className="estado estado--erro">
          ✖ {falha.mensagem}{' '}
          {!falha.semAcesso && (
            <button type="button" onClick={() => setTentativa((t) => t + 1)} disabled={!online || carregando}>
              Tentar novamente
            </button>
          )}
        </p>
      )}
      {carregando && !dados && <p role="status">Carregando indicadores…</p>}

      {dados && (
        <>
          <p className="painel__atualizacao" role="status" data-frescor={desatualizado ? 'DESATUALIZADO' : 'ATUAL'}>
            {desatualizado ? '⚠ Números desatualizados' : '✔ Números atualizados'} · Última atualização: {horario(dados.atualizadoEm, dados.periodo.fuso)} (fuso {dados.periodo.fuso}) · Período lido:{' '}
            {dataBr(dados.periodo.de)} a {dataBr(dados.periodo.ate)}
            {!periodoDosDados && ' — diferente do período pedido; atualize para recalcular'}
          </p>

          {divergentes.length > 0 ? (
            <div role="alert" className="estado estado--alerta painel__conferencia">
              <p>
                ⚠ {divergentes.length === 1 ? '1 conferência entre as fontes não fecha' : `${divergentes.length} conferências entre as fontes não fecham`}. Os números abaixo vêm de fontes diferentes: confira os relatórios de origem.
              </p>
              <ul>
                {divergentes.map((c) => (
                  <li key={c.codigo}>
                    {c.descricao}: esperado {reais(c.esperado)}, apurado {reais(c.apurado)} (diferença {reais(c.diferenca)}).
                  </li>
                ))}
              </ul>
            </div>
          ) : (
            dados.conferencias.length > 0 && (
              <p className="painel__ajuda">✔ {dados.conferencias.length === 1 ? '1 conferência entre as fontes fecha' : `${dados.conferencias.length} conferências entre as fontes fecham`} (diferença zero).</p>
            )
          )}

          {GRUPOS.map((g) => {
            const itens = dados.indicadores.filter((i) => i.grupo === g.id);
            if (itens.length === 0) return null;
            return (
              <section key={g.id} aria-labelledby={`grupo-${g.id}`} className="painel__grupo">
                <h3 id={`grupo-${g.id}`}>{g.titulo}</h3>
                <ul className="painel__indicadores">
                  {itens.map((i) => (
                    <li key={i.chave} className="painel__indicador" data-estado={i.estado} data-chave={i.chave}>
                      <article aria-labelledby={`ind-${i.chave}`}>
                        <h4 id={`ind-${i.chave}`}>{i.rotulo}</h4>
                        <Valor i={i} />
                        {i.mensagem && <p className="painel__mensagem">{i.mensagem}</p>}
                        <details>
                          <summary>Como é calculado</summary>
                          <dl>
                            <dt>Fórmula</dt>
                            <dd>{i.formula || 'Não disponível enquanto a fonte não responde.'}</dd>
                            <dt>Origem</dt>
                            <dd>{i.fonte}</dd>
                            <dt>Referência</dt>
                            <dd>{i.referencia}</dd>
                          </dl>
                        </details>
                        <button type="button" onClick={() => aoAbrirOrigem(i.origem.relatorio, { de: periodo.de, ate: periodo.ate })} aria-label={`Abrir ${i.origem.rotulo} de ${i.rotulo}`}>
                          Abrir {i.origem.rotulo}
                        </button>
                      </article>
                    </li>
                  ))}
                </ul>
              </section>
            );
          })}

          {(dados.detalhes.estoqueBaixo.length > 0 || dados.detalhes.vencidos.length > 0 || dados.detalhes.aVencer.length > 0) && (
            <section aria-labelledby="painel-detalhes" className="painel__grupo">
              <h3 id="painel-detalhes">Estoque que pede atenção</h3>
              {dados.detalhes.estoqueBaixo.length > 0 && (
                <table>
                  <caption>Abaixo do mínimo (até 5 maiores faltas)</caption>
                  <thead>
                    <tr>
                      <th scope="col">Produto</th>
                      <th scope="col" className="num">Saldo</th>
                      <th scope="col" className="num">Mínimo</th>
                      <th scope="col" className="num">Falta</th>
                    </tr>
                  </thead>
                  <tbody>
                    {dados.detalhes.estoqueBaixo.map((p) => (
                      <tr key={p.produtoId}>
                        <td>{p.descricao}</td>
                        <td className="num">{p.saldo.toLocaleString('pt-BR')}</td>
                        <td className="num">{p.estoqueMinimo.toLocaleString('pt-BR')}</td>
                        <td className="num">{p.falta.toLocaleString('pt-BR')}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              )}
              {[
                { titulo: 'Lotes vencidos', lista: dados.detalhes.vencidos },
                { titulo: 'Lotes a vencer', lista: dados.detalhes.aVencer },
              ]
                .filter((x) => x.lista.length > 0)
                .map((x) => (
                  <table key={x.titulo}>
                    <caption>{x.titulo}</caption>
                    <thead>
                      <tr>
                        <th scope="col">Produto</th>
                        <th scope="col">Lote</th>
                        <th scope="col">Validade</th>
                        <th scope="col" className="num">Quantidade</th>
                      </tr>
                    </thead>
                    <tbody>
                      {x.lista.map((l) => (
                        <tr key={l.loteId}>
                          <td>{l.descricao}</td>
                          <td>{l.lote ?? '—'}</td>
                          <td>{l.validade ? dataBr(l.validade) : '—'}</td>
                          <td className="num">{l.quantidade.toLocaleString('pt-BR')}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                ))}
            </section>
          )}
        </>
      )}
    </section>
  );
}
