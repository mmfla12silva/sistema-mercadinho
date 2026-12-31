import {
  ErroApi,
  type AcaoResolucao,
  type ArquivoConciliacao,
  type MeioConciliacao,
  type ResumoConciliacao,
  type StatusConciliacao,
  type TransacaoConciliacao,
} from '@mercadinho/contracts';
import { useCallback, useEffect, useState, type ChangeEvent, type FormEvent } from 'react';
import { mesCorrenteNaLoja } from '../loja/hoje';
import { Janela } from '../layout/Janela';
import { AvisoListaParcial, useListaPaginada } from '../layout/listaPaginada';
import { formatarMoeda, paraCentavos } from '../pdv/dinheiro';

export interface ServicoConciliacao {
  importar: (adquirente: string, csv: string, nomeArquivo?: string) => Promise<ArquivoConciliacao>;
  transacoes: (filtro?: { status?: StatusConciliacao; meio?: MeioConciliacao; de?: string; ate?: string; limite?: number; deslocamento?: number }) => Promise<TransacaoConciliacao[]>;
  resumo: (de?: string, ate?: string) => Promise<ResumoConciliacao>;
  reprocessar: () => Promise<{ avaliadas: number; conciliadas: number; pendentes: number }>;
  resolver: (transacaoId: string, acao: AcaoResolucao, motivo: string) => Promise<TransacaoConciliacao>;
}

const reais = (valor: number) => formatarMoeda(paraCentavos(valor));
const dia = (iso: string | null) => (iso ? iso.slice(0, 10).split('-').reverse().join('/') : '—');
const mensagem = (e: unknown): string => (e instanceof ErroApi ? e.message : 'Não foi possível concluir. Confira a conexão e tente de novo.');

const MEIOS: Record<MeioConciliacao, string> = { CARTAO_DEBITO: 'Cartão de débito', CARTAO_CREDITO: 'Cartão de crédito', PIX: 'Pix' };
const STATUS: Record<StatusConciliacao, string> = { CONCILIADA: 'Conciliada', PENDENTE: 'Pendente', RESOLVIDA: 'Resolvida' };
const DIVERGENCIAS = { SEM_REGISTRO: 'sem registro no PDV', VALOR_DIFERENTE: 'valor diferente do PDV' } as const;
const ACOES: Record<AcaoResolucao, string> = {
  ACEITAR_DIVERGENCIA: 'Aceitar a divergência',
  ESTORNADA_EXTERNAMENTE: 'Estornada fora do sistema',
};

/**
 * Conciliação de cartão e Pix (FIN-02): importa o extrato do adquirente (CSV), compara com os pagamentos do PDV e
 * deixa o gestor resolver as pendências com motivo. Só lê o PDV: nunca cobra, baixa estoque nem cria venda. A API é a
 * autoridade; o mesmo conteúdo importado de novo não duplica. Exige conexão.
 */
export function Conciliacao({ servico, gerenciar }: { servico: ServicoConciliacao; gerenciar: boolean }) {
  const inicial = mesCorrenteNaLoja();
  const [de, setDe] = useState(inicial.de);
  const [ate, setAte] = useState(inicial.ate);
  const [periodo, setPeriodo] = useState(inicial);
  const [status, setStatus] = useState<StatusConciliacao | ''>('PENDENTE');
  const [meio, setMeio] = useState<MeioConciliacao | ''>('');
  const [resumo, setResumo] = useState<ResumoConciliacao | null>(null);
  const [erro, setErro] = useState<string | null>(null);
  const [ok, setOk] = useState<string | null>(null);
  const [importando, setImportando] = useState(false);
  const [resolvendo, setResolvendo] = useState<TransacaoConciliacao | null>(null);
  const [ocupado, setOcupado] = useState(false);

  const buscarPagina = useCallback(
    (limite: number, deslocamento: number) =>
      servico.transacoes({ ...(status ? { status } : {}), ...(meio ? { meio } : {}), de: periodo.de, ate: periodo.ate, limite, deslocamento }),
    [servico, periodo, status, meio],
  );
  const pagina = useListaPaginada(buscarPagina);
  const transacoes = pagina.lista;

  const carregarResumo = useCallback(() => {
    setErro(null);
    servico.resumo(periodo.de, periodo.ate).then(setResumo, (e) => setErro(mensagem(e)));
  }, [servico, periodo]);
  // o resumo acompanha o período; situação e meio só mudam a lista
  useEffect(carregarResumo, [carregarResumo]);
  const carregar = () => {
    carregarResumo();
    pagina.recarregar();
  };

  function consultar(e: FormEvent) {
    e.preventDefault();
    if (de > ate) return setErro('A data inicial não pode ser depois da final.');
    setPeriodo({ de, ate });
  }

  async function reprocessar() {
    setOcupado(true);
    setErro(null);
    try {
      const r = await servico.reprocessar();
      setOk(`Reprocessamento: ${r.avaliadas} avaliada(s), ${r.conciliadas} conciliada(s), ${r.pendentes} ainda pendente(s).`);
      carregar();
    } catch (e) {
      setErro(mensagem(e));
    } finally {
      setOcupado(false);
    }
  }

  return (
    <section className="gestao" aria-label="Conciliação">
      <h2>Conciliação de cartão e Pix</h2>
      {ok && (
        <p role="status" aria-live="polite" className="estado estado--ok">
          ✔ {ok}
        </p>
      )}
      {(erro || pagina.falha !== null) && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro ?? mensagem(pagina.falha)}
        </p>
      )}

      <form className="gestao__barra" onSubmit={consultar} aria-label="Período da conciliação">
        <label>
          De
          <input type="date" value={de} onChange={(e) => setDe(e.target.value)} />
        </label>
        <label>
          Até
          <input type="date" value={ate} onChange={(e) => setAte(e.target.value)} />
        </label>
        <button type="submit">Consultar</button>
        {gerenciar && (
          <>
            <button type="button" onClick={() => setImportando(true)}>
              Importar extrato
            </button>
            <button type="button" onClick={() => void reprocessar()} disabled={ocupado}>
              Reprocessar pendências
            </button>
          </>
        )}
      </form>

      {resumo && (
        <section aria-label="Resumo da conciliação">
          <p data-testid="resumo-conciliacao">
            Recebimento líquido: <strong>{reais(resumo.recebimentoLiquido)}</strong> · bruto {reais(resumo.bruto)} · taxas {reais(resumo.taxas)} · estornos{' '}
            {reais(resumo.estornos)}
          </p>
          <ul className="gestao__cartoes" aria-label="Situação das transações">
            <li className="gestao__cartao">
              <strong>Conciliadas</strong>
              <span>{resumo.conciliadas}</span>
            </li>
            <li className="gestao__cartao">
              <strong>Pendentes</strong>
              <span>{resumo.pendentes}</span>
            </li>
            <li className="gestao__cartao">
              <strong>Resolvidas</strong>
              <span>{resumo.resolvidas}</span>
            </li>
          </ul>
          {resumo.porMeio.length > 0 && (
            <ul aria-label="Totais por meio">
              {resumo.porMeio.map((m) => (
                <li key={m.meio}>
                  {MEIOS[m.meio]}: bruto {reais(m.bruto)} · taxas {reais(m.taxas)} · líquido {reais(m.liquido)}
                </li>
              ))}
            </ul>
          )}
          {resumo.pagamentosSemRetorno.length > 0 && (
            <>
              <h3>Pagamentos do PDV sem retorno no extrato</h3>
              <ul aria-label="Pagamentos sem retorno">
                {resumo.pagamentosSemRetorno.map((p) => (
                  <li key={`${p.vendaId}-${p.referenciaExterna}`}>
                    Venda {p.numeroVenda} · {MEIOS[p.meio]} · {reais(p.valor)} · referência {p.referenciaExterna}
                  </li>
                ))}
              </ul>
            </>
          )}
          {resumo.tentativasCartaoPendentes.length > 0 && (
            <>
              <h3>Tentativas de cartão sem desfecho</h3>
              <p className="gestao__dica">O terminal pode ter cobrado sem venda registrada. Confira com o adquirente antes de repetir a cobrança.</p>
              <ul aria-label="Tentativas de cartão pendentes">
                {resumo.tentativasCartaoPendentes.map((t) => (
                  <li key={t.id}>
                    Terminal {t.terminal} · {reais(t.valor)} · {t.status === 'INICIADA' ? 'iniciada' : 'pendente'}
                    {t.motivo ? ` · ${t.motivo}` : ''}
                  </li>
                ))}
              </ul>
            </>
          )}
        </section>
      )}

      <div className="gestao__barra">
        <label>
          Situação
          <select value={status} onChange={(e) => setStatus(e.target.value as StatusConciliacao | '')}>
            <option value="">Todas</option>
            {(Object.keys(STATUS) as StatusConciliacao[]).map((s) => (
              <option key={s} value={s}>
                {STATUS[s]}
              </option>
            ))}
          </select>
        </label>
        <label>
          Meio
          <select value={meio} onChange={(e) => setMeio(e.target.value as MeioConciliacao | '')}>
            <option value="">Todos</option>
            {(Object.keys(MEIOS) as MeioConciliacao[]).map((m) => (
              <option key={m} value={m}>
                {MEIOS[m]}
              </option>
            ))}
          </select>
        </label>
      </div>

      {transacoes === null ? (
        <p>Carregando transações…</p>
      ) : transacoes.length === 0 ? (
        <p>Nenhuma transação encontrada.</p>
      ) : (
        <ul className="gestao__cartoes" aria-label="Transações do extrato">
          {transacoes.map((t) => (
            <li key={t.id} className="gestao__cartao">
              <strong>
                {t.tipo === 'VENDA' ? 'Venda' : 'Estorno'} · {MEIOS[t.meio]}
              </strong>
              <span className="gestao__sku">
                {t.referenciaExterna} · {dia(t.dataTransacao)}
              </span>
              <span className="gestao__preco">Bruto {reais(t.valorBruto)}</span>
              <span className="gestao__sku">
                taxa {reais(t.taxa)} · líquido {reais(t.valorLiquido)} · crédito {dia(t.dataCredito)}
              </span>
              {t.status === 'PENDENTE' && t.divergencia && (
                <span role="note">
                  Divergência: {DIVERGENCIAS[t.divergencia]}
                  {t.valorSistema !== null ? ` (PDV ${reais(t.valorSistema)})` : ''}
                </span>
              )}
              {t.status === 'RESOLVIDA' && (
                <span role="note">
                  {t.resolucaoAcao ? ACOES[t.resolucaoAcao] : 'Resolvida'}: {t.resolucaoMotivo}
                </span>
              )}
              <span className={t.status === 'PENDENTE' ? 'gestao__etiqueta' : 'gestao__etiqueta gestao__etiqueta--ok'}>{STATUS[t.status]}</span>
              {gerenciar && t.status === 'PENDENTE' && (
                <button type="button" onClick={() => setResolvendo(t)}>
                  Resolver {t.referenciaExterna}
                </button>
              )}
            </li>
          ))}
        </ul>
      )}
      <AvisoListaParcial pagina={pagina} nome="transações" />

      {importando && (
        <ImportarExtrato
          servico={servico}
          aoFechar={() => setImportando(false)}
          aoImportar={(texto) => {
            setImportando(false);
            setOk(texto);
            carregar();
          }}
        />
      )}
      {resolvendo && (
        <ResolverPendencia
          servico={servico}
          transacao={resolvendo}
          aoFechar={() => setResolvendo(null)}
          aoResolver={(texto) => {
            setResolvendo(null);
            setOk(texto);
            carregar();
          }}
        />
      )}
    </section>
  );
}

function ImportarExtrato({ servico, aoFechar, aoImportar }: { servico: ServicoConciliacao; aoFechar: () => void; aoImportar: (texto: string) => void }) {
  const [adquirente, setAdquirente] = useState('');
  const [nomeArquivo, setNomeArquivo] = useState('');
  const [csv, setCsv] = useState('');
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);

  async function lerArquivo(e: ChangeEvent<HTMLInputElement>) {
    const arquivo = e.target.files?.[0];
    if (!arquivo) return;
    try {
      setCsv(await arquivo.text());
      setNomeArquivo(arquivo.name);
      setErro(null);
    } catch {
      setErro('Não foi possível ler o arquivo.');
    }
  }

  async function enviar(e: FormEvent) {
    e.preventDefault();
    if (adquirente.trim().length < 2) return setErro('Informe o adquirente ou PSP do extrato.');
    if (!csv.trim()) return setErro('Escolha o arquivo do extrato ou cole o conteúdo CSV.');
    setErro(null);
    setEnviando(true);
    try {
      const r = await servico.importar(adquirente.trim(), csv, nomeArquivo.trim() || undefined);
      const partes = [`${r.linhas} linha(s)`, `${r.conciliadas} conciliada(s)`, `${r.pendentes} pendente(s)`];
      if (r.ignoradas > 0) partes.push(`${r.ignoradas} já existia(m)`);
      if (r.referenciasConflitantes.length > 0) partes.push(`conflito de valor nas referências ${r.referenciasConflitantes.join(', ')} (mantida a existente)`);
      aoImportar(r.repetido ? 'Este extrato já tinha sido importado: nada novo foi gravado.' : `Extrato importado: ${partes.join(', ')}.`);
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <Janela titulo="Importar extrato" aoFechar={aoFechar}>
      <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label="Importar extrato">
        <p className="gestao__dica">Colunas do CSV: tipo;meio;referencia;data;data_credito;bruto;taxa;liquido.</p>
        <label>
          Adquirente ou PSP
          <input value={adquirente} onChange={(e) => setAdquirente(e.target.value)} maxLength={60} autoComplete="off" />
        </label>
        <label>
          Arquivo do extrato
          <input type="file" accept=".csv,text/csv,text/plain" onChange={(e) => void lerArquivo(e)} />
        </label>
        <label>
          Ou cole o conteúdo CSV
          <textarea value={csv} onChange={(e) => setCsv(e.target.value)} rows={6} spellCheck={false} />
        </label>
        {erro && (
          <p role="alert" className="estado estado--erro">
            ✖ {erro}
          </p>
        )}
        <div className="gestao__acoes">
          <button type="submit" disabled={enviando}>
            {enviando ? 'Importando…' : 'Importar'}
          </button>
        </div>
      </form>
    </Janela>
  );
}

function ResolverPendencia({
  servico,
  transacao,
  aoFechar,
  aoResolver,
}: {
  servico: ServicoConciliacao;
  transacao: TransacaoConciliacao;
  aoFechar: () => void;
  aoResolver: (texto: string) => void;
}) {
  const [acao, setAcao] = useState<AcaoResolucao>('ACEITAR_DIVERGENCIA');
  // A API só aceita ESTORNADA_EXTERNAMENTE para transação sem registro no PDV.
  const acoesPermitidas = (Object.keys(ACOES) as AcaoResolucao[]).filter((a) => a !== 'ESTORNADA_EXTERNAMENTE' || transacao.divergencia === 'SEM_REGISTRO');
  const [motivo, setMotivo] = useState('');
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);

  async function enviar(e: FormEvent) {
    e.preventDefault();
    if (motivo.trim().length < 3) return setErro('Informe o motivo da decisão (ao menos 3 caracteres).');
    setErro(null);
    setEnviando(true);
    try {
      await servico.resolver(transacao.id, acao, motivo.trim());
      aoResolver(`Pendência ${transacao.referenciaExterna} resolvida.`);
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <Janela titulo={`Resolver ${transacao.referenciaExterna}`} aoFechar={aoFechar}>
      <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label="Resolver pendência">
        <p>
          {transacao.tipo === 'VENDA' ? 'Venda' : 'Estorno'} de {reais(transacao.valorBruto)} em {MEIOS[transacao.meio]}
          {transacao.divergencia ? ` · ${DIVERGENCIAS[transacao.divergencia]}` : ''}
          {transacao.valorSistema !== null ? ` · PDV ${reais(transacao.valorSistema)}` : ''}
        </p>
        <label>
          Decisão
          <select value={acao} onChange={(e) => setAcao(e.target.value as AcaoResolucao)}>
            {acoesPermitidas.map((a) => (
              <option key={a} value={a}>
                {ACOES[a]}
              </option>
            ))}
          </select>
          {acoesPermitidas.length === 1 && <span className="gestao__dica">Estorno fora do sistema só vale para transação sem registro no PDV.</span>}
        </label>
        <label>
          Motivo
          <input value={motivo} onChange={(e) => setMotivo(e.target.value)} maxLength={200} autoComplete="off" />
        </label>
        {erro && (
          <p role="alert" className="estado estado--erro">
            ✖ {erro}
          </p>
        )}
        <div className="gestao__acoes">
          <button type="submit" disabled={enviando}>
            {enviando ? 'Resolvendo…' : 'Confirmar decisão'}
          </button>
        </div>
      </form>
    </Janela>
  );
}
