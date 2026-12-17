import {
  ErroApi,
  type AnaliseSaldosAbertura,
  type CargaSaldosAbertura,
  type ConciliacaoSaldosAbertura,
  type ItemSaldoAbertura,
  type NovaCargaSaldosAbertura,
  type PlanilhaSaldosAbertura,
  type TipoSaldoAbertura,
} from '@mercadinho/contracts';
import { useCallback, useEffect, useRef, useState, type ChangeEvent } from 'react';
import { Janela } from '../layout/Janela';
import { formatarMoeda, paraCentavos } from '../pdv/dinheiro';
import { useChavePorConteudo } from '../financeiro/ContasReceber';

/** Operações da API usadas pela tela (`clienteSaldosAbertura`). */
export interface ServicoSaldosAbertura {
  simular: (planilha: PlanilhaSaldosAbertura) => Promise<AnaliseSaldosAbertura>;
  importar: (carga: NovaCargaSaldosAbertura) => Promise<CargaSaldosAbertura>;
  cargas: () => Promise<CargaSaldosAbertura[]>;
  carga: (id: string) => Promise<CargaSaldosAbertura>;
  segregados: () => Promise<ItemSaldoAbertura[]>;
}

export interface PermissoesSaldosAbertura {
  /** FINANCEIRO_GERENCIAR: simular e importar. Sem isso, só consulta. */
  gerenciar: boolean;
}

const mensagem = (e: unknown): string =>
  e instanceof ErroApi ? e.message : 'Não foi possível concluir. Confira a conexão e tente de novo.';
const reais = (v: number | null | undefined) => (v === null || v === undefined ? '—' : formatarMoeda(paraCentavos(v)));
const dia = (iso: string | null) => (iso ? iso.slice(0, 10).split('-').reverse().join('/') : '—');
const dataHora = (iso: string) => new Date(iso).toLocaleString('pt-BR', { dateStyle: 'short', timeStyle: 'short' });
const hoje = () => {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
};

const TIPOS: Record<TipoSaldoAbertura, string> = {
  RECEBER_FIADO: 'Fiado a receber',
  PAGAR: 'Contas a pagar',
  CREDITO_FORNECEDOR: 'Crédito de fornecedor',
};
const SITUACOES: Record<string, string> = {
  IMPORTADO: 'Importado',
  REGISTRADO: 'Só registrado',
  EXISTENTE: 'Já importado',
  SEGREGADO: 'Segregado para revisão',
  ERRO: 'Com erro',
};

/** Aceita "1234,56" ou "1234.56"; vazio é "sem controle". Retorna `undefined` para vazio e `null` para inválido. */
function lerControle(texto: string): number | undefined | null {
  const t = texto.trim();
  if (!t) return undefined;
  if (!/^\d{1,12}(?:[.,]\d{1,2})?$/.test(t)) return null;
  return Number(t.replace(',', '.'));
}

function lerArquivo(arquivo: File): Promise<string> {
  if (typeof arquivo.text === 'function') return arquivo.text();
  return new Promise((resolve, reject) => {
    const leitor = new FileReader();
    leitor.onload = () => resolve(String(leitor.result ?? ''));
    leitor.onerror = () => reject(leitor.error);
    leitor.readAsText(arquivo);
  });
}

type Bloco = 'nova' | 'cargas' | 'segregados';

/**
 * Saldos financeiros de abertura (MIG-02): simula, concilia e importa a caderneta de fiado, as contas a pagar em aberto
 * e os créditos de fornecedor da operação anterior. A API classifica as linhas, confere o total de controle e garante
 * que reenviar não duplica título; a tela só conduz a simulação antes da importação e mostra o que ficou segregado.
 * O valor importado é saldo de abertura: não vira receita nem despesa do período.
 */
export function SaldosAbertura({ servico, permissoes }: { servico: ServicoSaldosAbertura; permissoes: PermissoesSaldosAbertura }) {
  const [bloco, setBloco] = useState<Bloco>(permissoes.gerenciar ? 'nova' : 'cargas');
  const [recarga, setRecarga] = useState(0);
  return (
    <section className="gestao" aria-label="Saldos de abertura">
      <h2>Saldos de abertura</h2>
      <div className="gestao__barra" role="tablist" aria-label="Áreas dos saldos de abertura">
        {permissoes.gerenciar && (
          <button type="button" role="tab" aria-selected={bloco === 'nova'} onClick={() => setBloco('nova')}>
            Nova carga
          </button>
        )}
        <button type="button" role="tab" aria-selected={bloco === 'cargas'} onClick={() => setBloco('cargas')}>
          Cargas anteriores
        </button>
        <button type="button" role="tab" aria-selected={bloco === 'segregados'} onClick={() => setBloco('segregados')}>
          Segregados
        </button>
      </div>
      {bloco === 'nova' && permissoes.gerenciar && (
        <NovaCarga servico={servico} aoImportar={() => setRecarga((n) => n + 1)} />
      )}
      {bloco === 'cargas' && <Cargas servico={servico} recarga={recarga} />}
      {bloco === 'segregados' && <Segregados servico={servico} recarga={recarga} />}
    </section>
  );
}

function NovaCarga({ servico, aoImportar }: { servico: ServicoSaldosAbertura; aoImportar: () => void }) {
  const [dataCorte, setDataCorte] = useState('');
  const [origem, setOrigem] = useState('');
  const [csv, setCsv] = useState('');
  const [arquivoNome, setArquivoNome] = useState<string | undefined>();
  const [ctrlReceber, setCtrlReceber] = useState('');
  const [ctrlPagar, setCtrlPagar] = useState('');
  const [ctrlCredito, setCtrlCredito] = useState('');
  const [analise, setAnalise] = useState<{ assinatura: string; dados: AnaliseSaldosAbertura } | null>(null);
  const [erro, setErro] = useState<string | null>(null);
  const [ok, setOk] = useState<string | null>(null);
  const [ocupado, setOcupado] = useState(false);
  const [confirmando, setConfirmando] = useState(false);
  const trava = useRef(false);
  const chavePara = useChavePorConteudo();

  const controles = [lerControle(ctrlReceber), lerControle(ctrlPagar), lerControle(ctrlCredito)];
  const assinatura = JSON.stringify([dataCorte, csv, controles]);
  const atual = analise?.assinatura === assinatura;
  const divergente = (analise?.dados.conciliacao.divergencias.length ?? 0) > 0;

  const montar = (): PlanilhaSaldosAbertura | null => {
    if (!dataCorte) return (setErro('Informe a data de corte.'), null);
    if (dataCorte > hoje()) return (setErro('A data de corte não pode ser futura.'), null);
    if (!csv.trim()) return (setErro('Escolha o arquivo CSV ou cole a planilha.'), null);
    if (controles.some((c) => c === null)) return (setErro('Total de controle inválido: use números como 1234,56.'), null);
    const [receber, pagar, credito] = controles as (number | undefined)[];
    return {
      dataCorte,
      csv,
      ...(receber !== undefined ? { totalControleReceber: receber } : {}),
      ...(pagar !== undefined ? { totalControlePagar: pagar } : {}),
      ...(credito !== undefined ? { totalControleCredito: credito } : {}),
    };
  };

  const escolherArquivo = async (e: ChangeEvent<HTMLInputElement>) => {
    const f = e.target.files?.[0];
    if (!f) return;
    try {
      setCsv(await lerArquivo(f));
      setArquivoNome(f.name);
      setErro(null);
    } catch {
      setErro('Não foi possível ler o arquivo.');
    }
  };

  const simular = async () => {
    setOk(null);
    const planilha = montar();
    if (!planilha || trava.current) return;
    trava.current = true;
    setOcupado(true);
    try {
      setAnalise({ assinatura, dados: await servico.simular(planilha) });
      setErro(null);
    } catch (e) {
      setErro(mensagem(e));
    } finally {
      trava.current = false;
      setOcupado(false);
    }
  };

  const importar = async () => {
    const planilha = montar();
    if (!planilha || !analise || !atual || trava.current) return;
    if (origem.trim().length < 3 || origem.trim().length > 120) return setErro('Informe a origem dos dados (3 a 120 caracteres).');
    trava.current = true;
    setOcupado(true);
    try {
      const carga = await servico.importar({
        ...planilha,
        chaveCarga: chavePara(assinatura),
        origemDados: origem.trim(),
        ...(arquivoNome ? { arquivoNome } : {}),
      });
      setOk(
        `Carga importada: ${carga.importados} título(s), ${carga.registrados} só registrado(s), ${carga.existentes} já existente(s), ` +
          `${carga.segregados} segregado(s), ${carga.linhasComErro} com erro.`,
      );
      setAnalise(null);
      setConfirmando(false);
      setErro(null);
      aoImportar();
    } catch (e) {
      setErro(mensagem(e));
      setConfirmando(false);
    } finally {
      trava.current = false;
      setOcupado(false);
    }
  };

  const pedirImportacao = () => {
    if (!analise || !atual) return;
    const pendente = analise.dados.segregados + analise.dados.comErro;
    if (pendente > 0 && !confirmando) return setConfirmando(true);
    void importar();
  };

  return (
    <div className="gestao__form">
      <p className="gestao__dica">
        Planilha CSV com uma linha por título ou crédito: tipo (FIADO, PAGAR ou CREDITO), documento, pessoa, referência,
        vencimento, valor original, valor baixado e saldo. Simule primeiro: a simulação não grava nada.
      </p>
      <label>
        Data de corte
        <input type="date" value={dataCorte} max={hoje()} onChange={(e) => setDataCorte(e.target.value)} />
      </label>
      <label>
        Origem dos dados
        <input value={origem} maxLength={120} onChange={(e) => setOrigem(e.target.value)} placeholder="Ex.: caderneta de fiado de 2026" />
      </label>
      <label>
        Arquivo CSV
        <input type="file" accept=".csv,text/csv,text/plain" onChange={(e) => void escolherArquivo(e)} />
      </label>
      <label>
        Ou cole a planilha
        <textarea value={csv} rows={6} onChange={(e) => { setCsv(e.target.value); setArquivoNome(undefined); }} />
      </label>
      <label>
        Total de controle — fiado a receber (R$, opcional)
        <input inputMode="decimal" value={ctrlReceber} onChange={(e) => setCtrlReceber(e.target.value)} />
      </label>
      <label>
        Total de controle — contas a pagar (R$, opcional)
        <input inputMode="decimal" value={ctrlPagar} onChange={(e) => setCtrlPagar(e.target.value)} />
      </label>
      <label>
        Total de controle — crédito de fornecedor (R$, opcional)
        <input inputMode="decimal" value={ctrlCredito} onChange={(e) => setCtrlCredito(e.target.value)} />
      </label>
      {erro && <p className="estado estado--erro" role="alert">{erro}</p>}
      {ok && <p className="estado estado--ok" role="status">{ok}</p>}
      <div className="gestao__acoes">
        <button type="button" disabled={ocupado} onClick={() => void simular()}>
          {ocupado && !analise ? 'Simulando…' : 'Simular'}
        </button>
        <button type="button" className="botao-primario" disabled={ocupado || !analise || !atual || divergente} onClick={pedirImportacao}>
          Importar
        </button>
      </div>
      {divergente && atual && (
        <p className="estado estado--alerta">
          O total de controle não fecha com a planilha. Corrija o total ou a planilha e simule de novo para liberar a importação.
        </p>
      )}
      {analise && !atual && (
        <p className="estado estado--alerta">A planilha ou os dados mudaram depois da simulação. Simule de novo para importar.</p>
      )}
      {confirmando && analise && (
        <div role="alertdialog" aria-label="Confirmar importação" className="estado estado--alerta">
          <p>
            Há {analise.dados.segregados} linha(s) segregada(s) e {analise.dados.comErro} com erro. Elas não viram título: ficam
            para revisão. Importar o restante mesmo assim?
          </p>
          <div className="gestao__acoes">
            <button type="button" className="botao-primario" disabled={ocupado} onClick={() => void importar()}>
              Importar o restante
            </button>
            <button type="button" onClick={() => setConfirmando(false)}>Cancelar</button>
          </div>
        </div>
      )}
      {analise && <ResultadoSimulacao analise={analise.dados} />}
    </div>
  );
}

function ResultadoSimulacao({ analise }: { analise: AnaliseSaldosAbertura }) {
  const comProblema = analise.linhas.filter((l) => l.problemas.length > 0 || l.situacao === 'SEGREGADO' || l.situacao === 'ERRO');
  return (
    <div aria-label="Resultado da simulação">
      <h3>Simulação (nada foi gravado)</h3>
      <p>
        Corte em {dia(analise.dataCorte)} · {analise.totalLinhas} linha(s): {analise.importaveis} a importar,{' '}
        {analise.registrados} só registrada(s), {analise.existentes} já existente(s), {analise.segregados} segregada(s),{' '}
        {analise.comErro} com erro.
      </p>
      <Conciliacao conciliacao={analise.conciliacao} />
      {comProblema.length > 0 && (
        <>
          <h4>Linhas que pedem atenção</h4>
          <ul className="gestao__lista" aria-label="Linhas com problema">
            {comProblema.map((l) => (
              <li key={l.linha} className="gestao__cartao">
                <p>
                  <strong>Linha {l.linha}</strong> · {l.pessoa || 'sem pessoa'} · {SITUACOES[l.situacao] ?? l.situacao}
                  {l.saldo !== null ? ` · saldo ${reais(l.saldo)}` : ''}
                </p>
                {l.problemas.map((p) => (
                  <p key={`${p.codigo}-${p.mensagem}`} className="gestao__dica">{p.mensagem}</p>
                ))}
              </li>
            ))}
          </ul>
        </>
      )}
    </div>
  );
}

function Conciliacao({ conciliacao, noFinanceiro = false }: { conciliacao: ConciliacaoSaldosAbertura; noFinanceiro?: boolean }) {
  return (
    <div>
      <p className={conciliacao.conciliado ? 'estado estado--ok' : 'estado estado--alerta'}>
        {conciliacao.conciliado ? 'Conciliado: os totais fecham.' : 'Há pendências ou divergências na conciliação.'}
      </p>
      <table className="gestao__tabela" aria-label="Conciliação por tipo">
        <thead>
          <tr>
            <th>Tipo</th>
            <th>Linhas</th>
            <th>Saldo da planilha</th>
            <th>A importar</th>
            <th>Segregado</th>
            <th>Controle</th>
            <th>Diferença</th>
            {noFinanceiro && <th>No financeiro</th>}
            {noFinanceiro && <th>Diferença</th>}
          </tr>
        </thead>
        <tbody>
          {conciliacao.totais.map((t) => (
            <tr key={t.tipo}>
              <td>{TIPOS[t.tipo]}</td>
              <td>{t.linhas}</td>
              <td>{reais(t.saldoOrigem)}</td>
              <td>{reais(t.saldoImportado + t.saldoExistente)}</td>
              <td>{reais(t.saldoSegregado)}</td>
              <td>{reais(t.controle)}</td>
              <td>{reais(t.diferencaControle)}</td>
              {noFinanceiro && <td>{reais(t.saldoNoFinanceiro)}</td>}
              {noFinanceiro && <td>{reais(t.diferencaFinanceiro)}</td>}
            </tr>
          ))}
        </tbody>
      </table>
      {conciliacao.divergencias.length > 0 && (
        <ul aria-label="Divergências" className="estado estado--erro">
          {conciliacao.divergencias.map((d) => <li key={d}>{d}</li>)}
        </ul>
      )}
      {conciliacao.pendencias.length > 0 && (
        <ul aria-label="Pendências" className="estado estado--alerta">
          {conciliacao.pendencias.map((d) => <li key={d}>{d}</li>)}
        </ul>
      )}
    </div>
  );
}

function Cargas({ servico, recarga }: { servico: ServicoSaldosAbertura; recarga: number }) {
  const [lista, setLista] = useState<CargaSaldosAbertura[] | null>(null);
  const [erro, setErro] = useState<string | null>(null);
  const [aberta, setAberta] = useState<string | null>(null);
  useEffect(() => {
    servico.cargas().then(
      (l) => {
        setLista(l);
        setErro(null);
      },
      (e) => setErro(mensagem(e)),
    );
  }, [servico, recarga]);
  return (
    <>
      {erro && <p className="estado estado--erro" role="alert">{erro}</p>}
      {lista === null && !erro && <p className="gestao__dica">Carregando…</p>}
      {lista?.length === 0 && <p className="gestao__dica">Nenhuma carga importada ainda.</p>}
      <ul className="gestao__lista" aria-label="Cargas importadas">
        {lista?.map((c) => (
          <li key={c.id} className="gestao__cartao">
            <p>
              <strong>{c.origemDados}</strong> · corte em {dia(c.dataCorte)} · importada em {dataHora(c.criadoEm)}
            </p>
            <p className="gestao__dica">
              {c.totalLinhas} linha(s): {c.importados} título(s), {c.registrados} só registrado(s), {c.existentes} já
              existente(s), {c.segregados} segregado(s), {c.linhasComErro} com erro{c.arquivoNome ? ` · ${c.arquivoNome}` : ''}
            </p>
            <div className="gestao__acoes">
              <button type="button" onClick={() => setAberta(c.id)}>Ver conciliação</button>
            </div>
          </li>
        ))}
      </ul>
      {aberta && (
        <Janela titulo="Carga de saldos de abertura" aoFechar={() => setAberta(null)}>
          <DetalheCarga servico={servico} id={aberta} />
        </Janela>
      )}
    </>
  );
}

function DetalheCarga({ servico, id }: { servico: ServicoSaldosAbertura; id: string }) {
  const [carga, setCarga] = useState<CargaSaldosAbertura | null>(null);
  const [erro, setErro] = useState<string | null>(null);
  useEffect(() => {
    servico.carga(id).then(setCarga, (e) => setErro(mensagem(e)));
  }, [servico, id]);
  if (erro) return <p className="estado estado--erro" role="alert">{erro}</p>;
  if (!carga) return <p className="gestao__dica">Carregando…</p>;
  return (
    <div className="gestao__form">
      <p>
        <strong>{carga.origemDados}</strong> · corte em {dia(carga.dataCorte)}
      </p>
      <p className="gestao__dica">
        Saldo de abertura: não é receita nem despesa do período. A coluna "No financeiro" confere o que de fato entrou nas contas.
      </p>
      {carga.conciliacao && <Conciliacao conciliacao={carga.conciliacao} noFinanceiro />}
      <ItensSaldo itens={carga.itens} rotulo="Itens da carga" />
    </div>
  );
}

function ItensSaldo({ itens, rotulo }: { itens: ItemSaldoAbertura[]; rotulo: string }) {
  if (itens.length === 0) return <p className="gestao__dica">Nenhum item.</p>;
  return (
    <ul className="gestao__lista" aria-label={rotulo}>
      {itens.map((i) => (
        <li key={i.id} className="gestao__cartao">
          <p>
            <strong>Linha {i.linha}</strong> · {i.tipo ? TIPOS[i.tipo] : 'tipo inválido'} · {i.pessoaNome ?? 'sem pessoa'} ·{' '}
            {SITUACOES[i.situacao] ?? i.situacao}
          </p>
          <p className="gestao__dica">
            {i.documentoRef ? `Ref. ${i.documentoRef} · ` : ''}vencimento {dia(i.vencimento)} · original {reais(i.valorOriginal)} ·
            baixado {reais(i.valorBaixado)} · saldo {reais(i.saldo)}
          </p>
          {i.mensagem && <p className="gestao__dica">{i.mensagem}</p>}
        </li>
      ))}
    </ul>
  );
}

function Segregados({ servico, recarga }: { servico: ServicoSaldosAbertura; recarga: number }) {
  const [lista, setLista] = useState<ItemSaldoAbertura[] | null>(null);
  const [erro, setErro] = useState<string | null>(null);
  const carregar = useCallback(() => {
    servico.segregados().then(
      (l) => {
        setLista(l);
        setErro(null);
      },
      (e) => setErro(mensagem(e)),
    );
  }, [servico]);
  useEffect(() => {
    carregar();
  }, [carregar, recarga]);
  return (
    <>
      <p className="gestao__dica">
        Linhas sem cliente ou fornecedor vinculado e valores divergentes ficam aqui para revisão. Elas não viram título.
        Revise com a loja, corrija a planilha e simule de novo.
      </p>
      {erro && <p className="estado estado--erro" role="alert">{erro}</p>}
      {lista === null && !erro && <p className="gestao__dica">Carregando…</p>}
      {lista?.length === 0 && <p className="gestao__dica">Nenhuma linha segregada.</p>}
      {lista && lista.length > 0 && <ItensSaldo itens={lista} rotulo="Linhas segregadas" />}
    </>
  );
}
