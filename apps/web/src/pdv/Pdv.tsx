import { ErroApi, type Produto, type TurnoCaixa, type clienteCatalogo } from '@mercadinho/contracts';
import { useEffect, useMemo, useReducer, useRef, useState, type KeyboardEvent } from 'react';
import {
  carrinhoVazio,
  type Carrinho,
  passoQuantidade,
  pareceCodigoDeBarras,
  reduzirCarrinho,
  resumoCarrinho,
  separarEntrada,
  totalCarrinho,
  totalItem,
} from './carrinho';
import {
  MILESIMOS,
  QUANTIDADE_MAXIMA_MILESIMOS,
  formatarMoeda,
  formatarQuantidade,
  lerQuantidade,
} from './dinheiro';

export type CatalogoPdv = Pick<ReturnType<typeof clienteCatalogo>, 'porCodigo' | 'buscar'>;

export interface PdvProps {
  catalogo: CatalogoPdv;
  loja: string;
  operador: string;
  /** Turno aberto do operador (CX-01), só informativo: a API valida o turno na finalização (PDV-02). */
  turno?: TurnoCaixa | null;
  /** Conexão com a API. `false` mostra que a venda não pode ser confirmada (PWA-01). Padrão: online. */
  online?: boolean;
  /** Rascunho local do carrinho (por operador e loja): inicial restaurado e gravação a cada mudança. */
  rascunho?: { inicial: Carrinho; aoMudar: (carrinho: Carrinho) => void };
  /** Data do catálogo salvo, quando a leitura de produtos veio do aparelho por falta de rede. */
  catalogoLocalEm?: string;
}

type Aviso = { nivel: 'info' | 'erro'; texto: string };
type Painel = 'venda' | 'pagamento' | 'limpar';

interface Opcoes {
  produtos: Produto[];
  quantidade: string | null;
  indice: number;
}

export const FORMAS_PAGAMENTO = [
  { id: 'DINHEIRO', nome: 'Dinheiro', tecla: '1' },
  { id: 'CARTAO_DEBITO', nome: 'Cartão de débito', tecla: '2' },
  { id: 'CARTAO_CREDITO', nome: 'Cartão de crédito', tecla: '3' },
  { id: 'PIX', nome: 'Pix', tecla: '4' },
] as const;

type FormaId = (typeof FORMAS_PAGAMENTO)[number]['id'];

/**
 * PDV-01: carrinho operado só pelo teclado e pelo leitor (que "digita" o código e tecla Enter).
 * Atalhos: Enter busca/adiciona, ↑/↓ escolhem a linha, F4 edita a quantidade, +/− ajustam, Delete remove,
 * F2 abre o pagamento, F8 limpa o carrinho e Esc cancela. Código desconhecido nunca mexe no carrinho.
 */
export function Pdv({ catalogo, loja, operador, turno, online = true, rascunho, catalogoLocalEm }: PdvProps) {
  const [carrinho, despachar] = useReducer(reduzirCarrinho, rascunho?.inicial ?? carrinhoVazio);
  const [texto, setTexto] = useState('');
  const [aviso, setAviso] = useState<Aviso | null>(null);
  const [opcoes, setOpcoes] = useState<Opcoes | null>(null);
  const [selecionado, setSelecionado] = useState(0);
  const [editando, setEditando] = useState<string | null>(null);
  const [painel, setPainel] = useState<Painel>('venda');
  const [forma, setForma] = useState<FormaId>('DINHEIRO');
  const [pagamentoPronto, setPagamentoPronto] = useState<FormaId | null>(null);
  const [buscando, setBuscando] = useState(0);

  const busca = useRef<HTMLInputElement>(null);
  const edicao = useRef<HTMLInputElement>(null);
  const painelPagamento = useRef<HTMLDivElement>(null);
  const textoAtual = useRef(texto);
  textoAtual.current = texto;
  const carrinhoAtual = useRef(carrinho);
  carrinhoAtual.current = carrinho;
  // Leituras em sequência (leitor rápido) são atendidas na ordem, sem travar a digitação.
  const fila = useRef<Promise<void>>(Promise.resolve());

  const total = totalCarrinho(carrinho);
  const resumo = resumoCarrinho(carrinho);
  const indiceValido = Math.min(selecionado, Math.max(carrinho.itens.length - 1, 0));
  const itemSelecionado = carrinho.itens[indiceValido];
  const pagamentoNome = useMemo(
    () => FORMAS_PAGAMENTO.find((f) => f.id === pagamentoPronto)?.nome,
    [pagamentoPronto],
  );

  useEffect(() => busca.current?.focus(), []);
  const aoMudarRascunho = rascunho?.aoMudar;
  const primeiroRender = useRef(true);
  useEffect(() => {
    if (primeiroRender.current) {
      primeiroRender.current = false;
      return;
    }
    aoMudarRascunho?.(carrinho);
  }, [carrinho, aoMudarRascunho]);
  const emEdicao = editando !== null;
  useEffect(() => {
    if (emEdicao) edicao.current?.select();
  }, [emEdicao]);
  useEffect(() => {
    if (painel === 'venda') busca.current?.focus();
    else painelPagamento.current?.focus();
  }, [painel]);

  // Qualquer mudança no carrinho invalida a forma de pagamento já escolhida.
  function alterar(acao: Parameters<typeof despachar>[0]) {
    despachar(acao);
    setPagamentoPronto(null);
  }

  function adicionar(produto: Produto, quantidade: string | null) {
    if (!produto.ativo) {
      setAviso({ nivel: 'erro', texto: `${produto.descricao} está inativo e não pode ser vendido. O carrinho foi mantido.` });
      return;
    }
    const milesimos = lerQuantidade(quantidade ?? '1', produto.unidade);
    if (milesimos === null) {
      setAviso({
        nivel: 'erro',
        texto: `Quantidade "${quantidade}" inválida para ${produto.descricao} (${produto.unidade}). Nada foi adicionado.`,
      });
      return;
    }
    // Lê o carrinho mais recente: leituras em fila rodam depois que a tela já mudou.
    const itensAgora = carrinhoAtual.current.itens;
    const jaNoCarrinho = itensAgora.findIndex((i) => i.produtoId === produto.id);
    alterar({ tipo: 'adicionar', produto, quantidadeMilesimos: milesimos });
    setSelecionado(jaNoCarrinho >= 0 ? jaNoCarrinho : itensAgora.length);
    setAviso({
      nivel: 'info',
      texto: `Adicionado: ${formatarQuantidade(milesimos, produto.unidade)} × ${produto.descricao}.`,
    });
  }

  /** Código fora do catálogo: avisa e deixa tudo como estava, com o texto de volta no campo para corrigir. */
  function desconhecido(entrada: string, codigo: string) {
    setAviso({
      nivel: 'erro',
      texto: `Código ${codigo} não encontrado. O carrinho foi mantido: corrija o código, busque pela descrição ou continue lendo outros itens.`,
    });
    if (textoAtual.current === '') setTexto(entrada);
  }

  async function processar(entrada: string) {
    const { quantidade, busca: termo } = separarEntrada(entrada);
    if (!termo) return;
    setBuscando((n) => n + 1);
    try {
      let produto: Produto | null = null;
      try {
        produto = await catalogo.porCodigo(termo);
      } catch (e) {
        if (!(e instanceof ErroApi && e.status === 404)) throw e;
      }
      if (produto) {
        adicionar(produto, quantidade);
        return;
      }
      if (pareceCodigoDeBarras(termo)) {
        desconhecido(entrada, termo);
        return;
      }
      const achados = (await catalogo.buscar({ q: termo, limite: 8 })).filter((p) => p.ativo);
      if (achados.length === 0) desconhecido(entrada, termo);
      else {
        setOpcoes({ produtos: achados, quantidade, indice: 0 });
        setAviso({ nivel: 'info', texto: `${achados.length} produto(s) para "${termo}". Use ↑/↓ e Enter para escolher, Esc para cancelar.` });
      }
    } catch (e) {
      setAviso({
        nivel: 'erro',
        texto: `Não foi possível consultar o catálogo (${e instanceof Error ? e.message : 'falha desconhecida'}). O carrinho foi mantido: tecle Enter para tentar de novo.`,
      });
      if (textoAtual.current === '') setTexto(entrada);
    } finally {
      setBuscando((n) => n - 1);
    }
  }

  function enviar() {
    const entrada = texto.trim();
    if (!entrada) return;
    setTexto('');
    setOpcoes(null);
    fila.current = fila.current.then(() => processar(entrada));
  }

  function escolherOpcao(indice: number) {
    if (!opcoes) return;
    const produto = opcoes.produtos[indice];
    if (!produto) return;
    setOpcoes(null);
    setTexto('');
    adicionar(produto, opcoes.quantidade);
    busca.current?.focus();
  }

  function ajustar(delta: number) {
    if (!itemSelecionado) return;
    const nova = itemSelecionado.quantidadeMilesimos + delta * passoQuantidade(itemSelecionado.unidade);
    if (nova <= 0) {
      setAviso({ nivel: 'info', texto: 'A quantidade mínima é o passo da unidade. Use Delete para remover a linha.' });
      return;
    }
    if (nova > QUANTIDADE_MAXIMA_MILESIMOS) return;
    alterar({ tipo: 'definirQuantidade', produtoId: itemSelecionado.produtoId, quantidadeMilesimos: nova });
  }

  function remover() {
    if (!itemSelecionado) return;
    alterar({ tipo: 'remover', produtoId: itemSelecionado.produtoId });
    setSelecionado(Math.max(indiceValido - 1, 0));
    setAviso({ nivel: 'info', texto: `Removido: ${itemSelecionado.descricao}.` });
  }

  function abrirPagamento() {
    if (carrinho.itens.length === 0) {
      setAviso({ nivel: 'erro', texto: 'O carrinho está vazio. Leia ou busque um produto antes de escolher o pagamento.' });
      return;
    }
    if (buscando > 0) {
      setAviso({ nivel: 'info', texto: 'Aguarde a leitura em andamento terminar antes do pagamento.' });
      return;
    }
    setOpcoes(null);
    setPainel('pagamento');
  }

  function confirmarEdicao() {
    if (!itemSelecionado || editando === null) return;
    const milesimos = lerQuantidade(editando, itemSelecionado.unidade);
    if (milesimos === null) {
      setAviso({
        nivel: 'erro',
        texto: `Quantidade inválida para ${itemSelecionado.descricao}: use número maior que zero${
          itemSelecionado.unidade === 'UN' || itemSelecionado.unidade === 'CX' || itemSelecionado.unidade === 'PCT'
            ? ' e inteiro'
            : ' com até 3 casas'
        }.`,
      });
      edicao.current?.select();
      return;
    }
    alterar({ tipo: 'definirQuantidade', produtoId: itemSelecionado.produtoId, quantidadeMilesimos: milesimos });
    setEditando(null);
    busca.current?.focus();
  }

  function aoTeclarEdicao(e: KeyboardEvent<HTMLInputElement>) {
    e.stopPropagation();
    if (e.key === 'Enter') {
      e.preventDefault();
      confirmarEdicao();
    } else if (e.key === 'Escape') {
      e.preventDefault();
      setEditando(null);
      busca.current?.focus();
    }
  }

  function aoTeclarBusca(e: KeyboardEvent<HTMLInputElement>) {
    if (e.key === 'Enter') {
      e.preventDefault();
      if (opcoes) escolherOpcao(opcoes.indice);
      else enviar();
    } else if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
      e.preventDefault();
      const passo = e.key === 'ArrowDown' ? 1 : -1;
      if (opcoes) {
        const n = opcoes.produtos.length;
        setOpcoes({ ...opcoes, indice: (opcoes.indice + passo + n) % n });
      } else if (carrinho.itens.length > 0) {
        setSelecionado(Math.min(Math.max(indiceValido + passo, 0), carrinho.itens.length - 1));
      }
    } else if (e.key === 'Escape') {
      e.preventDefault();
      if (opcoes) setOpcoes(null);
      else setTexto('');
      setAviso(null);
    } else if (e.key === 'Delete' && texto === '') {
      e.preventDefault();
      remover();
    } else if ((e.key === '+' || e.key === '-') && texto === '') {
      e.preventDefault();
      ajustar(e.key === '+' ? 1 : -1);
    }
  }

  /** Atalhos de função valem em qualquer ponto da tela de venda. */
  function aoTeclarVenda(e: KeyboardEvent<HTMLElement>) {
    if (painel !== 'venda') return;
    if (e.key === 'F2') {
      e.preventDefault();
      abrirPagamento();
    } else if (e.key === 'F4') {
      e.preventDefault();
      if (itemSelecionado) setEditando(String(itemSelecionado.quantidadeMilesimos / MILESIMOS).replace('.', ','));
    } else if (e.key === 'F8') {
      e.preventDefault();
      if (carrinho.itens.length > 0) setPainel('limpar');
    }
  }

  function limparCarrinho() {
    alterar({ tipo: 'limpar' });
    setSelecionado(0);
    setAviso({ nivel: 'info', texto: 'Carrinho limpo.' });
    setPainel('venda');
  }

  function aoTeclarPainel(e: KeyboardEvent<HTMLElement>) {
    if (e.key === 'Escape') {
      e.preventDefault();
      setPainel('venda');
      return;
    }
    if (painel === 'limpar' && e.key === 'Enter') {
      e.preventDefault();
      limparCarrinho();
    } else if (painel === 'pagamento') {
      const f = FORMAS_PAGAMENTO.find((x) => x.tecla === e.key);
      if (f) {
        e.preventDefault();
        setForma(f.id);
      } else if (e.key === 'Enter') {
        e.preventDefault();
        setPagamentoPronto(forma);
        setPainel('venda');
      }
    }
  }

  return (
    <div className="pdv" onKeyDown={aoTeclarVenda}>
      <header className="pdv__topo">
        <h1>PDV</h1>
        <p>
          {loja} · {operador}
        </p>
        <p className={`pdv__turno ${turno ? 'pdv__turno--ok' : 'pdv__turno--alerta'}`}>
          {turno === undefined
            ? 'Verificando caixa…'
            : turno
              ? `✔ Caixa aberto · terminal ${turno.terminal}`
              : '⚠ Nenhum turno aberto: abra o caixa para concluir vendas'}
        </p>
        {!online && (
          <p className="pdv__turno--alerta" role="status">
            ⚠ Sem conexão com o servidor: venda, pagamento, caixa e fiscal só são confirmados com a rede.
            {catalogoLocalEm && ` Produtos lidos do catálogo salvo em ${new Date(catalogoLocalEm).toLocaleString('pt-BR', { dateStyle: 'short', timeStyle: 'short' })} (preços podem estar desatualizados).`}
          </p>
        )}
      </header>

      <section className="pdv__entrada" aria-label="Leitura e busca">
        <label htmlFor="pdv-busca">Código de barras, SKU ou descrição</label>
        <input
          id="pdv-busca"
          ref={busca}
          value={texto}
          onChange={(e) => setTexto(e.target.value)}
          onKeyDown={aoTeclarBusca}
          disabled={painel !== 'venda'}
          autoComplete="off"
          inputMode="search"
          aria-describedby="pdv-ajuda"
          aria-controls={opcoes ? 'pdv-opcoes' : undefined}
        />
        <p id="pdv-ajuda" className="pdv__ajuda">
          Enter adiciona · 3*código define a quantidade · ↑↓ linha · +/− ajusta · F4 quantidade · Delete remove · F2 pagamento · F8 limpa
        </p>
        <div role="status" aria-live="polite" className={aviso ? `pdv__aviso pdv__aviso--${aviso.nivel}` : 'pdv__aviso'}>
          {aviso?.texto}
        </div>
        {opcoes && (
          <ul id="pdv-opcoes" className="pdv__opcoes" role="listbox" aria-label="Produtos encontrados">
            {opcoes.produtos.map((p, i) => (
              <li
                key={p.id}
                role="option"
                aria-selected={i === opcoes.indice}
                className={i === opcoes.indice ? 'is-ativo' : undefined}
                onMouseDown={(e) => {
                  e.preventDefault();
                  escolherOpcao(i);
                }}
              >
                {p.descricao} <small>({p.sku})</small> — {formatarMoeda(Math.round(p.preco * 100))}
              </li>
            ))}
          </ul>
        )}
      </section>

      <section className="pdv__carrinho" aria-label="Carrinho">
        <table>
          <caption>
            Carrinho · {resumo.linhas} linha(s)
          </caption>
          <thead>
            <tr>
              <th scope="col">Produto</th>
              <th scope="col" className="num">Qtd.</th>
              <th scope="col" className="num">Unit.</th>
              <th scope="col" className="num">Total</th>
            </tr>
          </thead>
          <tbody>
            {carrinho.itens.length === 0 && (
              <tr>
                <td colSpan={4}>Carrinho vazio. Passe o leitor ou digite um código.</td>
              </tr>
            )}
            {carrinho.itens.map((item, i) => (
              <tr
                key={item.produtoId}
                aria-selected={i === indiceValido}
                className={i === indiceValido ? 'is-ativo' : undefined}
                onClick={() => setSelecionado(i)}
              >
                <td>
                  {item.descricao} <small>{item.sku}</small>
                </td>
                <td className="num">
                  {editando !== null && i === indiceValido ? (
                    <input
                      ref={edicao}
                      className="pdv__qtd"
                      aria-label={`Quantidade de ${item.descricao}`}
                      value={editando}
                      onChange={(e) => setEditando(e.target.value)}
                      onKeyDown={aoTeclarEdicao}
                      onBlur={() => setEditando(null)}
                      inputMode="decimal"
                    />
                  ) : (
                    <>
                      {formatarQuantidade(item.quantidadeMilesimos, item.unidade)} {item.unidade}
                    </>
                  )}
                </td>
                <td className="num">{formatarMoeda(item.precoCentavos)}</td>
                <td className="num">{formatarMoeda(totalItem(item))}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </section>

      <footer className="pdv__total" aria-label="Total e pagamento">
        <div>
          <span>Total</span>
          <strong data-testid="total">{formatarMoeda(total)}</strong>
        </div>
        <p>
          {pagamentoPronto
            ? `Pagamento: ${pagamentoNome}. A conclusão da venda, a baixa de estoque e o registro no caixa chegam com PDV-02.`
            : 'Pagamento: não escolhido'}
          {!online && (
            <strong className="pdv__rede" role="status">
              {' '}
              ⚠ Sem conexão: a venda só é confirmada pelo servidor. O carrinho fica salvo neste aparelho.
            </strong>
          )}
        </p>
        <button type="button" onClick={abrirPagamento}>
          Pagamento (F2)
        </button>
      </footer>

      {painel !== 'venda' && (
        <div className="pdv__modal" role="dialog" aria-modal="true" aria-label={painel === 'pagamento' ? 'Forma de pagamento' : 'Limpar carrinho'}>
          <div ref={painelPagamento} tabIndex={-1} onKeyDown={aoTeclarPainel} className="pdv__modal-caixa">
            {painel === 'pagamento' ? (
              <>
                <h2>Forma de pagamento · {formatarMoeda(total)}</h2>
                {!online && (
                  <p role="status" className="pdv__aviso pdv__aviso--erro">
                    Sem conexão: a confirmação do pagamento e da venda depende da rede.
                  </p>
                )}
                <fieldset>
                  <legend>Escolha com 1–4 ou ↑↓ e confirme com Enter</legend>
                  {FORMAS_PAGAMENTO.map((f) => (
                    <label key={f.id}>
                      <input type="radio" name="forma" checked={forma === f.id} onChange={() => setForma(f.id)} />
                      {f.tecla} · {f.nome}
                    </label>
                  ))}
                  <label className="is-desabilitado">
                    <input type="radio" name="forma" disabled />5 · Fiado — indisponível até o cadastro de clientes (CLI-01) e a decisão da loja
                  </label>
                </fieldset>
                <div className="pdv__acoes">
                  <button
                    type="button"
                    onClick={() => {
                      setPagamentoPronto(forma);
                      setPainel('venda');
                    }}
                  >
                    Confirmar (Enter)
                  </button>
                  <button type="button" onClick={() => setPainel('venda')}>
                    Voltar (Esc)
                  </button>
                </div>
              </>
            ) : (
              <>
                <h2>Limpar o carrinho?</h2>
                <p>{resumo.linhas} linha(s), {formatarMoeda(total)}. Enter confirma, Esc volta.</p>
                <div className="pdv__acoes">
                  <button type="button" onClick={limparCarrinho}>
                    Limpar (Enter)
                  </button>
                  <button type="button" onClick={() => setPainel('venda')}>
                    Voltar (Esc)
                  </button>
                </div>
              </>
            )}
          </div>
        </div>
      )}
    </div>
  );
}
