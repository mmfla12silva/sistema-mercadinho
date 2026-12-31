import {
  ErroApi,
  type DadosFornecedor,
  type Fornecedor,
  type NovaEntregaPedido,
  type NovoPedidoCompra,
  type PedidoCompra,
  type Produto,
  type Recebimento,
  type ResumoPedidoCompra,
  type StatusPedidoCompra,
  type Unidade,
} from '@mercadinho/contracts';
import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { useChavePorConteudo } from '../financeiro/ContasReceber';
import { CreditoFornecedor, Documentos, type PermissoesDocumentos, type ServicoDocumentosCompra } from './Documentos';
import { Janela } from '../layout/Janela';
import { AvisoListaParcial, useListaPaginada } from '../layout/listaPaginada';
import { formatarMoeda, lerQuantidade, unidadeInteira } from '../pdv/dinheiro';

export interface ServicoCompras {
  pedidos: (filtro?: { status?: StatusPedidoCompra; limite?: number; deslocamento?: number }) => Promise<ResumoPedidoCompra[]>;
  pedido: (id: string) => Promise<PedidoCompra>;
  criarPedido: (pedido: NovoPedidoCompra) => Promise<PedidoCompra>;
  atualizarPedido: (id: string, pedido: NovoPedidoCompra) => Promise<PedidoCompra>;
  aprovarPedido: (id: string) => Promise<PedidoCompra>;
  cancelarPedido: (id: string, motivo: string) => Promise<PedidoCompra>;
  receber: (pedidoId: string, entrega: NovaEntregaPedido) => Promise<Recebimento>;
  fornecedores: (q?: string) => Promise<Fornecedor[]>;
  criarFornecedor: (dados: DadosFornecedor) => Promise<Fornecedor>;
  atualizarFornecedor: (id: string, dados: DadosFornecedor) => Promise<Fornecedor>;
  /** Busca de produtos para os itens do pedido. */
  produtos: (q: string) => Promise<Produto[]>;
}

export interface PermissoesCompras {
  /** COMPRA_GERENCIAR: criar, editar e cancelar pedidos; cadastrar fornecedores. */
  gerenciar: boolean;
  /** COMPRA_APROVAR. */
  aprovar: boolean;
  /** ESTOQUE_MOVIMENTAR: receber a entrega. */
  receber: boolean;
}

const mensagem = (e: unknown): string => (e instanceof ErroApi ? e.message : 'Não foi possível concluir. Confira a conexão e tente de novo.');
const reais = (v: number) => formatarMoeda(Math.round(v * 100));
const dia = (iso?: string | null) => (iso ? iso.slice(0, 10).split('-').reverse().join('/') : '—');
const qtd = (n: number) => n.toLocaleString('pt-BR', { maximumFractionDigits: 3 });
const STATUS: Record<StatusPedidoCompra, string> = {
  RASCUNHO: 'Rascunho',
  APROVADO: 'Aprovado',
  PARCIAL: 'Recebido em parte',
  RECEBIDO: 'Recebido',
  SALDO_CANCELADO: 'Saldo cancelado',
  CANCELADO: 'Cancelado',
};
/** Custo com até 4 casas ("12,5", "12.5000"), sem negativos; devolve número ou null. */
function lerCusto(texto: string): number | null {
  const m = /^(\d{1,7})(?:[.,](\d{1,4}))?$/.exec(texto.trim());
  return m ? Number(`${m[1]}.${m[2] ?? '0'}`) : null;
}
const campoCusto = (n: number) => String(n).replace('.', ',');
const somaMilesimos = (qMil: number, custo: number) => Math.round((qMil / 1000) * custo * 100) / 100;

type Aba = 'pedidos' | 'documentos' | 'fornecedores';

/**
 * Compras (COM-01): pedidos (rascunho, aprovação, entrega total ou parcial, cancelamento) e fornecedores. A API é a
 * autoridade: situação, justificativa de divergência, reenvio idempotente e permissões são validados lá. Exige conexão.
 */
export function Compras({
  servico,
  permissoes,
  documentos,
  permissoesDocumentos,
}: {
  servico: ServicoCompras;
  permissoes: PermissoesCompras;
  /** Documentos de compra e crédito do fornecedor; sem o serviço a aba não aparece. */
  documentos?: ServicoDocumentosCompra;
  permissoesDocumentos?: PermissoesDocumentos;
}) {
  const [aba, setAba] = useState<Aba>('pedidos');
  return (
    <section className="gestao" aria-label="Compras">
      <h2>Compras</h2>
      <div className="gestao__barra" role="tablist" aria-label="Áreas de compras">
        <button type="button" role="tab" aria-selected={aba === 'pedidos'} onClick={() => setAba('pedidos')}>
          Pedidos
        </button>
        {documentos && (
          <button type="button" role="tab" aria-selected={aba === 'documentos'} onClick={() => setAba('documentos')}>
            Documentos
          </button>
        )}
        <button type="button" role="tab" aria-selected={aba === 'fornecedores'} onClick={() => setAba('fornecedores')}>
          Fornecedores
        </button>
      </div>
      {aba === 'pedidos' && <Pedidos servico={servico} permissoes={permissoes} />}
      {aba === 'documentos' && documentos && (
        <Documentos servico={documentos} permissoes={permissoesDocumentos ?? { registrar: false, conferir: false, obrigacao: false, devolver: false }} />
      )}
      {aba === 'fornecedores' && <Fornecedores servico={servico} gerenciar={permissoes.gerenciar} creditos={documentos} />}
    </section>
  );
}

// ---------- pedidos ----------

type FiltroStatus = StatusPedidoCompra | '';

function Pedidos({ servico, permissoes }: { servico: ServicoCompras; permissoes: PermissoesCompras }) {
  const [status, setStatus] = useState<FiltroStatus>('');
  const [ok, setOk] = useState<string | null>(null);
  const [aberto, setAberto] = useState<string | null>(null);
  const [editando, setEditando] = useState<PedidoCompra | 'novo' | null>(null);

  const buscarPagina = useCallback(
    (limite: number, deslocamento: number) => servico.pedidos({ ...(status ? { status } : {}), limite, deslocamento }),
    [servico, status],
  );
  const pagina = useListaPaginada(buscarPagina);
  const { lista } = pagina;
  const erro = pagina.falha ? mensagem(pagina.falha) : null;
  const carregar = pagina.recarregar;

  return (
    <>
      {ok && !aberto && (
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
          Situação
          <select value={status} onChange={(e) => setStatus(e.target.value as FiltroStatus)}>
            <option value="">Todas</option>
            {(Object.keys(STATUS) as StatusPedidoCompra[]).map((s) => (
              <option key={s} value={s}>
                {STATUS[s]}
              </option>
            ))}
          </select>
        </label>
        <button type="button" onClick={carregar}>
          Atualizar
        </button>
        {permissoes.gerenciar && (
          <button
            type="button"
            onClick={() => {
              setEditando('novo');
              setOk(null);
            }}
          >
            Novo pedido
          </button>
        )}
      </div>
      {lista === null ? (
        <p>Carregando pedidos…</p>
      ) : lista.length === 0 ? (
        <p>Nenhum pedido encontrado.</p>
      ) : (
        <ul className="gestao__cartoes" aria-label="Lista de pedidos">
          {lista.map((p) => (
            <li key={p.id}>
              <button
                type="button"
                className="gestao__cartao"
                onClick={() => {
                  setAberto(p.id);
                  setOk(null);
                }}
              >
                <strong>Pedido {p.numero}</strong>
                <span className="gestao__sku">{p.fornecedorNome}</span>
                <span className="gestao__preco">{reais(p.valorTotal)}</span>
                <span className="gestao__sku">{p.previsaoEntrega ? `previsto para ${dia(p.previsaoEntrega)}` : 'sem previsão de entrega'}</span>
                <span className={p.status === 'RECEBIDO' ? 'gestao__etiqueta gestao__etiqueta--ok' : 'gestao__etiqueta'}>{STATUS[p.status]}</span>
              </button>
            </li>
          ))}
        </ul>
      )}
      <AvisoListaParcial pagina={pagina} nome="pedidos" />

      {editando && (
        <FormPedido
          servico={servico}
          pedido={editando === 'novo' ? null : editando}
          aoFechar={() => setEditando(null)}
          aoSalvar={(p) => {
            setEditando(null);
            setOk(`Pedido ${p.numero} salvo como rascunho.`);
            setAberto(null);
            carregar();
          }}
        />
      )}
      {aberto && !editando && (
        <DetalhePedido
          key={aberto}
          servico={servico}
          pedidoId={aberto}
          permissoes={permissoes}
          aoFechar={() => setAberto(null)}
          aoEditar={(p) => setEditando(p)}
          aoMudar={(texto) => {
            setOk(texto);
            carregar();
          }}
        />
      )}
    </>
  );
}

function DetalhePedido({
  servico,
  pedidoId,
  permissoes,
  aoFechar,
  aoEditar,
  aoMudar,
}: {
  servico: ServicoCompras;
  pedidoId: string;
  permissoes: PermissoesCompras;
  aoFechar: () => void;
  aoEditar: (p: PedidoCompra) => void;
  aoMudar: (texto: string) => void;
}) {
  const [pedido, setPedido] = useState<PedidoCompra | null>(null);
  const [erro, setErro] = useState<string | null>(null);
  const [ok, setOk] = useState<string | null>(null);
  const [recebendo, setRecebendo] = useState(false);
  const [cancelando, setCancelando] = useState(false);
  const [ocupado, setOcupado] = useState(false);

  const recarregar = useCallback(() => {
    servico.pedido(pedidoId).then(setPedido, (e) => setErro(mensagem(e)));
  }, [servico, pedidoId]);
  useEffect(recarregar, [recarregar]);

  const depois = (texto: string) => {
    setOk(texto);
    setErro(null);
    setRecebendo(false);
    setCancelando(false);
    recarregar();
    aoMudar(texto);
  };

  async function aprovar() {
    if (!pedido) return;
    setOcupado(true);
    setErro(null);
    try {
      await servico.aprovarPedido(pedido.id);
      depois(`Pedido ${pedido.numero} aprovado.`);
    } catch (e) {
      setErro(mensagem(e));
    } finally {
      setOcupado(false);
    }
  }

  const recebivel = pedido?.status === 'APROVADO' || pedido?.status === 'PARCIAL';
  const cancelavel = pedido?.status === 'RASCUNHO' || recebivel;

  return (
    <Janela titulo={pedido ? `Pedido ${pedido.numero}` : 'Pedido'} aoFechar={aoFechar}>
      {ok && (
        <p role="status" aria-live="polite" className="estado estado--ok">
          ✔ {ok}
        </p>
      )}
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      {!pedido ? (
        !erro && <p>Carregando pedido…</p>
      ) : (
        <>
          <p>
            <strong>{pedido.fornecedorNome}</strong> · {STATUS[pedido.status]}
          </p>
          <p className="gestao__sku">
            Total {reais(pedido.valorTotal)} · previsão {dia(pedido.previsaoEntrega)}
            {pedido.observacao ? ` · ${pedido.observacao}` : ''}
          </p>
          {pedido.cancelamentoMotivo && <p>Cancelamento: {pedido.cancelamentoMotivo}</p>}

          <h3>Itens</h3>
          <ul className="gestao__cartoes" aria-label="Itens do pedido">
            {pedido.itens.map((i) => (
              <li key={i.id} className="gestao__cartao">
                <strong>{i.descricao}</strong>
                <span className="gestao__sku">
                  {i.sku} · custo {reais(i.custoUnitario)}/{i.unidade}
                </span>
                <span>
                  Pedido {qtd(i.quantidade)} · recebido {qtd(i.quantidadeRecebida)} · cancelado {qtd(i.quantidadeCancelada)} · <strong>pendente {qtd(i.quantidadePendente)}</strong>
                </span>
              </li>
            ))}
          </ul>

          {pedido.recebimentos.length > 0 && (
            <>
              <h3>Entregas</h3>
              <ul className="gestao__cartoes" aria-label="Entregas recebidas">
                {pedido.recebimentos.map((r) => (
                  <li key={r.id} className="gestao__cartao">
                    <span>
                      {new Date(r.confirmadoEm).toLocaleString('pt-BR', { dateStyle: 'short', timeStyle: 'short' })}
                      {r.documentoRef ? ` · doc. ${r.documentoRef}` : ''}
                    </span>
                  </li>
                ))}
              </ul>
            </>
          )}

          <div className="gestao__acoes">
            {pedido.status === 'RASCUNHO' && permissoes.gerenciar && (
              <button type="button" onClick={() => aoEditar(pedido)}>
                Editar rascunho
              </button>
            )}
            {pedido.status === 'RASCUNHO' && permissoes.aprovar && (
              <button type="button" disabled={ocupado} onClick={() => void aprovar()}>
                Aprovar pedido
              </button>
            )}
            {recebivel && permissoes.receber && (
              <button type="button" onClick={() => setRecebendo(!recebendo)}>
                {recebendo ? 'Cancelar entrega' : 'Receber entrega'}
              </button>
            )}
            {cancelavel && permissoes.gerenciar && (
              <button type="button" onClick={() => setCancelando(!cancelando)}>
                {cancelando ? 'Desistir do cancelamento' : pedido.status === 'PARCIAL' ? 'Cancelar saldo' : 'Cancelar pedido'}
              </button>
            )}
          </div>
          {pedido.status === 'RASCUNHO' && permissoes.gerenciar && !permissoes.aprovar &&<p className="gestao__dica">A aprovação é feita por quem tem a permissão de aprovar compras.</p>}
          {recebendo && <FormEntrega servico={servico} pedido={pedido} aoReceber={depois} />}
          {cancelando && <FormCancelamento servico={servico} pedido={pedido} aoCancelar={depois} />}
        </>
      )}
    </Janela>
  );
}

function FormCancelamento({ servico, pedido, aoCancelar }: { servico: ServicoCompras; pedido: PedidoCompra; aoCancelar: (t: string) => void }) {
  const [motivo, setMotivo] = useState('');
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);

  async function enviar(e: FormEvent) {
    e.preventDefault();
    if (motivo.trim().length < 3) return setErro('Informe o motivo do cancelamento (ao menos 3 caracteres).');
    setErro(null);
    setEnviando(true);
    try {
      await servico.cancelarPedido(pedido.id, motivo.trim());
      aoCancelar(`Pedido ${pedido.numero} cancelado. Entregas já recebidas ficam preservadas.`);
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label="Cancelar pedido">
      <label>
        Motivo do cancelamento
        <input value={motivo} onChange={(e) => setMotivo(e.target.value)} maxLength={200} autoComplete="off" />
      </label>
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      <div className="gestao__acoes">
        <button type="submit" disabled={enviando}>
          {enviando ? 'Cancelando…' : 'Confirmar cancelamento'}
        </button>
      </div>
    </form>
  );
}

interface LinhaEntrega {
  pedidoItemId: string;
  descricao: string;
  unidade: Unidade;
  pendente: number;
  custoPedido: number;
  qtd: string;
  custo: string;
  lote: string;
  validade: string;
  justificativa: string;
}

function FormEntrega({ servico, pedido, aoReceber }: { servico: ServicoCompras; pedido: PedidoCompra; aoReceber: (t: string) => void }) {
  const [linhas, setLinhas] = useState<LinhaEntrega[]>(() =>
    pedido.itens.map((i) => ({
      pedidoItemId: i.id,
      descricao: i.descricao,
      unidade: i.unidade,
      pendente: i.quantidadePendente,
      custoPedido: i.custoUnitario,
      qtd: i.quantidadePendente > 0 ? String(i.quantidadePendente).replace('.', ',') : '',
      custo: campoCusto(i.custoUnitario),
      lote: '',
      validade: '',
      justificativa: '',
    })),
  );
  const [documento, setDocumento] = useState('');
  const [obs, setObs] = useState('');
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);
  const chavePara = useChavePorConteudo();

  const muda = (i: number, campo: keyof LinhaEntrega, valor: string) => setLinhas((l) => l.map((x, k) => (k === i ? { ...x, [campo]: valor } : x)));
  /** Divergência que a API exige justificar: quantidade acima do pendente ou custo diferente do pedido. */
  const diverge = (l: LinhaEntrega) => {
    const q = l.qtd.trim() ? lerQuantidade(l.qtd, l.unidade) : null;
    const c = lerCusto(l.custo);
    return (q !== null && q / 1000 > l.pendente) || (c !== null && c !== l.custoPedido);
  };

  async function enviar(e: FormEvent) {
    e.preventDefault();
    const itens: NovaEntregaPedido['itens'] = [];
    for (const l of linhas) {
      if (!l.qtd.trim()) continue;
      const q = lerQuantidade(l.qtd, l.unidade);
      if (q === null) return setErro(`Quantidade inválida em ${l.descricao}${unidadeInteira(l.unidade) ? ' (esta unidade aceita só número inteiro)' : ''}.`);
      const c = lerCusto(l.custo);
      if (c === null) return setErro(`Custo inválido em ${l.descricao} (ex.: 12,50).`);
      if (diverge(l) && l.justificativa.trim().length < 3) return setErro(`Justifique a divergência de ${l.descricao} (quantidade acima do pendente ou custo diferente do pedido).`);
      itens.push({
        pedidoItemId: l.pedidoItemId,
        quantidade: q / 1000,
        custoUnitario: c,
        ...(l.lote.trim() ? { lote: l.lote.trim() } : {}),
        ...(l.validade ? { validade: l.validade } : {}),
        ...(l.justificativa.trim() ? { justificativa: l.justificativa.trim() } : {}),
      });
    }
    if (itens.length === 0) return setErro('Informe a quantidade recebida de ao menos um item.');
    setErro(null);
    setEnviando(true);
    try {
      await servico.receber(pedido.id, {
        chaveOperacao: chavePara(JSON.stringify([pedido.id, documento.trim(), obs.trim(), itens])),
        ...(documento.trim() ? { documentoRef: documento.trim() } : {}),
        ...(obs.trim() ? { observacao: obs.trim() } : {}),
        itens,
      });
      aoReceber(`Entrega do pedido ${pedido.numero} recebida: ${itens.length} item(ns) entraram no estoque.`);
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label="Receber entrega">
      <p className="gestao__dica">Deixe em branco o item que não chegou. Quantidade acima do pendente ou custo diferente do pedido pedem justificativa.</p>
      {linhas.map((l, i) => (
        <fieldset key={l.pedidoItemId}>
          <legend>
            {l.descricao} (pendente {qtd(l.pendente)})
          </legend>
          <label>
            Quantidade recebida de {l.descricao}
            <input inputMode="decimal" value={l.qtd} onChange={(e) => muda(i, 'qtd', e.target.value)} autoComplete="off" />
          </label>
          <label>
            Custo unitário de {l.descricao}
            <input inputMode="decimal" value={l.custo} onChange={(e) => muda(i, 'custo', e.target.value)} autoComplete="off" />
          </label>
          <label>
            Lote de {l.descricao}
            <input value={l.lote} onChange={(e) => muda(i, 'lote', e.target.value)} maxLength={40} autoComplete="off" />
          </label>
          <label>
            Validade de {l.descricao}
            <input type="date" value={l.validade} onChange={(e) => muda(i, 'validade', e.target.value)} />
          </label>
          {l.qtd.trim() && diverge(l) && (
            <label>
              Justificativa da divergência de {l.descricao}
              <input value={l.justificativa} onChange={(e) => muda(i, 'justificativa', e.target.value)} maxLength={200} autoComplete="off" />
            </label>
          )}
        </fieldset>
      ))}
      <label>
        Documento (nota ou romaneio)
        <input value={documento} onChange={(e) => setDocumento(e.target.value)} maxLength={60} autoComplete="off" />
      </label>
      <label>
        Observação
        <input value={obs} onChange={(e) => setObs(e.target.value)} maxLength={200} autoComplete="off" />
      </label>
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      <div className="gestao__acoes">
        <button type="submit" disabled={enviando}>
          {enviando ? 'Recebendo…' : 'Confirmar entrega'}
        </button>
      </div>
    </form>
  );
}

interface LinhaPedido {
  produtoId: string;
  sku: string;
  descricao: string;
  unidade: Unidade;
  qtd: string;
  custo: string;
}

function FormPedido({ servico, pedido, aoFechar, aoSalvar }: { servico: ServicoCompras; pedido: PedidoCompra | null; aoFechar: () => void; aoSalvar: (p: PedidoCompra) => void }) {
  const [fornecedores, setFornecedores] = useState<Fornecedor[]>([]);
  const [fornecedorId, setFornecedorId] = useState(pedido?.fornecedorId ?? '');
  const [previsao, setPrevisao] = useState(pedido?.previsaoEntrega?.slice(0, 10) ?? '');
  const [obs, setObs] = useState(pedido?.observacao ?? '');
  const [linhas, setLinhas] = useState<LinhaPedido[]>(
    () => pedido?.itens.map((i) => ({ produtoId: i.produtoId, sku: i.sku, descricao: i.descricao, unidade: i.unidade, qtd: String(i.quantidade).replace('.', ','), custo: campoCusto(i.custoUnitario) })) ?? [],
  );
  const [busca, setBusca] = useState('');
  const [achados, setAchados] = useState<Produto[]>([]);
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);

  useEffect(() => {
    servico.fornecedores().then((f) => setFornecedores(f.filter((x) => x.ativo || x.id === pedido?.fornecedorId)), (e) => setErro(mensagem(e)));
  }, [servico, pedido?.fornecedorId]);

  async function procurar() {
    if (!busca.trim()) return;
    try {
      setAchados(await servico.produtos(busca.trim()));
      setErro(null);
    } catch (e) {
      setErro(mensagem(e));
    }
  }
  function adicionar(p: Produto) {
    if (linhas.some((l) => l.produtoId === p.id)) return setErro(`${p.descricao} já está no pedido.`);
    setLinhas((l) => [...l, { produtoId: p.id, sku: p.sku, descricao: p.descricao, unidade: p.unidade, qtd: '', custo: '' }]);
    setAchados([]);
    setBusca('');
    setErro(null);
  }
  const muda = (i: number, campo: 'qtd' | 'custo', valor: string) => setLinhas((l) => l.map((x, k) => (k === i ? { ...x, [campo]: valor } : x)));

  const total = linhas.reduce((s, l) => {
    const q = lerQuantidade(l.qtd, l.unidade);
    const c = lerCusto(l.custo);
    return q !== null && c !== null ? s + somaMilesimos(q, c) : s;
  }, 0);

  async function enviar(e: FormEvent) {
    e.preventDefault();
    if (!fornecedorId) return setErro('Escolha o fornecedor.');
    if (linhas.length === 0) return setErro('Adicione ao menos um item ao pedido.');
    const itens = [];
    for (const l of linhas) {
      const q = lerQuantidade(l.qtd, l.unidade);
      if (q === null) return setErro(`Quantidade inválida em ${l.descricao}${unidadeInteira(l.unidade) ? ' (esta unidade aceita só número inteiro)' : ''}.`);
      const c = lerCusto(l.custo);
      if (c === null) return setErro(`Custo inválido em ${l.descricao} (ex.: 12,50).`);
      itens.push({ produtoId: l.produtoId, quantidade: q / 1000, custoUnitario: c });
    }
    const dados: NovoPedidoCompra = { fornecedorId, ...(previsao ? { previsaoEntrega: previsao } : {}), ...(obs.trim() ? { observacao: obs.trim() } : {}), itens };
    setErro(null);
    setEnviando(true);
    try {
      aoSalvar(pedido ? await servico.atualizarPedido(pedido.id, dados) : await servico.criarPedido(dados));
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <Janela titulo={pedido ? `Editar pedido ${pedido.numero}` : 'Novo pedido'} aoFechar={aoFechar}>
      <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label="Pedido de compra">
        <label>
          Fornecedor
          <select value={fornecedorId} onChange={(e) => setFornecedorId(e.target.value)}>
            <option value="">Escolha…</option>
            {fornecedores.map((f) => (
              <option key={f.id} value={f.id}>
                {f.nome}
              </option>
            ))}
          </select>
        </label>
        <label>
          Previsão de entrega
          <input type="date" value={previsao} onChange={(e) => setPrevisao(e.target.value)} />
        </label>
        <label>
          Observação
          <input value={obs} onChange={(e) => setObs(e.target.value)} maxLength={200} autoComplete="off" />
        </label>

        <label>
          Buscar produto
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
        <div className="gestao__acoes">
          <button type="button" onClick={() => void procurar()}>
            Procurar
          </button>
        </div>
        {achados.length > 0 && (
          <ul className="gestao__cartoes" aria-label="Produtos encontrados">
            {achados.map((p) => (
              <li key={p.id}>
                <button type="button" className="gestao__cartao" onClick={() => adicionar(p)}>
                  Adicionar {p.descricao} ({p.sku})
                </button>
              </li>
            ))}
          </ul>
        )}

        {linhas.map((l, i) => (
          <fieldset key={l.produtoId}>
            <legend>
              {l.descricao} ({l.sku}, {l.unidade})
            </legend>
            <label>
              Quantidade de {l.descricao}
              <input inputMode="decimal" value={l.qtd} onChange={(e) => muda(i, 'qtd', e.target.value)} autoComplete="off" />
            </label>
            <label>
              Custo unitário de {l.descricao}
              <input inputMode="decimal" value={l.custo} onChange={(e) => muda(i, 'custo', e.target.value)} autoComplete="off" />
            </label>
            <div className="gestao__acoes">
              <button type="button" onClick={() => setLinhas((x) => x.filter((_, k) => k !== i))}>
                Remover {l.descricao}
              </button>
            </div>
          </fieldset>
        ))}
        <p data-testid="total-pedido">
          Total do pedido: <strong>{reais(total)}</strong>
        </p>
        {erro && (
          <p role="alert" className="estado estado--erro">
            ✖ {erro}
          </p>
        )}
        <div className="gestao__acoes">
          <button type="submit" disabled={enviando}>
            {enviando ? 'Salvando…' : 'Salvar rascunho'}
          </button>
        </div>
      </form>
    </Janela>
  );
}

// ---------- fornecedores ----------

function Fornecedores({ servico, gerenciar, creditos }: { servico: ServicoCompras; gerenciar: boolean; creditos?: ServicoDocumentosCompra }) {
  const [verCredito, setVerCredito] = useState<string | null>(null);
  const [q, setQ] = useState('');
  const [lista, setLista] = useState<Fornecedor[] | null>(null);
  const [erro, setErro] = useState<string | null>(null);
  const [ok, setOk] = useState<string | null>(null);
  const [editando, setEditando] = useState<Fornecedor | 'novo' | null>(null);

  const carregar = useCallback(() => {
    servico.fornecedores(q.trim() || undefined).then(
      (r) => {
        setLista(r);
        setErro(null);
      },
      (e) => setErro(mensagem(e)),
    );
  }, [servico, q]);
  useEffect(carregar, [carregar]);

  return (
    <>
      {ok && !editando && (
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
          Buscar fornecedor
          <input value={q} onChange={(e) => setQ(e.target.value)} autoComplete="off" />
        </label>
        {gerenciar && (
          <button
            type="button"
            onClick={() => {
              setEditando('novo');
              setOk(null);
            }}
          >
            Novo fornecedor
          </button>
        )}
      </div>
      {lista === null ? (
        <p>Carregando fornecedores…</p>
      ) : lista.length === 0 ? (
        <p>Nenhum fornecedor encontrado.</p>
      ) : (
        <ul className="gestao__cartoes" aria-label="Lista de fornecedores">
          {lista.map((f) => (
            <li key={f.id} className="gestao__cartao">
              <strong>{f.nome}</strong>
              <span className="gestao__sku">{[f.documento, f.contato, f.telefone, f.email].filter(Boolean).join(' · ') || 'sem contato cadastrado'}</span>
              <span className={f.ativo ? 'gestao__etiqueta gestao__etiqueta--ok' : 'gestao__etiqueta'}>{f.ativo ? 'Ativo' : 'Inativo'}</span>
              <div className="gestao__acoes">
                {gerenciar && (
                  <button type="button" onClick={() => setEditando(f)}>
                    Editar {f.nome}
                  </button>
                )}
                {creditos && (
                  <button type="button" onClick={() => setVerCredito(f.id)}>
                    Crédito de {f.nome}
                  </button>
                )}
              </div>
            </li>
          ))}
        </ul>
      )}
      {verCredito && creditos && <CreditoFornecedor servico={creditos} fornecedorId={verCredito} aoFechar={() => setVerCredito(null)} />}
      {editando && (
        <FormFornecedor
          servico={servico}
          fornecedor={editando === 'novo' ? null : editando}
          aoFechar={() => setEditando(null)}
          aoSalvar={(f) => {
            setEditando(null);
            setOk(`Fornecedor ${f.nome} salvo.`);
            carregar();
          }}
        />
      )}
    </>
  );
}

function FormFornecedor({ servico, fornecedor, aoFechar, aoSalvar }: { servico: ServicoCompras; fornecedor: Fornecedor | null; aoFechar: () => void; aoSalvar: (f: Fornecedor) => void }) {
  const [nome, setNome] = useState(fornecedor?.nome ?? '');
  const [documento, setDocumento] = useState(fornecedor?.documento ?? '');
  const [contato, setContato] = useState(fornecedor?.contato ?? '');
  const [telefone, setTelefone] = useState(fornecedor?.telefone ?? '');
  const [email, setEmail] = useState(fornecedor?.email ?? '');
  const [observacao, setObservacao] = useState(fornecedor?.observacao ?? '');
  const [ativo, setAtivo] = useState(fornecedor?.ativo ?? true);
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);

  async function enviar(e: FormEvent) {
    e.preventDefault();
    if (nome.trim().length < 2) return setErro('Informe o nome do fornecedor.');
    const dados: DadosFornecedor = {
      nome: nome.trim(),
      ...(documento.trim() ? { documento: documento.trim() } : {}),
      ...(contato.trim() ? { contato: contato.trim() } : {}),
      ...(telefone.trim() ? { telefone: telefone.trim() } : {}),
      ...(email.trim() ? { email: email.trim() } : {}),
      ...(observacao.trim() ? { observacao: observacao.trim() } : {}),
      ...(fornecedor ? { ativo } : {}),
    };
    setErro(null);
    setEnviando(true);
    try {
      aoSalvar(fornecedor ? await servico.atualizarFornecedor(fornecedor.id, dados) : await servico.criarFornecedor(dados));
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <Janela titulo={fornecedor ? `Editar ${fornecedor.nome}` : 'Novo fornecedor'} aoFechar={aoFechar}>
      <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label="Fornecedor">
        <label>
          Nome
          <input value={nome} onChange={(e) => setNome(e.target.value)} maxLength={120} autoComplete="off" />
        </label>
        <label>
          CNPJ ou CPF
          <input value={documento} onChange={(e) => setDocumento(e.target.value)} maxLength={20} autoComplete="off" />
        </label>
        <label>
          Contato
          <input value={contato} onChange={(e) => setContato(e.target.value)} maxLength={120} autoComplete="off" />
        </label>
        <label>
          Telefone
          <input value={telefone} onChange={(e) => setTelefone(e.target.value)} maxLength={30} autoComplete="off" />
        </label>
        <label>
          E-mail
          <input type="email" value={email} onChange={(e) => setEmail(e.target.value)} maxLength={254} autoComplete="off" />
        </label>
        <label>
          Observação
          <input value={observacao} onChange={(e) => setObservacao(e.target.value)} maxLength={200} autoComplete="off" />
        </label>
        {fornecedor && (
          <label>
            <input type="checkbox" checked={ativo} onChange={(e) => setAtivo(e.target.checked)} /> Ativo (inativo não recebe novos pedidos)
          </label>
        )}
        {erro && (
          <p role="alert" className="estado estado--erro">
            ✖ {erro}
          </p>
        )}
        <div className="gestao__acoes">
          <button type="submit" disabled={enviando}>
            {enviando ? 'Salvando…' : 'Salvar fornecedor'}
          </button>
        </div>
      </form>
    </Janela>
  );
}
