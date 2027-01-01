import { ErroApi, type BuscaProdutos, type DadosEmbalagem, type EmbalagemProduto, type FiltroEstoque, type NovoProduto, type OrdemProdutos, type PrecoHistorico, type Produto, type SaldoEstoque, type Unidade } from '@mercadinho/contracts';
import { useCallback, useEffect, useMemo, useState, type FormEvent } from 'react';
import { Janela } from '../layout/Janela';
import { AvisoListaParcial, useListaPaginada } from '../layout/listaPaginada';
import { centavosParaCampo, formatarMoeda, lerValorEmCentavos, paraCentavos } from '../pdv/dinheiro';

export interface ServicoProdutos {
  buscar: (filtro: BuscaProdutos) => Promise<Produto[]>;
  resumo: (filtro: Pick<BuscaProdutos, 'q' | 'incluirInativos' | 'estoque' | 'categoria'>) => Promise<{ total: number }>;
  categorias: () => Promise<string[]>;
  saldos: (produtoIds: string[]) => Promise<SaldoEstoque[]>;
  criar: (produto: NovoProduto) => Promise<Produto>;
  atualizar: (id: string, dados: { descricao: string; unidade: Unidade; ativo: boolean; pesavel?: boolean; codigoBalanca?: string; categoria?: string }) => Promise<Produto>;
  alterarPreco: (id: string, preco: number, motivo?: string) => Promise<Produto>;
  historicoPrecos: (id: string) => Promise<PrecoHistorico[]>;
  adicionarCodigo: (id: string, codigo: string) => Promise<Produto>;
  removerCodigo: (id: string, codigoId: string) => Promise<Produto>;
  adicionarEmbalagem: (id: string, dados: DadosEmbalagem) => Promise<Produto>;
  alterarEmbalagem: (id: string, embalagemId: string, dados: DadosEmbalagem) => Promise<Produto>;
}

const UNIDADES: Unidade[] = ['UN', 'KG', 'G', 'L', 'ML', 'CX', 'PCT'];
const mensagem = (e: unknown): string => (e instanceof ErroApi ? e.message : 'Não foi possível concluir. Confira a conexão e tente de novo.');
const reais = (valor: number) => formatarMoeda(paraCentavos(valor));
/** Fator da embalagem: aceita "12", "0,5" e "1.5"; maior que zero, até 3 casas. A API confere a compatibilidade com a unidade. */
export function lerFator(texto: string): number | null {
  const t = texto.trim().replace(',', '.');
  if (!/^\d+(\.\d{1,3})?$/.test(t)) return null;
  const n = Number(t);
  return n > 0 ? n : null;
}
const numero = (n: number) => n.toLocaleString('pt-BR', { maximumFractionDigits: 3 });

/** Situação em texto e ícone (não depende de cor). Sem saldo lido, não afirma nada sobre o estoque. */
function situacao(p: Produto, s: SaldoEstoque | undefined): { texto: string; tom: string } {
  if (!p.ativo) return { texto: '⏸ Inativo', tom: '' };
  if (!s) return { texto: '✔ Ativo', tom: ' gestao__etiqueta--ok' };
  if (s.quantidade <= 0) return { texto: '✖ Esgotado', tom: ' gestao__etiqueta--erro' };
  if (s.quantidade < s.estoqueMinimo) return { texto: '⚠ Abaixo do mínimo', tom: ' gestao__etiqueta--alerta' };
  return { texto: '✔ Normal', tom: ' gestao__etiqueta--ok' };
}

const separarCodigos = (texto: string): string[] => [...new Set(texto.split(/[\s,;]+/).map((c) => c.trim()).filter(Boolean))];

/**
 * Cadastro de produtos (CAT-01) para quem tem CATALOGO_GERENCIAR. A API é a autoridade: SKU e códigos duplicados,
 * preço e pesável inválidos voltam como erro e nada é gravado. Preço antigo permanece no histórico. Exige conexão.
 */
export function Produtos({ servico }: { servico: ServicoProdutos }) {
  const [busca, setBusca] = useState('');
  const [inativos, setInativos] = useState(false);
  const [ok, setOk] = useState<string | null>(null);
  const [selecionado, setSelecionado] = useState<Produto | null>(null);
  const [novo, setNovo] = useState(false);
  const [estoque, setEstoque] = useState<FiltroEstoque | ''>('');
  const [ordem, setOrdem] = useState<OrdemProdutos>('DESCRICAO');
  const [categoria, setCategoria] = useState('');
  const [categorias, setCategorias] = useState<string[]>([]);
  const [total, setTotal] = useState<number | null>(null);
  const [saldos, setSaldos] = useState<Map<string, SaldoEstoque>>(new Map());
  const [semSaldo, setSemSaldo] = useState(false);

  const filtro = useMemo(
    () => ({ q: busca.trim() || undefined, incluirInativos: inativos, ...(estoque ? { estoque } : {}), ...(categoria ? { categoria } : {}) }),
    [busca, inativos, estoque, categoria],
  );
  const buscarPagina = useCallback(
    (limite: number, deslocamento: number) => servico.buscar({ ...filtro, ...(ordem === 'DESCRICAO' ? {} : { ordem }), limite, deslocamento }),
    [servico, filtro, ordem],
  );
  const pagina = useListaPaginada(buscarPagina);
  const { lista } = pagina;
  const erro = pagina.falha ? mensagem(pagina.falha) : null;

  useEffect(() => {
    let vivo = true;
    servico.resumo(filtro).then((r) => vivo && setTotal(r.total), () => vivo && setTotal(null));
    return () => {
      vivo = false;
    };
  }, [servico, filtro, lista]);

  // Relidas junto com a lista, que muda quando um produto é salvo. Sem elas, a tela só perde o filtro e as sugestões.
  useEffect(() => {
    let vivo = true;
    servico.categorias().then((c) => vivo && setCategorias(c), () => undefined);
    return () => {
      vivo = false;
    };
  }, [servico, lista]);

  useEffect(() => {
    if (!lista?.length) return;
    let vivo = true;
    const ids = lista.map((p) => p.id);
    const lotes = Array.from({ length: Math.ceil(ids.length / 100) }, (_, i) => ids.slice(i * 100, (i + 1) * 100));
    Promise.all(lotes.map((l) => servico.saldos(l))).then(
      (respostas) => {
        if (!vivo) return;
        setSaldos(new Map(respostas.flat().map((s) => [s.produtoId, s])));
        setSemSaldo(false);
      },
      () => {
        if (!vivo) return;
        setSaldos(new Map());
        setSemSaldo(true);
      },
    );
    return () => {
      vivo = false;
    };
  }, [servico, lista]);

  const aoSalvar = (p: Produto, texto: string) => {
    setOk(texto);
    setSelecionado(p);
    setNovo(false);
    pagina.recarregar();
  };

  return (
    <section className="gestao" aria-label="Produtos">
      <h2>Produtos</h2>
      {ok && !novo && !selecionado && (
        <p role="status" aria-live="polite" className="estado estado--ok">
          ✔ {ok}
        </p>
      )}
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      <div className="gestao__barra">
        <label>
          Buscar (descrição, SKU ou código)
          <input value={busca} onChange={(e) => setBusca(e.target.value)} autoComplete="off" />
        </label>
        {(categorias.length > 0 || categoria) && (
          <label>
            Categoria
            <select value={categoria} onChange={(e) => setCategoria(e.target.value)}>
              <option value="">Todas</option>
              {[...new Set([...categorias, ...(categoria ? [categoria] : [])])].map((c) => (
                <option key={c}>{c}</option>
              ))}
            </select>
          </label>
        )}
        <label>
          Estoque
          <select value={estoque} onChange={(e) => setEstoque(e.target.value as FiltroEstoque | '')}>
            <option value="">Todos</option>
            <option value="BAIXO">Abaixo do mínimo</option>
            <option value="ESGOTADO">Esgotados</option>
          </select>
        </label>
        <label>
          Ordenar por
          <select value={ordem} onChange={(e) => setOrdem(e.target.value as OrdemProdutos)}>
            <option value="DESCRICAO">Nome</option>
            <option value="PRECO">Menor preço</option>
            <option value="SALDO">Menor saldo</option>
          </select>
        </label>
        <label className="gestao__marca">
          <input type="checkbox" checked={inativos} onChange={(e) => setInativos(e.target.checked)} /> Mostrar inativos
        </label>
        <button
          type="button"
          className="botao-primario"
          onClick={() => {
            setNovo(true);
            setSelecionado(null);
            setOk(null);
          }}
        >
          Novo produto
        </button>
      </div>

      {lista === null ? (
        <p>Carregando produtos…</p>
      ) : lista.length === 0 ? (
        <p>Nenhum produto encontrado.</p>
      ) : (
        <>
          {total !== null && (
            <p className="gestao__dica" aria-live="polite">
              {total === 1 ? '1 produto' : `${numero(total)} produtos`}
            </p>
          )}
          {semSaldo && (
            <p role="alert" className="estado estado--alerta">
              ⚠ Não foi possível ler o saldo do estoque. Os produtos aparecem sem saldo e sem mínimo.
            </p>
          )}
          <table className="tabela-produtos" aria-label="Lista de produtos">
            <thead>
              <tr>
                <th scope="col">Produto</th>
                <th scope="col">Saldo</th>
                <th scope="col">Mínimo</th>
                <th scope="col">Preço</th>
                <th scope="col">Situação</th>
              </tr>
            </thead>
            <tbody>
              {lista.map((p) => {
                const saldo = saldos.get(p.id);
                const { texto, tom } = situacao(p, saldo);
                return (
                  <tr key={p.id}>
                    <td>
                      <button
                        type="button"
                        className="gestao__link tabela-produtos__nome"
                        onClick={() => {
                          setSelecionado(p);
                          setNovo(false);
                          setOk(null);
                        }}
                      >
                        {p.descricao}
                      </button>
                      <span className="gestao__sku">
                        {p.sku}
                        {p.codigos[0] ? ` · ${p.codigos[0].codigo}` : ''}
                        {p.codigos.length > 1 ? ` (+${p.codigos.length - 1})` : ''}
                        {p.categoria ? ` · ${p.categoria}` : ''}
                      </span>
                    </td>
                    <td data-rotulo="Saldo" className="num">{saldo ? `${numero(saldo.quantidade)} ${p.unidade}` : '—'}</td>
                    <td data-rotulo="Mínimo" className="num">{saldo && saldo.estoqueMinimo > 0 ? numero(saldo.estoqueMinimo) : '—'}</td>
                    <td data-rotulo="Preço" className="num">{reais(p.preco)}</td>
                    <td>
                      <span className={`gestao__etiqueta${tom}`}>{texto}</span>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </>
      )}
      <AvisoListaParcial pagina={pagina} nome="produtos" />

      {(novo || selecionado) && (
        <Janela titulo={novo ? 'Novo produto' : `Produto ${selecionado!.sku}`} aoFechar={() => { setNovo(false); setSelecionado(null); }}>
          {ok && (
            <p role="status" aria-live="polite" className="estado estado--ok">
              ✔ {ok}
            </p>
          )}
          <datalist id="categorias-da-loja">
            {categorias.map((c) => (
              <option key={c} value={c} />
            ))}
          </datalist>
          {novo && <NovoProdutoForm servico={servico} aoCriar={(p) => aoSalvar(p, `Produto ${p.sku} cadastrado.`)} aoCancelar={() => setNovo(false)} />}
          {selecionado && !novo && <EditarProduto key={selecionado.id} servico={servico} produto={selecionado} aoMudar={(p, t) => aoSalvar(p, t)} />}
        </Janela>
      )}
    </section>
  );
}

function NovoProdutoForm({ servico, aoCriar, aoCancelar }: { servico: ServicoProdutos; aoCriar: (p: Produto) => void; aoCancelar: () => void }) {
  const [sku, setSku] = useState('');
  const [descricao, setDescricao] = useState('');
  const [unidade, setUnidade] = useState<Unidade>('UN');
  const [preco, setPreco] = useState('');
  const [codigos, setCodigos] = useState('');
  const [pesavel, setPesavel] = useState(false);
  const [codigoBalanca, setCodigoBalanca] = useState('');
  const [categoria, setCategoria] = useState('');
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);

  async function enviar(e: FormEvent) {
    e.preventDefault();
    if (!sku.trim()) return setErro('Informe o SKU.');
    if (!descricao.trim()) return setErro('Informe a descrição.');
    const centavos = lerValorEmCentavos(preco);
    if (centavos === null) return setErro('Preço inválido (ex.: 12,90).');
    if (pesavel && !codigoBalanca.trim()) return setErro('Produto pesável precisa do código de balança.');
    setErro(null);
    setEnviando(true);
    try {
      const lista = separarCodigos(codigos);
      aoCriar(
        await servico.criar({
          sku: sku.trim(),
          descricao: descricao.trim(),
          unidade,
          preco: centavos / 100,
          ...(lista.length > 0 ? { codigos: lista } : {}),
          ...(categoria.trim() ? { categoria: categoria.trim() } : {}),
          ...(pesavel ? { pesavel: true, codigoBalanca: codigoBalanca.trim() } : {}),
        }),
      );
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label="Novo produto">
      <label>
        SKU
        <input value={sku} onChange={(e) => setSku(e.target.value)} maxLength={40} autoComplete="off" />
      </label>
      <label>
        Descrição
        <input value={descricao} onChange={(e) => setDescricao(e.target.value)} maxLength={160} autoComplete="off" />
      </label>
      <label>
        Categoria (opcional)
        <input value={categoria} onChange={(e) => setCategoria(e.target.value)} list="categorias-da-loja" maxLength={60} autoComplete="off" />
      </label>
      <label>
        Unidade
        <select value={unidade} onChange={(e) => setUnidade(e.target.value as Unidade)}>
          {UNIDADES.map((u) => (
            <option key={u}>{u}</option>
          ))}
        </select>
      </label>
      <label>
        Preço (R$)
        <input value={preco} onChange={(e) => setPreco(e.target.value)} inputMode="decimal" autoComplete="off" />
      </label>
      <label>
        Códigos de barras (separe por vírgula ou espaço)
        <input value={codigos} onChange={(e) => setCodigos(e.target.value)} autoComplete="off" />
      </label>
      <label className="gestao__marca">
        <input type="checkbox" checked={pesavel} onChange={(e) => setPesavel(e.target.checked)} /> Produto pesável (etiqueta da balança)
      </label>
      {pesavel && (
        <label>
          Código de balança (PLU)
          <input value={codigoBalanca} onChange={(e) => setCodigoBalanca(e.target.value)} maxLength={10} autoComplete="off" />
        </label>
      )}
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      <div className="gestao__acoes">
        <button type="submit" disabled={enviando}>
          {enviando ? 'Cadastrando…' : 'Cadastrar produto'}
        </button>
        <button type="button" onClick={aoCancelar}>
          Cancelar
        </button>
      </div>
    </form>
  );
}

function EditarProduto({ servico, produto, aoMudar }: { servico: ServicoProdutos; produto: Produto; aoMudar: (p: Produto, texto: string) => void }) {
  const [descricao, setDescricao] = useState(produto.descricao);
  const [unidade, setUnidade] = useState<Unidade>(produto.unidade);
  const [ativo, setAtivo] = useState(produto.ativo);
  const [pesavel, setPesavel] = useState(!!produto.pesavel);
  const [codigoBalanca, setCodigoBalanca] = useState(produto.codigoBalanca ?? '');
  const [categoria, setCategoria] = useState(produto.categoria ?? '');
  const [preco, setPreco] = useState(centavosParaCampo(paraCentavos(produto.preco)));
  const [motivo, setMotivo] = useState('');
  const [codigo, setCodigo] = useState('');
  const [historico, setHistorico] = useState<PrecoHistorico[] | null>(null);
  const [erro, setErro] = useState<string | null>(null);
  const [ocupado, setOcupado] = useState(false);
  const [editandoEmb, setEditandoEmb] = useState<EmbalagemProduto | null>(null);
  const [nomeEmb, setNomeEmb] = useState('');
  const [tipoEmb, setTipoEmb] = useState<'CX' | 'PCT'>('CX');
  const [fatorEmb, setFatorEmb] = useState('');

  useEffect(() => {
    let vivo = true;
    servico.historicoPrecos(produto.id).then((h) => vivo && setHistorico(h), () => vivo && setHistorico([]));
    return () => {
      vivo = false;
    };
  }, [servico, produto.id, produto.preco]);

  /** Devolve se a API aceitou: quem chama só limpa o formulário no sucesso, para não perder o que foi digitado no erro. */
  async function executar(acao: () => Promise<Produto>, texto: string): Promise<boolean> {
    setErro(null);
    setOcupado(true);
    try {
      aoMudar(await acao(), texto);
      return true;
    } catch (falha) {
      setErro(mensagem(falha));
      return false;
    } finally {
      setOcupado(false);
    }
  }

  function salvarDados(e: FormEvent) {
    e.preventDefault();
    if (!descricao.trim()) return setErro('Informe a descrição.');
    if (pesavel && !codigoBalanca.trim()) return setErro('Produto pesável precisa do código de balança.');
    void executar(
      () => servico.atualizar(produto.id, { descricao: descricao.trim(), unidade, ativo, pesavel, categoria: categoria.trim(), ...(pesavel ? { codigoBalanca: codigoBalanca.trim() } : {}) }),
      `Produto ${produto.sku} atualizado.`,
    );
  }
  function salvarPreco(e: FormEvent) {
    e.preventDefault();
    const centavos = lerValorEmCentavos(preco);
    if (centavos === null) return setErro('Preço inválido (ex.: 12,90).');
    if (centavos === paraCentavos(produto.preco)) return setErro('O preço informado é o preço vigente.');
    void executar(() => servico.alterarPreco(produto.id, centavos / 100, motivo.trim() || undefined), `Preço de ${produto.sku} alterado; o anterior ficou no histórico.`);
  }
  function incluirCodigo(e: FormEvent) {
    e.preventDefault();
    if (!codigo.trim()) return setErro('Informe o código.');
    const digitado = codigo.trim();
    setCodigo('');
    void executar(() => servico.adicionarCodigo(produto.id, digitado), `Código ${digitado} adicionado.`);
  }

  function limparEmbalagem() {
    setEditandoEmb(null);
    setNomeEmb('');
    setTipoEmb('CX');
    setFatorEmb('');
  }
  function editarEmbalagem(e: EmbalagemProduto) {
    setErro(null);
    setEditandoEmb(e);
    setNomeEmb(e.nome);
    setTipoEmb(e.tipo);
    setFatorEmb(String(e.fator).replace('.', ','));
  }
  function salvarEmbalagem(ev: FormEvent) {
    ev.preventDefault();
    if (!nomeEmb.trim()) return setErro('Informe o nome da embalagem (ex.: Caixa com 12).');
    const fator = lerFator(fatorEmb);
    if (fator === null) return setErro('Fator inválido: informe quanto da unidade de venda cabe na embalagem (maior que zero, até 3 casas).');
    const dados: DadosEmbalagem = { nome: nomeEmb.trim(), tipo: tipoEmb, fator };
    const nome = nomeEmb.trim();
    if (editandoEmb) {
      const id = editandoEmb.id;
      void executar(() => servico.alterarEmbalagem(produto.id, id, { ...dados, ativo: editandoEmb.ativo }), `Embalagem ${nome} atualizada. O novo fator vale para recebimentos futuros.`).then((deu) => deu && limparEmbalagem());
    } else {
      void executar(() => servico.adicionarEmbalagem(produto.id, dados), `Embalagem ${nome} adicionada.`).then((deu) => deu && limparEmbalagem());
    }
  }
  function alternarEmbalagem(e: EmbalagemProduto) {
    void executar(
      () => servico.alterarEmbalagem(produto.id, e.id, { nome: e.nome, tipo: e.tipo, fator: e.fator, ativo: !e.ativo }),
      `Embalagem ${e.nome} ${e.ativo ? 'inativada' : 'reativada'}.`,
    );
  }

  return (
    <div className="gestao__form" aria-label={`Produto ${produto.sku}`}>
      <h3>
        {produto.sku} · {produto.descricao}
      </h3>
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      <form onSubmit={salvarDados} aria-label="Dados do produto" className="gestao__form">
        <label>
          Descrição
          <input value={descricao} onChange={(e) => setDescricao(e.target.value)} maxLength={160} autoComplete="off" />
        </label>
        <label>
          Categoria (opcional)
          <input value={categoria} onChange={(e) => setCategoria(e.target.value)} list="categorias-da-loja" maxLength={60} autoComplete="off" />
        </label>
        <label>
          Unidade
          <select value={unidade} onChange={(e) => setUnidade(e.target.value as Unidade)}>
            {UNIDADES.map((u) => (
              <option key={u}>{u}</option>
            ))}
          </select>
        </label>
        <label className="gestao__marca">
          <input type="checkbox" checked={ativo} onChange={(e) => setAtivo(e.target.checked)} /> Ativo (inativar preserva o histórico)
        </label>
        <label className="gestao__marca">
          <input type="checkbox" checked={pesavel} onChange={(e) => setPesavel(e.target.checked)} /> Produto pesável
        </label>
        {pesavel && (
          <label>
            Código de balança (PLU)
            <input value={codigoBalanca} onChange={(e) => setCodigoBalanca(e.target.value)} maxLength={10} autoComplete="off" />
          </label>
        )}
        <button type="submit" disabled={ocupado}>
          Salvar dados
        </button>
      </form>

      <form onSubmit={salvarPreco} aria-label="Preço do produto" className="gestao__form">
        <h4>Preço</h4>
        <label>
          Novo preço (R$)
          <input value={preco} onChange={(e) => setPreco(e.target.value)} inputMode="decimal" autoComplete="off" />
        </label>
        <label>
          Motivo (opcional)
          <input value={motivo} onChange={(e) => setMotivo(e.target.value)} maxLength={200} autoComplete="off" />
        </label>
        <button type="submit" disabled={ocupado}>
          Alterar preço
        </button>
        {historico && historico.length > 0 && (
          <ul className="gestao__lista">
            {historico.map((h) => (
              <li key={h.id}>
                {reais(h.preco)} · desde {new Date(h.vigenteDe).toLocaleDateString('pt-BR')}
                {h.vigenteAte ? ` até ${new Date(h.vigenteAte).toLocaleDateString('pt-BR')}` : ' (vigente)'}
                {h.motivo ? ` · ${h.motivo}` : ''}
              </li>
            ))}
          </ul>
        )}
      </form>

      <div className="gestao__form">
        <h4>Códigos de barras</h4>
        {produto.codigos.length === 0 ? (
          <p>Nenhum código cadastrado. O produto só é achado por SKU ou descrição.</p>
        ) : (
          <ul className="gestao__lista">
            {produto.codigos.map((c) => (
              <li key={c.id}>
                {c.codigo}{' '}
                <button type="button" disabled={ocupado} onClick={() => void executar(() => servico.removerCodigo(produto.id, c.id), `Código ${c.codigo} removido.`)} aria-label={`Remover código ${c.codigo}`}>
                  Remover
                </button>
              </li>
            ))}
          </ul>
        )}
        <form onSubmit={incluirCodigo} aria-label="Novo código" className="gestao__form">
          <label>
            Adicionar código
            <input value={codigo} onChange={(e) => setCodigo(e.target.value)} maxLength={64} autoComplete="off" />
          </label>
          <button type="submit" disabled={ocupado}>
            Adicionar
          </button>
        </form>
      </div>

      <div className="gestao__form" aria-label="Embalagens do produto">
        <h4>Embalagens (caixa e pacote)</h4>
        <p className="gestao__dica">
          O fator é quanto de {produto.unidade} cabe na embalagem. Receber uma caixa converte para {produto.unidade} e guarda o fator da época; mudar o fator
          vale só para recebimentos futuros.
        </p>
        {(produto.embalagens ?? []).length === 0 ? (
          <p>Nenhuma embalagem cadastrada.</p>
        ) : (
          <ul className="gestao__lista" aria-label="Embalagens cadastradas">
            {(produto.embalagens ?? []).map((e) => (
              <li key={e.id}>
                {e.nome} ({e.tipo === 'CX' ? 'caixa' : 'pacote'}) · fator {String(e.fator).replace('.', ',')} {produto.unidade} · {e.ativo ? 'ativa' : 'inativa'}{' '}
                <button type="button" disabled={ocupado} onClick={() => editarEmbalagem(e)} aria-label={`Editar embalagem ${e.nome}`}>
                  Editar
                </button>{' '}
                <button type="button" disabled={ocupado} onClick={() => alternarEmbalagem(e)} aria-label={`${e.ativo ? 'Inativar' : 'Reativar'} embalagem ${e.nome}`}>
                  {e.ativo ? 'Inativar' : 'Reativar'}
                </button>
              </li>
            ))}
          </ul>
        )}
        <form onSubmit={salvarEmbalagem} aria-label={editandoEmb ? 'Editar embalagem' : 'Nova embalagem'} className="gestao__form">
          <label>
            Nome da embalagem
            <input value={nomeEmb} onChange={(e) => setNomeEmb(e.target.value)} maxLength={40} autoComplete="off" />
          </label>
          <label>
            Tipo
            <select value={tipoEmb} onChange={(e) => setTipoEmb(e.target.value as 'CX' | 'PCT')}>
              <option value="CX">Caixa</option>
              <option value="PCT">Pacote</option>
            </select>
          </label>
          <label>
            Fator (em {produto.unidade})
            <input value={fatorEmb} onChange={(e) => setFatorEmb(e.target.value)} inputMode="decimal" autoComplete="off" />
          </label>
          <button type="submit" disabled={ocupado}>
            {editandoEmb ? 'Salvar embalagem' : 'Adicionar embalagem'}
          </button>
          {editandoEmb && (
            <button type="button" onClick={limparEmbalagem}>
              Cancelar edição
            </button>
          )}
        </form>
      </div>
    </div>
  );
}
