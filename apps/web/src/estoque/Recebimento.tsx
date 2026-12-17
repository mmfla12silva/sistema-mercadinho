import { ErroApi, type Fornecedor, type NovoRecebimento, type Produto, type Recebimento as RecebimentoRegistrado } from '@mercadinho/contracts';
import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import { lerQuantidade } from '../pdv/dinheiro';

export interface ServicoRecebimento {
  buscarProdutos: (filtro: { q?: string; limite?: number }) => Promise<Produto[]>;
  fornecedores: () => Promise<Fornecedor[]>;
  receber: (recebimento: NovoRecebimento) => Promise<RecebimentoRegistrado>;
  recebimentos: (limite?: number) => Promise<RecebimentoRegistrado[]>;
}

const BASE = 'BASE';
const mensagem = (e: unknown): string => (e instanceof ErroApi ? e.message : 'Não foi possível concluir. Confira a conexão e tente de novo.');
const moeda = (n: number, casas = 2) => n.toLocaleString('pt-BR', { style: 'currency', currency: 'BRL', minimumFractionDigits: casas, maximumFractionDigits: 4 });
const numero = (n: number) => n.toLocaleString('pt-BR', { maximumFractionDigits: 3 });
const dataHora = (iso: string) => new Date(iso).toLocaleString('pt-BR', { dateStyle: 'short', timeStyle: 'short' });
const novaChave = () => (typeof crypto !== 'undefined' && 'randomUUID' in crypto ? crypto.randomUUID() : `rec-${Date.now()}-${Math.random().toString(36).slice(2)}`);

/** Custo em reais com até 4 casas ("5", "5,25", "5.2575"); maior que zero. */
export function lerCusto(texto: string): number | null {
  const m = /^(\d{1,7})(?:[.,](\d{1,4}))?$/.exec(texto.trim());
  if (!m) return null;
  const n = Number(`${m[1]}.${m[2] ?? '0'}`);
  return n > 0 ? n : null;
}

interface ItemRascunho {
  produto: Produto;
  /** `BASE` (unidade de venda) ou o id da embalagem. */
  destino: string;
  quantidade: number;
  custoUnitario: number;
  lote?: string;
  validade?: string;
}

/** Arredonda a 4 casas, como a API guarda o custo. */
const custoBase = (custoEmbalagem: number, fator: number) => Math.round((custoEmbalagem / fator) * 10000) / 10000;

/**
 * Recebimento de mercadoria (EST-01 e CAT-02): entrada de estoque fora de pedido de compra. O item pode ser recebido na
 * unidade de venda ou por caixa/pacote: a quantidade é o número de embalagens, o custo é o de uma embalagem e a API
 * converte pelo fator vigente, que fica gravado no recebimento. A tela mostra a conversão antes de confirmar. A chave
 * da operação é gerada uma vez por recebimento e reaproveitada no reenvio, então retentar nunca duplica a entrada.
 * Exige ESTOQUE_MOVIMENTAR e conexão.
 */
export function Recebimento({ servico, gerarChave = novaChave }: { servico: ServicoRecebimento; gerarChave?: () => string }) {
  const [fornecedores, setFornecedores] = useState<Fornecedor[]>([]);
  const [fornecedorId, setFornecedorId] = useState('');
  const [documento, setDocumento] = useState('');
  const [observacao, setObservacao] = useState('');
  const [itens, setItens] = useState<ItemRascunho[]>([]);
  const [busca, setBusca] = useState('');
  const [achados, setAchados] = useState<Produto[] | null>(null);
  const [produto, setProduto] = useState<Produto | null>(null);
  const [destino, setDestino] = useState(BASE);
  const [quantidade, setQuantidade] = useState('');
  const [custo, setCusto] = useState('');
  const [lote, setLote] = useState('');
  const [validade, setValidade] = useState('');
  const [erroItem, setErroItem] = useState<string | null>(null);
  const [erro, setErro] = useState<string | null>(null);
  const [ok, setOk] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);
  const [historico, setHistorico] = useState<RecebimentoRegistrado[] | null>(null);
  /** Chave da operação em curso; some quando o conteúdo muda, para a nova operação não reaproveitar a antiga. */
  const chave = useRef<string | null>(null);

  const carregarHistorico = useCallback(() => {
    servico.recebimentos(10).then(setHistorico, () => setHistorico([]));
  }, [servico]);
  useEffect(() => {
    servico.fornecedores().then(setFornecedores, () => setFornecedores([]));
    carregarHistorico();
  }, [servico, carregarHistorico]);

  const mudou = () => {
    chave.current = null;
    setOk(null);
  };

  async function buscar(e: FormEvent) {
    e.preventDefault();
    setErroItem(null);
    try {
      setAchados(await servico.buscarProdutos({ q: busca.trim(), limite: 10 }));
    } catch (falha) {
      setErroItem(mensagem(falha));
    }
  }

  function escolher(p: Produto) {
    setProduto(p);
    setDestino(BASE);
    setQuantidade('');
    setCusto('');
    setLote('');
    setValidade('');
    setAchados(null);
    setErroItem(null);
  }

  const embalagensAtivas = (produto?.embalagens ?? []).filter((e) => e.ativo);
  const embalagem = produto && destino !== BASE ? embalagensAtivas.find((e) => e.id === destino) : undefined;

  function incluir(e: FormEvent) {
    e.preventDefault();
    if (!produto) return setErroItem('Escolha o produto.');
    const custoLido = lerCusto(custo);
    if (custoLido === null) return setErroItem('Custo inválido (ex.: 5,25, com até 4 casas).');
    let qtd: number;
    if (embalagem) {
      if (!/^\d{1,5}$/.test(quantidade.trim()) || Number(quantidade) <= 0) return setErroItem('Informe quantas embalagens chegaram (número inteiro).');
      qtd = Number(quantidade.trim());
    } else {
      const m = lerQuantidade(quantidade, produto.unidade);
      if (m === null) return setErroItem(`Quantidade inválida para ${produto.unidade}${['UN', 'CX', 'PCT'].includes(produto.unidade) ? ' (número inteiro)' : ' (até 3 casas)'}.`);
      qtd = m / 1000;
    }
    setErroItem(null);
    mudou();
    setItens((l) => [
      ...l,
      { produto, destino, quantidade: qtd, custoUnitario: custoLido, ...(lote.trim() ? { lote: lote.trim() } : {}), ...(validade ? { validade } : {}) },
    ]);
    setProduto(null);
    setBusca('');
  }

  function remover(i: number) {
    mudou();
    setItens((l) => l.filter((_, k) => k !== i));
  }

  const converter = (i: ItemRascunho) => {
    const emb = i.destino === BASE ? undefined : (i.produto.embalagens ?? []).find((e) => e.id === i.destino);
    return emb
      ? { texto: `${numero(i.quantidade)} ${emb.tipo === 'CX' ? 'cx' : 'pct'} (${emb.nome}) × fator ${numero(emb.fator)} = ${numero(i.quantidade * emb.fator)} ${i.produto.unidade}`, custo: `${moeda(i.custoUnitario)} por ${emb.tipo === 'CX' ? 'caixa' : 'pacote'} → ${moeda(custoBase(i.custoUnitario, emb.fator), 4)} por ${i.produto.unidade}` }
      : { texto: `${numero(i.quantidade)} ${i.produto.unidade}`, custo: `${moeda(i.custoUnitario)} por ${i.produto.unidade}` };
  };

  async function confirmar() {
    if (itens.length === 0) return setErro('Inclua ao menos um item.');
    setErro(null);
    setOk(null);
    chave.current ??= gerarChave();
    setEnviando(true);
    try {
      const r = await servico.receber({
        chaveOperacao: chave.current,
        ...(fornecedorId ? { fornecedorId } : {}),
        ...(documento.trim() ? { documentoRef: documento.trim() } : {}),
        ...(observacao.trim() ? { observacao: observacao.trim() } : {}),
        itens: itens.map((i) => ({
          produtoId: i.produto.id,
          quantidade: i.quantidade,
          custoUnitario: i.custoUnitario,
          ...(i.destino !== BASE ? { embalagemId: i.destino } : {}),
          ...(i.lote ? { lote: i.lote } : {}),
          ...(i.validade ? { validade: i.validade } : {}),
        })),
      });
      setItens([]);
      setDocumento('');
      setObservacao('');
      setFornecedorId('');
      chave.current = null;
      setOk(`Recebimento confirmado: ${r.itens.length} ${r.itens.length === 1 ? 'item entrou' : 'itens entraram'} no estoque.`);
      carregarHistorico();
    } catch (falha) {
      // Recusa definitiva da API: a chave só serve para esta tentativa. Sem resposta, a chave fica para o reenvio.
      if (falha instanceof ErroApi && falha.status < 500) chave.current = null;
      setErro(falha instanceof ErroApi && falha.status < 500 ? mensagem(falha) : 'Sem confirmação do servidor. O recebimento pode ou não ter sido registrado: confirme de novo para reenviar a mesma operação, sem entrada duplicada.');
    } finally {
      setEnviando(false);
    }
  }

  return (
    <section className="gestao" aria-label="Recebimento de mercadoria">
      <h2>Recebimento de mercadoria</h2>
      <p className="gestao__dica">
        Receba pela unidade de venda ou por caixa e pacote cadastrados no produto: o estoque entra convertido pelo fator, e o fator da época fica gravado.
        Para mercadoria de pedido de compra, use Compras.
      </p>
      {ok && (
        <p role="status" className="estado estado--ok">
          ✔ {ok}
        </p>
      )}
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}

      <div className="gestao__form" aria-label="Dados do recebimento">
        <label>
          Fornecedor (opcional)
          <select value={fornecedorId} onChange={(e) => { setFornecedorId(e.target.value); mudou(); }}>
            <option value="">Sem fornecedor</option>
            {fornecedores.filter((f) => f.ativo).map((f) => (
              <option key={f.id} value={f.id}>
                {f.nome}
              </option>
            ))}
          </select>
        </label>
        <label>
          Documento (nota, romaneio)
          <input value={documento} onChange={(e) => { setDocumento(e.target.value); mudou(); }} maxLength={60} autoComplete="off" />
        </label>
        <label>
          Observação
          <input value={observacao} onChange={(e) => { setObservacao(e.target.value); mudou(); }} maxLength={200} autoComplete="off" />
        </label>
      </div>

      <form className="gestao__form" onSubmit={(e) => void buscar(e)} aria-label="Buscar produto">
        <h3>Itens</h3>
        <label>
          Produto (SKU, código ou descrição)
          <input value={busca} onChange={(e) => setBusca(e.target.value)} autoComplete="off" />
        </label>
        <div className="gestao__acoes">
          <button type="submit">Buscar produto</button>
        </div>
      </form>
      {achados && (achados.length === 0 ? <p>Nenhum produto encontrado.</p> : (
        <ul className="gestao__lista" aria-label="Produtos encontrados">
          {achados.map((p) => (
            <li key={p.id}>
              <button type="button" onClick={() => escolher(p)}>
                {p.sku} · {p.descricao} ({p.unidade})
              </button>
            </li>
          ))}
        </ul>
      ))}

      {produto && (
        <form className="gestao__form" onSubmit={incluir} aria-label="Incluir item">
          <h4>
            {produto.sku} · {produto.descricao}
          </h4>
          <label>
            Receber em
            <select value={destino} onChange={(e) => { setDestino(e.target.value); setQuantidade(''); setCusto(''); }}>
              <option value={BASE}>Unidade de venda ({produto.unidade})</option>
              {embalagensAtivas.map((e) => (
                <option key={e.id} value={e.id}>
                  {e.nome} · {e.tipo === 'CX' ? 'caixa' : 'pacote'} com {numero(e.fator)} {produto.unidade}
                </option>
              ))}
            </select>
          </label>
          {embalagensAtivas.length === 0 && <p className="gestao__dica">Este produto não tem caixa ou pacote ativo. Cadastre em Produtos para receber por embalagem.</p>}
          <label>
            {embalagem ? `Quantidade de ${embalagem.tipo === 'CX' ? 'caixas' : 'pacotes'}` : `Quantidade (${produto.unidade})`}
            <input value={quantidade} onChange={(e) => setQuantidade(e.target.value)} inputMode="decimal" autoComplete="off" />
          </label>
          <label>
            {embalagem ? `Custo de ${embalagem.tipo === 'CX' ? 'uma caixa' : 'um pacote'} (R$)` : `Custo por ${produto.unidade} (R$)`}
            <input value={custo} onChange={(e) => setCusto(e.target.value)} inputMode="decimal" autoComplete="off" />
          </label>
          <label>
            Lote (opcional)
            <input value={lote} onChange={(e) => setLote(e.target.value)} maxLength={40} autoComplete="off" />
          </label>
          <label>
            Validade (opcional)
            <input type="date" value={validade} onChange={(e) => setValidade(e.target.value)} />
          </label>
          {embalagem && lerCusto(custo) !== null && /^\d+$/.test(quantidade.trim()) && Number(quantidade) > 0 && (
            <p className="gestao__dica" role="note">
              {numero(Number(quantidade))} × {numero(embalagem.fator)} = {numero(Number(quantidade) * embalagem.fator)} {produto.unidade} · custo{' '}
              {moeda(custoBase(lerCusto(custo) as number, embalagem.fator), 4)} por {produto.unidade}
            </p>
          )}
          {erroItem && (
            <p role="alert" className="estado estado--erro">
              ✖ {erroItem}
            </p>
          )}
          <div className="gestao__acoes">
            <button type="submit">Incluir item</button>
            <button type="button" onClick={() => setProduto(null)}>
              Cancelar item
            </button>
          </div>
        </form>
      )}
      {!produto && erroItem && (
        <p role="alert" className="estado estado--erro">
          ✖ {erroItem}
        </p>
      )}

      {itens.length === 0 ? (
        <p>Nenhum item no recebimento.</p>
      ) : (
        <ul className="gestao__cartoes" aria-label="Itens do recebimento">
          {itens.map((i, k) => {
            const c = converter(i);
            return (
              <li key={`${i.produto.id}-${k}`}>
                <strong>
                  {i.produto.sku} · {i.produto.descricao}
                </strong>
                <span>{c.texto}</span>
                <span className="gestao__sku">{c.custo}</span>
                {(i.lote || i.validade) && (
                  <span className="gestao__sku">
                    {i.lote ? `Lote ${i.lote}` : ''}
                    {i.lote && i.validade ? ' · ' : ''}
                    {i.validade ? `Validade ${i.validade.split('-').reverse().join('/')}` : ''}
                  </span>
                )}
                <div className="gestao__acoes">
                  <button type="button" onClick={() => remover(k)} aria-label={`Remover ${i.produto.sku}`}>
                    Remover
                  </button>
                </div>
              </li>
            );
          })}
        </ul>
      )}
      <div className="gestao__acoes">
        <button type="button" disabled={enviando || itens.length === 0} onClick={() => void confirmar()}>
          {enviando ? 'Confirmando…' : 'Confirmar recebimento'}
        </button>
      </div>

      <h3>Últimos recebimentos</h3>
      {historico === null ? (
        <p>Carregando…</p>
      ) : historico.length === 0 ? (
        <p>Nenhum recebimento registrado.</p>
      ) : (
        <ul className="gestao__cartoes" aria-label="Últimos recebimentos">
          {historico.map((r) => (
            <li key={r.id}>
              <strong>
                {dataHora(r.confirmadoEm)}
                {r.fornecedorNome ? ` · ${r.fornecedorNome}` : ''}
                {r.documentoRef ? ` · ${r.documentoRef}` : ''}
              </strong>
              {r.pedidoCompraId && <span className="gestao__etiqueta">Pedido de compra</span>}
              {r.itens.map((i) => (
                <span key={i.id} className="gestao__sku">
                  {i.sku} · {i.descricao}: {i.embalagem ? `${numero(i.embalagem.quantidadeEmbalagens)} × ${i.embalagem.nome} (fator ${numero(i.embalagem.fator)}) = ${numero(i.quantidade)}` : numero(i.quantidade)}
                  {i.embalagem ? ' na unidade de venda' : ''}
                </span>
              ))}
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}
