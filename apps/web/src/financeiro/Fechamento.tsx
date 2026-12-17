import {
  ErroApi,
  type ApuracaoFinanceira,
  type ClasseAjuste,
  type ClasseDeCategoria,
  type ClasseDespesa,
  type CriterioCusto,
  type FechamentoFinanceiro,
  type NovoAjusteFechamento,
  type NovoFechamento,
  type PoliticaCusto,
  type ResumoFechamento,
} from '@mercadinho/contracts';
import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { formatarMoeda, paraCentavos } from '../pdv/dinheiro';
import { useChavePorConteudo } from './ContasReceber';

/** Operações da API de fechamento usadas pela tela (`clienteFechamento`). */
export interface ServicoFechamento {
  politicaCusto: () => Promise<PoliticaCusto>;
  definirCriterioCusto: (criterio: CriterioCusto) => Promise<PoliticaCusto>;
  classesDeDespesa: () => Promise<ClasseDeCategoria[]>;
  classificarDespesa: (categoria: string, classe: ClasseDespesa) => Promise<ClasseDeCategoria>;
  fechar: (fechamento: NovoFechamento) => Promise<FechamentoFinanceiro>;
  fechamentos: () => Promise<ResumoFechamento[]>;
  fechamento: (id: string) => Promise<FechamentoFinanceiro>;
  reabrir: (id: string, reabertura: { chaveOperacao: string; justificativa: string }) => Promise<FechamentoFinanceiro>;
  ajustar: (id: string, ajuste: NovoAjusteFechamento) => Promise<unknown>;
}

export interface PermissoesFechamento {
  /** FECHAMENTO_FINANCEIRO: fechar, ajustar e definir o critério de custo. */
  fechar: boolean;
  /** FECHAMENTO_REABRIR. */
  reabrir: boolean;
  /** FINANCEIRO_GERENCIAR: classificar despesas. */
  classificar: boolean;
}

const reais = (valor: number) => formatarMoeda(paraCentavos(valor));
const dataCurta = (iso: string) => iso.split('-').reverse().join('/');
const mensagem = (e: unknown): string =>
  e instanceof ErroApi ? e.message : 'Não foi possível concluir. Confira a conexão e tente de novo.';

const CRITERIOS: Record<CriterioCusto, string> = { CUSTO_MEDIO: 'Custo médio', ULTIMA_COMPRA: 'Custo da última compra' };
const CLASSES_DESPESA: Record<ClasseDespesa, string> = {
  OPERACIONAL: 'Operacional',
  ADMINISTRATIVA: 'Administrativa',
  FINANCEIRA: 'Financeira',
  TRIBUTARIA: 'Tributária',
  OUTRA: 'Outra',
};
const CLASSES_AJUSTE: Record<ClasseAjuste, string> = {
  RECEITA: 'Receita (aumenta a receita)',
  CUSTO_MERCADORIA: 'Custo da mercadoria',
  TAXA: 'Taxa',
  PERDA: 'Perda',
  DESPESA_OPERACIONAL: 'Despesa operacional',
  DESPESA_ADMINISTRATIVA: 'Despesa administrativa',
  DESPESA_FINANCEIRA: 'Despesa financeira',
  DESPESA_TRIBUTARIA: 'Despesa tributária',
  DESPESA_OUTRA: 'Outra despesa',
};
const SITUACAO: Record<ResumoFechamento['status'], string> = { FECHADO: 'Fechado', REABERTO: 'Reaberto' };

/** Aceita "1234,56" ou "1234.56" com sinal opcional; zero não vale (a API exige valor diferente de zero). */
function lerValorComSinal(texto: string): number | null {
  const m = /^(-)?(\d{1,9})(?:[.,](\d{1,2}))?$/.exec(texto.trim());
  if (!m) return null;
  const centavos = Number(m[2]) * 100 + Number((m[3] ?? '').padEnd(2, '0'));
  if (centavos === 0) return null;
  return (m[1] ? -centavos : centavos) / 100;
}

/**
 * Fechamento financeiro (FIN-04): confere o período contra caixa e títulos, define o critério de custo, classifica
 * despesas, fecha e reabre o período com justificativa e lança ajustes auditados. A API decide a permissão, o período
 * e a duplicidade; a tela só orienta e esconde o que o perfil não pode fazer.
 */
export function Fechamento({
  servico,
  apuracao,
  permissoes,
  aoMudar,
}: {
  servico: ServicoFechamento;
  apuracao: ApuracaoFinanceira;
  permissoes: PermissoesFechamento;
  /** Chamado depois de uma ação que muda a apuração (fechar, reabrir, ajustar, critério ou classe). */
  aoMudar: () => void;
}) {
  const [politica, setPolitica] = useState<PoliticaCusto | null>(null);
  const [classes, setClasses] = useState<ClasseDeCategoria[]>([]);
  const [historico, setHistorico] = useState<ResumoFechamento[]>([]);
  const [indisponivel, setIndisponivel] = useState<string | null>(null);
  const [aviso, setAviso] = useState<string | null>(null);
  const [aberto, setAberto] = useState<FechamentoFinanceiro | null>(null);

  const carregar = useCallback(() => {
    Promise.allSettled([servico.politicaCusto(), servico.classesDeDespesa(), servico.fechamentos()]).then(([p, c, h]) => {
      if (p.status === 'fulfilled') setPolitica(p.value);
      if (c.status === 'fulfilled') setClasses(c.value);
      if (h.status === 'fulfilled') setHistorico(h.value);
      const falha = [p, c, h].find((r) => r.status === 'rejected');
      setIndisponivel(falha && falha.status === 'rejected' ? mensagem(falha.reason) : null);
    });
  }, [servico]);
  useEffect(carregar, [carregar]);

  function depois(texto: string) {
    setAviso(texto);
    carregar();
    aoMudar();
  }

  async function abrir(id: string) {
    try {
      setAberto(await servico.fechamento(id));
    } catch (e) {
      setIndisponivel(mensagem(e));
    }
  }

  const maisRecente = historico.length > 0 ? historico.reduce((a, b) => (b.numero > a.numero ? b : a)) : null;
  const criterio = politica?.criterioCusto ?? apuracao.criterioCusto;

  return (
    <section className="gestao" aria-label="Fechamento do período">
      <h3>Fechamento do período</h3>
      {indisponivel && (
        <p role="alert" className="estado estado--erro">
          ✖ {indisponivel}{' '}
          <button type="button" onClick={carregar}>
            Tentar de novo
          </button>
        </p>
      )}
      {aviso && (
        <p role="status" className="estado estado--ok">
          ✔ {aviso}
        </p>
      )}

      <section aria-label="Conferências do período">
        <h4>Conferências do período</h4>
        <p className="gestao__dica">
          O período só fecha com o esperado igual ao apurado, ou com a diferença aceita e justificada. Pendências impedem o
          fechamento.
        </p>
        {apuracao.conferencias.length === 0 ? (
          <p>Nenhuma conferência retornada.</p>
        ) : (
          <div className="gestao__rolagem">
            <table className="gestao__tabela">
              <thead>
                <tr>
                  <th scope="col">Conferência</th>
                  <th scope="col" className="num">Esperado</th>
                  <th scope="col" className="num">Apurado</th>
                  <th scope="col" className="num">Diferença</th>
                </tr>
              </thead>
              <tbody>
                {apuracao.conferencias.map((c) => (
                  <tr key={c.codigo}>
                    <td>
                      {c.diferenca === 0 ? '✔ ' : '✖ '}
                      {c.descricao}
                    </td>
                    <td className="num">{reais(c.esperado)}</td>
                    <td className="num">{reais(c.apurado)}</td>
                    <td className="num">{c.diferenca === 0 ? 'Fecha' : reais(c.diferenca)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
        {apuracao.semDivergencias ? (
          <p role="status" className="estado estado--ok">✔ Todas as conferências fecham (diferença zero).</p>
        ) : (
          <p role="status" className="estado estado--alerta">⚠ Há diferença em alguma conferência.</p>
        )}
      </section>

      <section aria-label="Critério de custo">
        <h4>Critério de custo</h4>
        {criterio ? (
          <p>
            Margem calculada por <strong>{CRITERIOS[criterio]}</strong>.
          </p>
        ) : (
          <p role="status" className="estado estado--alerta">
            ⚠ Critério de custo não definido: sem ele a margem não é calculada e o fechamento é recusado.
          </p>
        )}
        {permissoes.fechar && (
          <FormCriterio
            servico={servico}
            atual={criterio}
            aoDefinir={(c) => depois(`Critério de custo definido: ${CRITERIOS[c]}.`)}
          />
        )}
      </section>

      <section aria-label="Classificação de despesas">
        <h4>Classificação de despesas</h4>
        <p className="gestao__dica">Toda categoria de despesa com lançamento no período precisa de uma classe antes do fechamento.</p>
        {classes.length === 0 ? (
          <p>Nenhuma categoria classificada ainda.</p>
        ) : (
          <ul className="gestao__lista" aria-label="Categorias classificadas">
            {classes.map((c) => (
              <li key={c.categoria}>
                {c.categoria === '' ? '(sem categoria)' : c.categoria}: {CLASSES_DESPESA[c.classe]}
              </li>
            ))}
          </ul>
        )}
        {permissoes.classificar && (
          <FormClasse servico={servico} aoClassificar={(c) => depois(`Categoria ${c === '' ? '(sem categoria)' : c} classificada.`)} />
        )}
      </section>

      {permissoes.fechar && (
        <FormFechar
          servico={servico}
          apuracao={apuracao}
          temCriterio={!!criterio}
          aoFechar={(f) => depois(`Período de ${dataCurta(f.de)} a ${dataCurta(f.ate)} fechado (fechamento ${f.numero}).`)}
        />
      )}

      <section aria-label="Fechamentos anteriores">
        <h4>Fechamentos</h4>
        {historico.length === 0 ? (
          <p>Nenhum período fechado ainda.</p>
        ) : (
          <div className="gestao__rolagem">
            <table className="gestao__tabela">
              <thead>
                <tr>
                  <th scope="col">Nº</th>
                  <th scope="col">Período</th>
                  <th scope="col">Situação</th>
                  <th scope="col" className="num">Receita líquida</th>
                  <th scope="col" className="num">Lucro bruto</th>
                  <th scope="col" className="num">Resultado</th>
                  <th scope="col">Ações</th>
                </tr>
              </thead>
              <tbody>
                {historico.map((h) => (
                  <tr key={h.id}>
                    <td>{h.numero}</td>
                    <td>{dataCurta(h.de)} a {dataCurta(h.ate)}</td>
                    <td>{SITUACAO[h.status]}</td>
                    <td className="num">{reais(h.receitaLiquida)}</td>
                    <td className="num">{reais(h.lucroBruto)}</td>
                    <td className="num">{reais(h.resultado)}</td>
                    <td>
                      <button type="button" onClick={() => void abrir(h.id)} aria-label={`Ver fechamento ${h.numero}`}>
                        Ver
                      </button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>

      {aberto && (
        <DetalheFechamento
          key={aberto.id}
          servico={servico}
          fechamento={aberto}
          podeReabrir={permissoes.reabrir && maisRecente?.id === aberto.id && aberto.status === 'FECHADO'}
          podeAjustar={permissoes.fechar && aberto.status === 'FECHADO'}
          aoFechar={() => setAberto(null)}
          aoMudar={(texto) => {
            depois(texto);
            void abrir(aberto.id);
          }}
        />
      )}
    </section>
  );
}

function FormCriterio({
  servico,
  atual,
  aoDefinir,
}: {
  servico: ServicoFechamento;
  atual: CriterioCusto | null;
  aoDefinir: (c: CriterioCusto) => void;
}) {
  const [escolhido, setEscolhido] = useState<CriterioCusto>(atual ?? 'CUSTO_MEDIO');
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);

  async function enviar(e: FormEvent) {
    e.preventDefault();
    setErro(null);
    setEnviando(true);
    try {
      await servico.definirCriterioCusto(escolhido);
      aoDefinir(escolhido);
    } catch (x) {
      setErro(mensagem(x));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label="Definir critério de custo">
      <label>
        Critério
        <select value={escolhido} onChange={(e) => setEscolhido(e.target.value as CriterioCusto)}>
          {(Object.keys(CRITERIOS) as CriterioCusto[]).map((c) => (
            <option key={c} value={c}>
              {CRITERIOS[c]}
            </option>
          ))}
        </select>
      </label>
      {erro && (
        <p role="alert" className="estado estado--erro">✖ {erro}</p>
      )}
      <button type="submit" disabled={enviando}>
        {enviando ? 'Salvando…' : 'Definir critério'}
      </button>
    </form>
  );
}

function FormClasse({ servico, aoClassificar }: { servico: ServicoFechamento; aoClassificar: (categoria: string) => void }) {
  const [categoria, setCategoria] = useState('');
  const [classe, setClasse] = useState<ClasseDespesa>('OPERACIONAL');
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);

  async function enviar(e: FormEvent) {
    e.preventDefault();
    setErro(null);
    setEnviando(true);
    try {
      const salva = await servico.classificarDespesa(categoria.trim(), classe);
      aoClassificar(salva.categoria);
      setCategoria('');
    } catch (x) {
      setErro(mensagem(x));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label="Classificar categoria de despesa">
      <label>
        Categoria (vazio vale para despesa sem categoria)
        <input value={categoria} onChange={(e) => setCategoria(e.target.value)} maxLength={80} autoComplete="off" />
      </label>
      <label>
        Classe
        <select value={classe} onChange={(e) => setClasse(e.target.value as ClasseDespesa)}>
          {(Object.keys(CLASSES_DESPESA) as ClasseDespesa[]).map((c) => (
            <option key={c} value={c}>
              {CLASSES_DESPESA[c]}
            </option>
          ))}
        </select>
      </label>
      {erro && (
        <p role="alert" className="estado estado--erro">✖ {erro}</p>
      )}
      <button type="submit" disabled={enviando}>
        {enviando ? 'Salvando…' : 'Classificar'}
      </button>
    </form>
  );
}

function FormFechar({
  servico,
  apuracao,
  temCriterio,
  aoFechar,
}: {
  servico: ServicoFechamento;
  apuracao: ApuracaoFinanceira;
  temCriterio: boolean;
  aoFechar: (f: FechamentoFinanceiro) => void;
}) {
  const [justificativa, setJustificativa] = useState('');
  const [aceitar, setAceitar] = useState(false);
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);
  const chavePara = useChavePorConteudo();
  const bloqueado = apuracao.pendencias.length > 0 || !temCriterio;

  async function enviar(e: FormEvent) {
    e.preventDefault();
    const texto = justificativa.trim();
    if (texto.length < 10 || texto.length > 300) return setErro('A justificativa deve ter de 10 a 300 caracteres.');
    if (!apuracao.semDivergencias && !aceitar) return setErro('Há diferença nas conferências: marque que aceita as divergências para fechar.');
    setErro(null);
    setEnviando(true);
    try {
      const aceita = !apuracao.semDivergencias && aceitar;
      const f = await servico.fechar({
        de: apuracao.de,
        ate: apuracao.ate,
        chaveOperacao: chavePara(JSON.stringify([apuracao.de, apuracao.ate, texto, aceita])),
        justificativa: texto,
        ...(aceita ? { aceitarDivergencias: true } : {}),
      });
      setJustificativa('');
      setAceitar(false);
      aoFechar(f);
    } catch (x) {
      setErro(mensagem(x));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label="Fechar período">
      <h4>Fechar o período de {dataCurta(apuracao.de)} a {dataCurta(apuracao.ate)}</h4>
      <p className="gestao__dica">
        Depois de fechado, o período não aceita lançamento direto: correções entram como ajuste auditado ou com a reabertura do
        fechamento mais recente.
      </p>
      {bloqueado && (
        <p role="status" className="estado estado--alerta">
          ⚠ {!temCriterio ? 'Defina o critério de custo antes de fechar. ' : ''}
          {apuracao.pendencias.length > 0 ? 'Resolva as pendências do período antes de fechar.' : ''}
        </p>
      )}
      <label>
        Justificativa do fechamento (10 a 300 caracteres)
        <textarea value={justificativa} onChange={(e) => setJustificativa(e.target.value)} maxLength={300} rows={2} />
      </label>
      {!apuracao.semDivergencias && (
        <label>
          <input type="checkbox" checked={aceitar} onChange={(e) => setAceitar(e.target.checked)} /> Aceitar as divergências
          apontadas nas conferências
        </label>
      )}
      {erro && (
        <p role="alert" className="estado estado--erro">✖ {erro}</p>
      )}
      <button type="submit" disabled={enviando || bloqueado}>
        {enviando ? 'Fechando…' : 'Fechar período'}
      </button>
    </form>
  );
}

function DetalheFechamento({
  servico,
  fechamento,
  podeReabrir,
  podeAjustar,
  aoFechar,
  aoMudar,
}: {
  servico: ServicoFechamento;
  fechamento: FechamentoFinanceiro;
  podeReabrir: boolean;
  podeAjustar: boolean;
  aoFechar: () => void;
  aoMudar: (texto: string) => void;
}) {
  return (
    <section className="gestao__detalhe" aria-label={`Fechamento ${fechamento.numero}`}>
      <button type="button" onClick={aoFechar}>
        Fechar detalhe ✕
      </button>
      <h4>
        Fechamento {fechamento.numero} · {dataCurta(fechamento.de)} a {dataCurta(fechamento.ate)} · {SITUACAO[fechamento.status]}
      </h4>
      <p>
        Critério {CRITERIOS[fechamento.criterioCusto]} · receita líquida {reais(fechamento.receitaLiquida)} · custo{' '}
        {reais(fechamento.custoMercadoria)} · lucro bruto {reais(fechamento.lucroBruto)} · resultado {reais(fechamento.resultado)}.
      </p>
      <p>
        Justificativa: {fechamento.justificativa}
        {fechamento.divergenciasAceitas ? ' (divergências aceitas)' : ''}
      </p>
      {fechamento.reabertoEm && <p>Reaberto: {fechamento.reaberturaJustificativa}</p>}
      {fechamento.ajustes.length === 0 ? (
        <p>Nenhum ajuste lançado.</p>
      ) : (
        <ul className="gestao__lista" aria-label="Ajustes do fechamento">
          {fechamento.ajustes.map((a) => (
            <li key={a.id}>
              {CLASSES_AJUSTE[a.classe]} · {reais(a.valor)} · {a.descricao} ({a.justificativa}) · entra na apuração de {dataCurta(a.dataLancamento)}
            </li>
          ))}
        </ul>
      )}
      {podeAjustar && <FormAjuste servico={servico} fechamento={fechamento} aoAjustar={() => aoMudar('Ajuste lançado.')} />}
      {podeReabrir && <FormReabrir servico={servico} fechamento={fechamento} aoReabrir={() => aoMudar(`Fechamento ${fechamento.numero} reaberto.`)} />}
    </section>
  );
}

function FormAjuste({
  servico,
  fechamento,
  aoAjustar,
}: {
  servico: ServicoFechamento;
  fechamento: FechamentoFinanceiro;
  aoAjustar: () => void;
}) {
  const [classe, setClasse] = useState<ClasseAjuste>('CUSTO_MERCADORIA');
  const [valor, setValor] = useState('');
  const [descricao, setDescricao] = useState('');
  const [justificativa, setJustificativa] = useState('');
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);
  const chavePara = useChavePorConteudo();

  async function enviar(e: FormEvent) {
    e.preventDefault();
    const v = lerValorComSinal(valor);
    if (v === null) return setErro('Informe um valor diferente de zero (ex.: 25,00 ou -10,50).');
    if (descricao.trim().length < 3) return setErro('Descreva o ajuste (mínimo de 3 caracteres).');
    if (justificativa.trim().length < 10) return setErro('A justificativa deve ter pelo menos 10 caracteres.');
    setErro(null);
    setEnviando(true);
    try {
      await servico.ajustar(fechamento.id, {
        chaveOperacao: chavePara(JSON.stringify([fechamento.id, classe, v, descricao.trim(), justificativa.trim()])),
        classe,
        valor: v,
        descricao: descricao.trim(),
        justificativa: justificativa.trim(),
      });
      setValor('');
      setDescricao('');
      setJustificativa('');
      aoAjustar();
    } catch (x) {
      setErro(mensagem(x));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label="Lançar ajuste">
      <h5>Lançar ajuste</h5>
      <p className="gestao__dica">
        O ajuste entra na apuração do dia em que é lançado: a fotografia do período fechado não muda.
      </p>
      <label>
        Classe do ajuste
        <select value={classe} onChange={(e) => setClasse(e.target.value as ClasseAjuste)}>
          {(Object.keys(CLASSES_AJUSTE) as ClasseAjuste[]).map((c) => (
            <option key={c} value={c}>
              {CLASSES_AJUSTE[c]}
            </option>
          ))}
        </select>
      </label>
      <label>
        Valor do ajuste (R$)
        <input value={valor} onChange={(e) => setValor(e.target.value)} inputMode="decimal" autoComplete="off" />
      </label>
      <label>
        Descrição do ajuste
        <input value={descricao} onChange={(e) => setDescricao(e.target.value)} maxLength={120} autoComplete="off" />
      </label>
      <label>
        Justificativa do ajuste
        <input value={justificativa} onChange={(e) => setJustificativa(e.target.value)} maxLength={300} autoComplete="off" />
      </label>
      {erro && (
        <p role="alert" className="estado estado--erro">✖ {erro}</p>
      )}
      <button type="submit" disabled={enviando}>
        {enviando ? 'Lançando…' : 'Lançar ajuste'}
      </button>
    </form>
  );
}

function FormReabrir({
  servico,
  fechamento,
  aoReabrir,
}: {
  servico: ServicoFechamento;
  fechamento: FechamentoFinanceiro;
  aoReabrir: () => void;
}) {
  const [justificativa, setJustificativa] = useState('');
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);
  const chavePara = useChavePorConteudo();

  async function enviar(e: FormEvent) {
    e.preventDefault();
    const texto = justificativa.trim();
    if (texto.length < 10) return setErro('A justificativa da reabertura deve ter pelo menos 10 caracteres.');
    setErro(null);
    setEnviando(true);
    try {
      await servico.reabrir(fechamento.id, { chaveOperacao: chavePara(JSON.stringify([fechamento.id, texto])), justificativa: texto });
      setJustificativa('');
      aoReabrir();
    } catch (x) {
      setErro(mensagem(x));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label="Reabrir fechamento">
      <h5>Reabrir este fechamento</h5>
      <p className="gestao__dica">Só o fechamento mais recente reabre. A fotografia original fica preservada.</p>
      <label>
        Justificativa da reabertura
        <textarea value={justificativa} onChange={(e) => setJustificativa(e.target.value)} maxLength={300} rows={2} />
      </label>
      {erro && (
        <p role="alert" className="estado estado--erro">✖ {erro}</p>
      )}
      <button type="submit" disabled={enviando}>
        {enviando ? 'Reabrindo…' : 'Reabrir fechamento'}
      </button>
    </form>
  );
}
