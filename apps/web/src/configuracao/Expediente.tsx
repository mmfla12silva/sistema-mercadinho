import { ErroApi, type CalendarioExpedienteLoja, type PoliticaIdentificacaoLoja } from '@mercadinho/contracts';
import { useCallback, useEffect, useState, type FormEvent } from 'react';

export interface ServicoExpediente {
  calendarioExpediente: () => Promise<CalendarioExpedienteLoja>;
  gravarCalendarioExpediente: (calendario: CalendarioExpedienteLoja) => Promise<CalendarioExpedienteLoja>;
  politicaIdentificacao: () => Promise<PoliticaIdentificacaoLoja>;
  gravarPoliticaIdentificacao: (valorMinimo: number | null) => Promise<PoliticaIdentificacaoLoja>;
}

/** Dia da semana ISO (1 = segunda ... 6 = sábado). O domingo já é dia sem expediente e não entra aqui. */
const DIAS: { iso: number; nome: string }[] = [
  { iso: 1, nome: 'Segunda-feira' },
  { iso: 2, nome: 'Terça-feira' },
  { iso: 3, nome: 'Quarta-feira' },
  { iso: 4, nome: 'Quinta-feira' },
  { iso: 5, nome: 'Sexta-feira' },
  { iso: 6, nome: 'Sábado' },
];

const mensagem = (e: unknown): string =>
  e instanceof ErroApi ? e.message : 'Não foi possível concluir. Confira a conexão e tente de novo.';
const dataBr = (iso: string) => iso.split('-').reverse().join('/');
const moeda = (n: number) => n.toLocaleString('pt-BR', { style: 'currency', currency: 'BRL' });
/** Aceita "50", "50,5" e "1.250,00"; devolve null se não for um valor monetário com até 2 casas. */
export function lerValor(texto: string): number | null {
  const t = texto.trim().replace(/\./g, '').replace(',', '.');
  if (!/^\d+(\.\d{1,2})?$/.test(t)) return null;
  return Number(t);
}

/**
 * Expediente da loja e identificação por valor (CFG-01). O calendário soma datas avulsas (feriado municipal, recesso)
 * e dias da semana ao domingo e aos feriados nacionais, que já valem sem cadastro; o vencimento do fiado que cair num
 * deles passa para o próximo dia com expediente. A identificação por valor exige cliente cadastrado na venda a partir
 * do valor informado. As duas regras valem para operações futuras e a API decide e audita; a tela só as reflete.
 */
export function Expediente({ servico, podeEditar, online = true }: { servico: ServicoExpediente; podeEditar: boolean; online?: boolean }) {
  const [calendario, setCalendario] = useState<CalendarioExpedienteLoja | null>(null);
  const [exigir, setExigir] = useState(false);
  const [valorTexto, setValorTexto] = useState('');
  const [erro, setErro] = useState<string | null>(null);
  const [okCalendario, setOkCalendario] = useState<string | null>(null);
  const [okIdentificacao, setOkIdentificacao] = useState<string | null>(null);
  const [erroCalendario, setErroCalendario] = useState<string | null>(null);
  const [erroIdentificacao, setErroIdentificacao] = useState<string | null>(null);
  const [salvando, setSalvando] = useState<'calendario' | 'identificacao' | null>(null);
  const [novaData, setNovaData] = useState('');
  const [novaDescricao, setNovaDescricao] = useState('');

  const aplicarIdentificacao = (p: PoliticaIdentificacaoLoja) => {
    setExigir(p.valorMinimo != null);
    setValorTexto(p.valorMinimo != null ? p.valorMinimo.toFixed(2).replace('.', ',') : '');
  };

  const carregar = useCallback(() => {
    Promise.all([servico.calendarioExpediente(), servico.politicaIdentificacao()]).then(
      ([c, p]) => {
        setCalendario(c);
        aplicarIdentificacao(p);
        setErro(null);
      },
      (e) => setErro(mensagem(e)),
    );
  }, [servico]);
  useEffect(() => carregar(), [carregar]);

  const desabilitado = !podeEditar || !online;

  function alternarDia(iso: number) {
    if (!calendario) return;
    const dias = calendario.diasSemana.includes(iso) ? calendario.diasSemana.filter((d) => d !== iso) : [...calendario.diasSemana, iso].sort();
    setCalendario({ ...calendario, diasSemana: dias });
    setOkCalendario(null);
  }

  function adicionarData(e: FormEvent) {
    e.preventDefault();
    if (!calendario) return;
    const descricao = novaDescricao.trim();
    if (!novaData || !descricao) return setErroCalendario('Informe a data e a descrição (por exemplo, o nome do feriado).');
    if (calendario.datas.some((d) => d.data === novaData)) return setErroCalendario(`A data ${dataBr(novaData)} já está na lista.`);
    setErroCalendario(null);
    setOkCalendario(null);
    setCalendario({ ...calendario, datas: [...calendario.datas, { data: novaData, descricao }].sort((a, b) => a.data.localeCompare(b.data)) });
    setNovaData('');
    setNovaDescricao('');
  }

  function removerData(data: string) {
    if (!calendario) return;
    setOkCalendario(null);
    setCalendario({ ...calendario, datas: calendario.datas.filter((d) => d.data !== data) });
  }

  async function salvarCalendario() {
    if (!calendario) return;
    setSalvando('calendario');
    setErroCalendario(null);
    setOkCalendario(null);
    try {
      setCalendario(await servico.gravarCalendarioExpediente(calendario));
      setOkCalendario('Expediente salvo. Vale para vencimentos futuros; os títulos já emitidos mantêm a data.');
    } catch (falha) {
      setErroCalendario(mensagem(falha));
    } finally {
      setSalvando(null);
    }
  }

  async function salvarIdentificacao(e: FormEvent) {
    e.preventDefault();
    setErroIdentificacao(null);
    setOkIdentificacao(null);
    let valor: number | null = null;
    if (exigir) {
      valor = lerValor(valorTexto);
      if (valor === null || valor <= 0) return setErroIdentificacao('Informe um valor maior que zero, com até 2 casas decimais.');
    }
    setSalvando('identificacao');
    try {
      const gravada = await servico.gravarPoliticaIdentificacao(valor);
      aplicarIdentificacao(gravada);
      setOkIdentificacao(
        gravada.valorMinimo == null
          ? 'Identificação opcional fora do fiado. Vale para as próximas vendas.'
          : `Vendas a partir de ${moeda(gravada.valorMinimo)} exigem cliente identificado. Vale para as próximas vendas.`,
      );
    } catch (falha) {
      setErroIdentificacao(mensagem(falha));
    } finally {
      setSalvando(null);
    }
  }

  return (
    <section className="gestao" aria-label="Expediente e identificação">
      <h2>Expediente e identificação</h2>
      {!online && (
        <p role="status" className="estado estado--alerta">
          Sem conexão: a configuração só pode ser consultada e alterada online.
        </p>
      )}
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      {!podeEditar && <p className="gestao__dica">Você pode consultar, mas só quem configura a loja altera estas regras.</p>}

      <h3>Dias sem expediente</h3>
      <p className="gestao__dica">
        Domingos e feriados nacionais já valem sem cadastro. O vencimento do fiado que cair em um dia sem expediente passa para o próximo dia com
        expediente.
      </p>
      {calendario === null ? (
        <p>Carregando…</p>
      ) : (
        <>
          <fieldset disabled={desabilitado}>
            <legend>Dias da semana sem expediente</legend>
            {DIAS.map((d) => (
              <label key={d.iso} style={{ display: 'inline-flex', gap: '0.35rem', marginRight: '1rem' }}>
                <input type="checkbox" checked={calendario.diasSemana.includes(d.iso)} onChange={() => alternarDia(d.iso)} />
                {d.nome}
              </label>
            ))}
          </fieldset>

          <form className="gestao__form" onSubmit={adicionarData} aria-label="Adicionar data sem expediente">
            <label>
              Data (feriado municipal, recesso)
              <input type="date" value={novaData} onChange={(e) => setNovaData(e.target.value)} disabled={desabilitado} />
            </label>
            <label>
              Descrição
              <input value={novaDescricao} onChange={(e) => setNovaDescricao(e.target.value)} maxLength={80} autoComplete="off" disabled={desabilitado} />
            </label>
            <div className="gestao__acoes">
              <button type="submit" disabled={desabilitado}>
                Adicionar data
              </button>
            </div>
          </form>

          {calendario.datas.length === 0 ? (
            <p>Nenhuma data cadastrada.</p>
          ) : (
            <ul className="gestao__cartoes" aria-label="Datas sem expediente">
              {calendario.datas.map((d) => (
                <li key={d.data}>
                  <strong>{dataBr(d.data)}</strong>
                  <span>{d.descricao}</span>
                  <div className="gestao__acoes">
                    <button type="button" disabled={desabilitado} onClick={() => removerData(d.data)}>
                      Remover {dataBr(d.data)}
                    </button>
                  </div>
                </li>
              ))}
            </ul>
          )}
          {erroCalendario && (
            <p role="alert" className="estado estado--erro">
              ✖ {erroCalendario}
            </p>
          )}
          {okCalendario && (
            <p role="status" className="estado estado--ok">
              ✔ {okCalendario}
            </p>
          )}
          <div className="gestao__acoes">
            <button type="button" disabled={desabilitado || salvando !== null} onClick={() => void salvarCalendario()}>
              {salvando === 'calendario' ? 'Salvando…' : 'Salvar expediente'}
            </button>
          </div>
        </>
      )}

      <h3>Identificação do cliente por valor</h3>
      <p className="gestao__dica">
        Fora do fiado a identificação é opcional. Se a loja definir um valor, a venda com total igual ou acima dele só fecha com cliente cadastrado
        (sem conexão, essa venda não é concluída).
      </p>
      <form className="gestao__form" onSubmit={(e) => void salvarIdentificacao(e)} aria-label="Identificação por valor">
        <label style={{ display: 'inline-flex', gap: '0.35rem' }}>
          <input type="checkbox" checked={exigir} disabled={desabilitado} onChange={(e) => setExigir(e.target.checked)} />
          Exigir cliente identificado a partir de um valor
        </label>
        {exigir && (
          <label>
            Valor mínimo da venda (R$)
            <input inputMode="decimal" value={valorTexto} onChange={(e) => setValorTexto(e.target.value)} disabled={desabilitado} autoComplete="off" />
          </label>
        )}
        {erroIdentificacao && (
          <p role="alert" className="estado estado--erro">
            ✖ {erroIdentificacao}
          </p>
        )}
        {okIdentificacao && (
          <p role="status" className="estado estado--ok">
            ✔ {okIdentificacao}
          </p>
        )}
        <div className="gestao__acoes">
          <button type="submit" disabled={desabilitado || salvando !== null}>
            {salvando === 'identificacao' ? 'Salvando…' : 'Salvar identificação'}
          </button>
        </div>
      </form>
    </section>
  );
}
