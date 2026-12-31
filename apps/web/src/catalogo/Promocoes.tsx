import { ErroApi, type FiltroPromocoes, type NovaPromocao, type Produto, type Promocao, type SituacaoPromocao, type TipoPromocao } from '@mercadinho/contracts';
import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { AvisoListaParcial, buscarTodas, useListaPaginada } from '../layout/listaPaginada';
import { formatarMoeda, lerValorEmCentavos, paraCentavos } from '../pdv/dinheiro';

export interface ServicoPromocoes {
  listar: (filtro?: FiltroPromocoes) => Promise<Promocao[]>;
  criar: (dados: NovaPromocao) => Promise<Promocao>;
  atualizar: (id: string, dados: NovaPromocao) => Promise<Promocao>;
  encerrar: (id: string, motivo: string) => Promise<Promocao>;
  buscarProdutos: (filtro: { q?: string; incluirInativos?: boolean; limite?: number; deslocamento?: number }) => Promise<Produto[]>;
}

const MAX_PRODUTOS = 200;
const mensagem = (e: unknown): string =>
  e instanceof ErroApi ? e.message : 'Não foi possível concluir. Confira a conexão e tente de novo.';
const reais = (valor: number) => formatarMoeda(paraCentavos(valor));
const numero = (n: number) => n.toLocaleString('pt-BR', { maximumFractionDigits: 3 });
const quando = (iso: string) => new Date(iso).toLocaleString('pt-BR', { dateStyle: 'short', timeStyle: 'short' });

const SITUACOES: Record<SituacaoPromocao, string> = { AGENDADA: 'Agendada', VIGENTE: 'Vigente', ENCERRADA: 'Encerrada', CANCELADA: 'Cancelada' };
const TIPOS: Record<TipoPromocao, string> = { PERCENTUAL: 'Percentual de desconto', PRECO_FIXO: 'Preço fixo por unidade' };

const pad = (n: number) => String(n).padStart(2, '0');
/** ISO (UTC) para o valor de um `datetime-local` no fuso do navegador. */
function paraCampoLocal(iso: string): string {
  const d = new Date(iso);
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

function regra(p: Promocao): string {
  const base = p.tipo === 'PERCENTUAL' ? `${numero(p.valor)}% de desconto` : `Preço de ${reais(p.valor)} por unidade`;
  return p.quantidadeMinima > 1 ? `${base} a partir de ${numero(p.quantidadeMinima)} unidades` : base;
}

/** Aceita "12,5" ou "12.5" com até 3 casas, maior que zero. */
function lerQuantidade(texto: string): number | null {
  const m = /^(\d{1,6})(?:[.,](\d{1,3}))?$/.exec(texto.trim());
  if (!m) return null;
  const n = Number(`${m[1]}.${m[2] ?? '0'}`);
  return n > 0 ? n : null;
}

interface Campos {
  nome: string;
  tipo: TipoPromocao;
  valor: string;
  quantidadeMinima: string;
  prioridade: string;
  acumulavel: boolean;
  inicio: string;
  fim: string;
}
const VAZIO: Campos = { nome: '', tipo: 'PERCENTUAL', valor: '', quantidadeMinima: '1', prioridade: '100', acumulavel: false, inicio: '', fim: '' };

/**
 * Promoções (CAT-03): cadastro, edição antes do início e encerramento. A API aplica a permissão, a vigência e a regra
 * de preço; a tela usa as mesmas faixas para orientar. Venda e devolução já feitas mantêm o preço aplicado.
 */
export function Promocoes({ servico }: { servico: ServicoPromocoes }) {
  const [situacao, setSituacao] = useState<SituacaoPromocao | ''>('');
  const [nomes, setNomes] = useState<Record<string, string>>({});
  const [aviso, setAviso] = useState<string | null>(null);
  const [formulario, setFormulario] = useState<{ promocao: Promocao | null } | null>(null);
  const [encerrando, setEncerrando] = useState<Promocao | null>(null);

  const buscarPagina = useCallback(
    (limite: number, deslocamento: number) => servico.listar({ ...(situacao ? { situacao } : {}), limite, deslocamento }),
    [servico, situacao],
  );
  const pagina = useListaPaginada(buscarPagina);
  const lista = pagina.lista ?? [];
  const carregando = pagina.carregando;
  const erro = pagina.falha ? mensagem(pagina.falha) : null;
  const carregar = pagina.recarregar;

  useEffect(() => {
    buscarTodas((limite, deslocamento) => servico.buscarProdutos({ incluirInativos: true, limite, deslocamento }))
      .then((ps) => setNomes(Object.fromEntries(ps.map((p) => [p.id, `${p.sku} · ${p.descricao}`]))))
      .catch(() => undefined);
  }, [servico]);

  const nomeDe = (id: string) => nomes[id] ?? 'Produto da loja';

  function depois(texto: string) {
    setAviso(texto);
    setFormulario(null);
    setEncerrando(null);
    carregar();
  }

  return (
    <section className="gestao" aria-label="Promoções">
      <h2>Promoções</h2>
      <div className="gestao__barra">
        <label>
          Situação
          <select value={situacao} onChange={(e) => setSituacao(e.target.value as SituacaoPromocao | '')}>
            <option value="">Todas</option>
            {(Object.keys(SITUACOES) as SituacaoPromocao[]).map((s) => (
              <option key={s} value={s}>
                {SITUACOES[s]}
              </option>
            ))}
          </select>
        </label>
        <button type="button" onClick={carregar}>
          Atualizar
        </button>
        <button type="button" onClick={() => { setAviso(null); setEncerrando(null); setFormulario({ promocao: null }); }}>
          Nova promoção
        </button>
      </div>
      {aviso && (
        <p role="status" className="estado estado--ok">
          ✔ {aviso}
        </p>
      )}
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}{' '}
          <button type="button" onClick={carregar}>
            Tentar de novo
          </button>
        </p>
      )}
      {formulario && (
        <FormPromocao
          key={formulario.promocao?.id ?? 'nova'}
          servico={servico}
          promocao={formulario.promocao}
          nomes={nomes}
          aoSalvar={(p, editou) => depois(editou ? `Promoção "${p.nome}" atualizada.` : `Promoção "${p.nome}" cadastrada.`)}
          aoCancelar={() => setFormulario(null)}
        />
      )}
      {encerrando && (
        <FormEncerrar
          key={encerrando.id}
          servico={servico}
          promocao={encerrando}
          aoEncerrar={(p) => depois(p.situacao === 'CANCELADA' ? `Promoção "${p.nome}" cancelada.` : `Promoção "${p.nome}" encerrada.`)}
          aoCancelar={() => setEncerrando(null)}
        />
      )}
      {carregando && !erro && <p role="status">Carregando promoções…</p>}
      {!carregando && !erro && lista.length === 0 && <p>Nenhuma promoção{situacao ? ` ${SITUACOES[situacao].toLowerCase()}` : ''}.</p>}
      {lista.length > 0 && (
        <ul className="gestao__cartoes" aria-label="Lista de promoções">
          {lista.map((p) => (
            <li key={p.id} className="gestao__cartao">
              <span className="gestao__sku">{SITUACOES[p.situacao]}</span>
              <strong>{p.nome}</strong>
              <span>{regra(p)}</span>
              <span className="gestao__sku">
                {quando(p.inicio)} até {quando(p.fim)} (fim exclusivo)
              </span>
              <span className="gestao__sku">
                Prioridade {p.prioridade} · {p.acumulavel ? 'acumula com outras acumuláveis' : 'não acumula'}
              </span>
              <span className="gestao__dica">
                {p.produtoIds.length} produto(s): {p.produtoIds.slice(0, 3).map(nomeDe).join('; ')}
                {p.produtoIds.length > 3 ? `; e mais ${p.produtoIds.length - 3}` : ''}
              </span>
              {p.motivoEncerramento && <span className="gestao__dica">Motivo: {p.motivoEncerramento}</span>}
              <span className="gestao__acoes">
                {p.situacao === 'AGENDADA' && (
                  <button type="button" onClick={() => { setAviso(null); setEncerrando(null); setFormulario({ promocao: p }); }} aria-label={`Editar ${p.nome}`}>
                    Editar
                  </button>
                )}
                {(p.situacao === 'AGENDADA' || p.situacao === 'VIGENTE') && (
                  <button type="button" onClick={() => { setAviso(null); setFormulario(null); setEncerrando(p); }} aria-label={`${p.situacao === 'VIGENTE' ? 'Encerrar' : 'Cancelar'} ${p.nome}`}>
                    {p.situacao === 'VIGENTE' ? 'Encerrar agora' : 'Cancelar'}
                  </button>
                )}
              </span>
            </li>
          ))}
        </ul>
      )}
      <AvisoListaParcial pagina={pagina} nome="promoções" />
    </section>
  );
}

function FormPromocao({
  servico,
  promocao,
  nomes,
  aoSalvar,
  aoCancelar,
}: {
  servico: ServicoPromocoes;
  promocao: Promocao | null;
  nomes: Record<string, string>;
  aoSalvar: (p: Promocao, editou: boolean) => void;
  aoCancelar: () => void;
}) {
  const [c, setC] = useState<Campos>(
    promocao
      ? {
          nome: promocao.nome,
          tipo: promocao.tipo,
          valor: String(promocao.valor).replace('.', ','),
          quantidadeMinima: String(promocao.quantidadeMinima).replace('.', ','),
          prioridade: String(promocao.prioridade),
          acumulavel: promocao.acumulavel,
          inicio: paraCampoLocal(promocao.inicio),
          fim: paraCampoLocal(promocao.fim),
        }
      : VAZIO,
  );
  const [produtoIds, setProdutoIds] = useState<string[]>(promocao?.produtoIds ?? []);
  const [escolhidos, setEscolhidos] = useState<Record<string, string>>({});
  const [busca, setBusca] = useState('');
  const [achados, setAchados] = useState<Produto[]>([]);
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);

  const set = <K extends keyof Campos>(k: K, v: Campos[K]) => setC((atual) => ({ ...atual, [k]: v }));
  const nomeDe = (id: string) => escolhidos[id] ?? nomes[id] ?? 'Produto da loja';

  async function procurar() {
    setErro(null);
    try {
      setAchados(await servico.buscarProdutos({ q: busca.trim(), limite: 8 }));
    } catch (x) {
      setErro(mensagem(x));
    }
  }

  function adicionar(p: Produto) {
    if (produtoIds.includes(p.id)) return;
    if (produtoIds.length >= MAX_PRODUTOS) return setErro(`No máximo ${MAX_PRODUTOS} produtos por promoção.`);
    setErro(null);
    setProdutoIds([...produtoIds, p.id]);
    setEscolhidos({ ...escolhidos, [p.id]: `${p.sku} · ${p.descricao}` });
  }

  async function enviar(e: FormEvent) {
    e.preventDefault();
    const nome = c.nome.trim();
    if (nome.length < 3 || nome.length > 80) return setErro('O nome deve ter de 3 a 80 caracteres.');
    let valor: number;
    if (c.tipo === 'PERCENTUAL') {
      const centavos = lerValorEmCentavos(c.valor);
      if (centavos === null || centavos >= 10000) return setErro('O percentual deve ser maior que zero e menor que 100 (ex.: 12,5).');
      valor = centavos / 100;
    } else {
      const centavos = lerValorEmCentavos(c.valor);
      if (centavos === null) return setErro('Informe o preço promocional por unidade (ex.: 4,99).');
      valor = centavos / 100;
    }
    const quantidadeMinima = lerQuantidade(c.quantidadeMinima);
    if (quantidadeMinima === null) return setErro('A quantidade mínima deve ser maior que zero, com até 3 casas decimais.');
    const prioridade = Number(c.prioridade);
    if (!Number.isInteger(prioridade) || prioridade < 1 || prioridade > 999) return setErro('A prioridade deve ficar entre 1 (maior) e 999 (menor).');
    if (!c.inicio || !c.fim) return setErro('Informe o início e o fim da vigência.');
    const inicio = new Date(c.inicio);
    const fim = new Date(c.fim);
    if (!(fim > inicio)) return setErro('O fim da vigência deve ser depois do início.');
    if (!promocao && inicio.getTime() < Date.now() - 60_000) return setErro('O início não pode ser anterior a agora: promoção não vale retroativamente.');
    if (produtoIds.length === 0) return setErro('Escolha ao menos um produto.');
    setErro(null);
    setEnviando(true);
    try {
      const dados: NovaPromocao = { nome, tipo: c.tipo, valor, quantidadeMinima, prioridade, acumulavel: c.acumulavel, inicio: inicio.toISOString(), fim: fim.toISOString(), produtoIds };
      const salva = promocao ? await servico.atualizar(promocao.id, dados) : await servico.criar(dados);
      aoSalvar(salva, !!promocao);
    } catch (x) {
      setErro(mensagem(x));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label={promocao ? 'Editar promoção' : 'Nova promoção'}>
      <h3>{promocao ? `Editar "${promocao.nome}"` : 'Nova promoção'}</h3>
      <label>
        Nome da promoção
        <input value={c.nome} onChange={(e) => set('nome', e.target.value)} maxLength={80} autoComplete="off" />
      </label>
      <label>
        Tipo de promoção
        <select value={c.tipo} onChange={(e) => set('tipo', e.target.value as TipoPromocao)}>
          {(Object.keys(TIPOS) as TipoPromocao[]).map((t) => (
            <option key={t} value={t}>
              {TIPOS[t]}
            </option>
          ))}
        </select>
      </label>
      <label>
        {c.tipo === 'PERCENTUAL' ? 'Desconto (%)' : 'Preço promocional por unidade (R$)'}
        <input value={c.valor} onChange={(e) => set('valor', e.target.value)} inputMode="decimal" autoComplete="off" />
      </label>
      <label>
        Quantidade mínima
        <input value={c.quantidadeMinima} onChange={(e) => set('quantidadeMinima', e.target.value)} inputMode="decimal" autoComplete="off" />
      </label>
      <label>
        Prioridade (1 vence, até 999)
        <input value={c.prioridade} onChange={(e) => set('prioridade', e.target.value)} inputMode="numeric" autoComplete="off" />
      </label>
      <label>
        <input type="checkbox" checked={c.acumulavel} onChange={(e) => set('acumulavel', e.target.checked)} /> Acumula com outras promoções acumuláveis
      </label>
      <label>
        Início da vigência
        <input type="datetime-local" value={c.inicio} onChange={(e) => set('inicio', e.target.value)} />
      </label>
      <label>
        Fim da vigência
        <input type="datetime-local" value={c.fim} onChange={(e) => set('fim', e.target.value)} />
      </label>
      <p className="gestao__dica">O fim é exclusivo: a promoção deixa de valer no instante informado. O início não pode estar no passado.</p>

      <fieldset>
        <legend>Produtos ({produtoIds.length} de {MAX_PRODUTOS})</legend>
        <div className="gestao__barra">
          <label>
            Buscar produto (nome, SKU ou código)
            <input
              value={busca}
              onChange={(e) => setBusca(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === 'Enter') {
                  e.preventDefault();
                  void procurar();
                }
              }}
              autoComplete="off"
            />
          </label>
          <button type="button" onClick={() => void procurar()}>
            Buscar
          </button>
        </div>
        {achados.length > 0 && (
          <ul className="gestao__lista" aria-label="Resultado da busca">
            {achados.map((p) => (
              <li key={p.id}>
                {p.sku} · {p.descricao} · {reais(p.preco)}{' '}
                <button type="button" onClick={() => adicionar(p)} disabled={produtoIds.includes(p.id)} aria-label={`Adicionar ${p.descricao}`}>
                  {produtoIds.includes(p.id) ? 'Já incluído' : 'Adicionar'}
                </button>
              </li>
            ))}
          </ul>
        )}
        {produtoIds.length === 0 ? (
          <p className="gestao__dica">Nenhum produto escolhido.</p>
        ) : (
          <ul className="gestao__lista" aria-label="Produtos da promoção">
            {produtoIds.map((id) => (
              <li key={id}>
                {nomeDe(id)}{' '}
                <button type="button" onClick={() => setProdutoIds(produtoIds.filter((x) => x !== id))} aria-label={`Remover ${nomeDe(id)}`}>
                  Remover
                </button>
              </li>
            ))}
          </ul>
        )}
      </fieldset>

      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      <div className="gestao__acoes">
        <button type="submit" disabled={enviando}>
          {enviando ? 'Salvando…' : promocao ? 'Salvar alterações' : 'Cadastrar promoção'}
        </button>
        <button type="button" onClick={aoCancelar}>
          Cancelar
        </button>
      </div>
    </form>
  );
}

function FormEncerrar({
  servico,
  promocao,
  aoEncerrar,
  aoCancelar,
}: {
  servico: ServicoPromocoes;
  promocao: Promocao;
  aoEncerrar: (p: Promocao) => void;
  aoCancelar: () => void;
}) {
  const [motivo, setMotivo] = useState('');
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);
  const vigente = promocao.situacao === 'VIGENTE';

  async function enviar(e: FormEvent) {
    e.preventDefault();
    const texto = motivo.trim();
    if (texto.length < 3 || texto.length > 200) return setErro('Informe o motivo, de 3 a 200 caracteres.');
    setErro(null);
    setEnviando(true);
    try {
      aoEncerrar(await servico.encerrar(promocao.id, texto));
    } catch (x) {
      setErro(mensagem(x));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label="Encerrar promoção">
      <h3>
        {vigente ? 'Encerrar' : 'Cancelar'} "{promocao.nome}"
      </h3>
      <p className="gestao__dica">
        {vigente ? 'A promoção deixa de valer agora.' : 'A promoção agendada não chega a valer.'} Vendas e devoluções já feitas mantêm o preço aplicado.
      </p>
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
          {enviando ? 'Salvando…' : vigente ? 'Encerrar promoção' : 'Cancelar promoção'}
        </button>
        <button type="button" onClick={aoCancelar}>
          Voltar
        </button>
      </div>
    </form>
  );
}
