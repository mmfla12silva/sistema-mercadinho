import {
  ErroApi,
  type ContaPagar,
  type DevolucaoFornecedor,
  type DocumentoCompra,
  type Fornecedor,
  type MotivoDevolucaoFornecedor,
  type NovaConferenciaDocumento,
  type NovaDevolucaoFornecedor,
  type NovoDocumentoCompra,
  type ParcelaDocumentoCompra,
  type PedidoCompra,
  type Produto,
  type ResumoDocumentoCompra,
  type ResumoPedidoCompra,
  type SaldoCreditoFornecedor,
  type StatusDocumentoCompra,
} from '@mercadinho/contracts';
import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { dividir, hojeIso, somarMeses, useChavePorConteudo } from '../financeiro/ContasReceber';
import { Janela } from '../layout/Janela';
import { AvisoListaParcial, useListaPaginada } from '../layout/listaPaginada';
import { formatarMoeda, lerValorEmCentavos, paraCentavos } from '../pdv/dinheiro';

export interface ServicoDocumentosCompra {
  documentos: (filtro?: { status?: StatusDocumentoCompra; comDivergencia?: boolean; limite?: number; deslocamento?: number }) => Promise<ResumoDocumentoCompra[]>;
  documento: (id: string) => Promise<DocumentoCompra>;
  registrarDocumento: (documento: NovoDocumentoCompra) => Promise<DocumentoCompra>;
  conferir: (id: string, conferencia: NovaConferenciaDocumento) => Promise<DocumentoCompra>;
  gerarObrigacao: (id: string, parcelas: ParcelaDocumentoCompra[], categoria?: string) => Promise<ContaPagar>;
  devolucoes: (filtro?: { documentoId?: string; fornecedorId?: string; limite?: number }) => Promise<DevolucaoFornecedor[]>;
  devolverAoFornecedor: (devolucao: NovaDevolucaoFornecedor) => Promise<DevolucaoFornecedor>;
  creditos: (fornecedorId: string) => Promise<SaldoCreditoFornecedor>;
  /** Apoio ao formulário: fornecedores, pedidos em aberto do fornecedor e busca de produtos. */
  fornecedores: () => Promise<Fornecedor[]>;
  pedidosEmAberto: (fornecedorId: string) => Promise<ResumoPedidoCompra[]>;
  pedido: (id: string) => Promise<PedidoCompra>;
  produtos: (q: string) => Promise<Produto[]>;
}

export interface PermissoesDocumentos {
  /** COMPRA_GERENCIAR: registrar documento. */
  registrar: boolean;
  /** ESTOQUE_MOVIMENTAR: conferir a entrega. */
  conferir: boolean;
  /** FINANCEIRO_GERENCIAR: gerar a obrigação. */
  obrigacao: boolean;
  /** COMPRA_GERENCIAR e ESTOQUE_MOVIMENTAR: devolver ao fornecedor. */
  devolver: boolean;
}

const mensagem = (e: unknown): string => (e instanceof ErroApi ? e.message : 'Não foi possível concluir. Confira a conexão e tente de novo.');
const reais = (v: number) => formatarMoeda(paraCentavos(v));
const dia = (iso?: string | null) => (iso ? iso.slice(0, 10).split('-').reverse().join('/') : '—');
const qtd = (n: number) => n.toLocaleString('pt-BR', { maximumFractionDigits: 3 });
const STATUS: Record<StatusDocumentoCompra, string> = { REGISTRADO: 'Aguardando conferência', CONFERIDO: 'Conferido' };
const MOTIVOS: Record<MotivoDevolucaoFornecedor, string> = {
  DEFEITO: 'Defeito',
  VALIDADE: 'Validade',
  AVARIA: 'Avaria',
  ENTREGA_ERRADA: 'Entrega errada',
  EXCESSO: 'Excesso',
  OUTRO: 'Outro',
};
const TIPOS_DIVERGENCIA: Record<string, string> = {
  QUANTIDADE_DOCUMENTO_PEDIDO: 'Quantidade do documento difere do pedido',
  CUSTO_DOCUMENTO_PEDIDO: 'Custo do documento difere do pedido',
  ITEM_FORA_DO_PEDIDO: 'Item fora do pedido',
  QUANTIDADE_ENTREGA_DOCUMENTO: 'Entrega difere do documento',
  TOTAL_DOCUMENTO: 'Total difere da soma dos itens',
};
/** Quantidade com até 3 casas, zero ou mais (a API valida a unidade inteira). */
function lerQtd(texto: string): number | null {
  const m = /^(\d{1,8})(?:[.,](\d{1,3}))?$/.exec(texto.trim());
  return m ? Number(`${m[1]}.${m[2] ?? '0'}`) : null;
}
function lerCusto(texto: string): number | null {
  const m = /^(\d{1,7})(?:[.,](\d{1,4}))?$/.exec(texto.trim());
  return m ? Number(`${m[1]}.${m[2] ?? '0'}`) : null;
}
const campo = (n: number) => String(n).replace('.', ',');

type Filtro = '' | StatusDocumentoCompra | 'DIVERGENCIA';

/**
 * Documentos de compra (COM-02): registro da nota, conferência da entrega (entrada no estoque), obrigação a pagar e
 * devolução ao fornecedor com crédito. A API é a autoridade: duplicidade, justificativas, soma das parcelas e
 * idempotência são validadas lá. Exige conexão.
 */
export function Documentos({ servico, permissoes }: { servico: ServicoDocumentosCompra; permissoes: PermissoesDocumentos }) {
  const [filtro, setFiltro] = useState<Filtro>('');
  const [ok, setOk] = useState<string | null>(null);
  const [aberto, setAberto] = useState<string | null>(null);
  const [novo, setNovo] = useState(false);

  const buscarPagina = useCallback(
    (limite: number, deslocamento: number) => servico.documentos({ ...(filtro === 'DIVERGENCIA' ? { comDivergencia: true } : filtro ? { status: filtro } : {}), limite, deslocamento }),
    [servico, filtro],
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
          <select value={filtro} onChange={(e) => setFiltro(e.target.value as Filtro)}>
            <option value="">Todos</option>
            <option value="REGISTRADO">Aguardando conferência</option>
            <option value="CONFERIDO">Conferidos</option>
            <option value="DIVERGENCIA">Com divergência</option>
          </select>
        </label>
        <button type="button" onClick={carregar}>
          Atualizar
        </button>
        {permissoes.registrar && (
          <button
            type="button"
            onClick={() => {
              setNovo(true);
              setOk(null);
            }}
          >
            Registrar documento
          </button>
        )}
      </div>
      {lista === null ? (
        <p>Carregando documentos…</p>
      ) : lista.length === 0 ? (
        <p>Nenhum documento encontrado.</p>
      ) : (
        <ul className="gestao__cartoes" aria-label="Lista de documentos">
          {lista.map((d) => (
            <li key={d.id}>
              <button
                type="button"
                className="gestao__cartao"
                onClick={() => {
                  setAberto(d.id);
                  setOk(null);
                }}
              >
                <strong>
                  Documento {d.numero}
                  {d.serie ? `/${d.serie}` : ''}
                </strong>
                <span className="gestao__sku">
                  {d.fornecedorNome} · emitido em {dia(d.emissao)}
                </span>
                <span className="gestao__preco">{reais(d.valorTotal)}</span>
                {d.divergencias > 0 && <span role="note">{d.divergencias} divergência(s)</span>}
                {d.contaPagarId && <span className="gestao__sku">Obrigação gerada</span>}
                <span className={d.status === 'CONFERIDO' ? 'gestao__etiqueta gestao__etiqueta--ok' : 'gestao__etiqueta'}>{STATUS[d.status]}</span>
              </button>
            </li>
          ))}
        </ul>
      )}
      <AvisoListaParcial pagina={pagina} nome="documentos" />
      {novo && (
        <FormDocumento
          servico={servico}
          aoFechar={() => setNovo(false)}
          aoSalvar={(d) => {
            setNovo(false);
            setOk(`Documento ${d.numero} registrado. Falta conferir a entrega.`);
            carregar();
          }}
        />
      )}
      {aberto && (
        <DetalheDocumento
          key={aberto}
          servico={servico}
          documentoId={aberto}
          permissoes={permissoes}
          aoFechar={() => setAberto(null)}
          aoMudar={(t) => {
            setOk(t);
            carregar();
          }}
        />
      )}
    </>
  );
}

// ---------- registro ----------

interface LinhaDoc {
  produtoId: string;
  sku: string;
  descricao: string;
  qtd: string;
  custo: string;
}

function FormDocumento({ servico, aoFechar, aoSalvar }: { servico: ServicoDocumentosCompra; aoFechar: () => void; aoSalvar: (d: DocumentoCompra) => void }) {
  const [fornecedores, setFornecedores] = useState<Fornecedor[]>([]);
  const [fornecedorId, setFornecedorId] = useState('');
  const [pedidos, setPedidos] = useState<ResumoPedidoCompra[]>([]);
  const [pedidoId, setPedidoId] = useState('');
  const [numero, setNumero] = useState('');
  const [serie, setSerie] = useState('');
  const [chave, setChave] = useState('');
  const [emissao, setEmissao] = useState(hojeIso());
  const [total, setTotal] = useState('');
  const [obs, setObs] = useState('');
  const [linhas, setLinhas] = useState<LinhaDoc[]>([]);
  const [busca, setBusca] = useState('');
  const [achados, setAchados] = useState<Produto[]>([]);
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);

  useEffect(() => {
    servico.fornecedores().then((f) => setFornecedores(f.filter((x) => x.ativo)), (e) => setErro(mensagem(e)));
  }, [servico]);
  useEffect(() => {
    setPedidoId('');
    if (!fornecedorId) return setPedidos([]);
    servico.pedidosEmAberto(fornecedorId).then(setPedidos, () => setPedidos([]));
  }, [servico, fornecedorId]);

  async function usarPedido(id: string) {
    setPedidoId(id);
    if (!id) return;
    try {
      const p = await servico.pedido(id);
      setLinhas(p.itens.filter((i) => i.quantidadePendente > 0).map((i) => ({ produtoId: i.produtoId, sku: i.sku, descricao: i.descricao, qtd: campo(i.quantidadePendente), custo: campo(i.custoUnitario) })));
      setErro(null);
    } catch (e) {
      setErro(mensagem(e));
    }
  }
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
    if (linhas.some((l) => l.produtoId === p.id)) return setErro(`${p.descricao} já está no documento.`);
    setLinhas((l) => [...l, { produtoId: p.id, sku: p.sku, descricao: p.descricao, qtd: '', custo: '' }]);
    setAchados([]);
    setBusca('');
    setErro(null);
  }
  const muda = (i: number, c: 'qtd' | 'custo', v: string) => setLinhas((l) => l.map((x, k) => (k === i ? { ...x, [c]: v } : x)));
  const somaItens = linhas.reduce((s, l) => {
    const q = lerQtd(l.qtd);
    const c = lerCusto(l.custo);
    return q !== null && c !== null ? s + Math.round(q * c * 100) : s;
  }, 0);

  async function enviar(e: FormEvent) {
    e.preventDefault();
    if (!fornecedorId) return setErro('Escolha o fornecedor.');
    if (!numero.trim()) return setErro('Informe o número do documento.');
    if (chave.trim() && !/^\d{44}$/.test(chave.trim())) return setErro('A chave de acesso tem 44 dígitos.');
    if (linhas.length === 0) return setErro('Adicione ao menos um item.');
    const itens = [];
    for (const l of linhas) {
      const q = lerQtd(l.qtd);
      const c = lerCusto(l.custo);
      if (q === null || q <= 0) return setErro(`Quantidade inválida em ${l.descricao}.`);
      if (c === null) return setErro(`Custo inválido em ${l.descricao} (ex.: 12,50).`);
      itens.push({ produtoId: l.produtoId, quantidade: q, custoUnitario: c });
    }
    const totalCentavos = total.trim() ? lerValorEmCentavos(total) : somaItens;
    if (totalCentavos === null || totalCentavos <= 0) return setErro('Valor total inválido (ex.: 350,00).');
    setErro(null);
    setEnviando(true);
    try {
      aoSalvar(
        await servico.registrarDocumento({
          fornecedorId,
          numero: numero.trim(),
          ...(serie.trim() ? { serie: serie.trim() } : {}),
          ...(chave.trim() ? { chaveAcesso: chave.trim() } : {}),
          emissao,
          valorTotal: totalCentavos / 100,
          ...(pedidoId ? { pedidoId } : {}),
          ...(obs.trim() ? { observacao: obs.trim() } : {}),
          itens,
        }),
      );
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <Janela titulo="Registrar documento de compra" aoFechar={aoFechar}>
      <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label="Documento de compra">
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
        {pedidos.length > 0 && (
          <label>
            Pedido de origem
            <select value={pedidoId} onChange={(e) => void usarPedido(e.target.value)}>
              <option value="">Sem pedido</option>
              {pedidos.map((p) => (
                <option key={p.id} value={p.id}>
                  Pedido {p.numero} ({reais(p.valorTotal)})
                </option>
              ))}
            </select>
          </label>
        )}
        <label>
          Número
          <input value={numero} onChange={(e) => setNumero(e.target.value)} maxLength={20} autoComplete="off" />
        </label>
        <label>
          Série
          <input value={serie} onChange={(e) => setSerie(e.target.value)} maxLength={5} autoComplete="off" />
        </label>
        <label>
          Chave de acesso (44 dígitos)
          <input value={chave} onChange={(e) => setChave(e.target.value)} inputMode="numeric" maxLength={44} autoComplete="off" />
        </label>
        <label>
          Emissão
          <input type="date" value={emissao} max={hojeIso()} onChange={(e) => setEmissao(e.target.value)} />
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
              {l.descricao} ({l.sku})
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
        <p data-testid="soma-itens">
          Soma dos itens: <strong>{formatarMoeda(somaItens)}</strong>
        </p>
        <label>
          Total do documento (R$)
          <input inputMode="decimal" value={total} placeholder={somaItens ? campo(somaItens / 100) : ''} onChange={(e) => setTotal(e.target.value)} autoComplete="off" />
        </label>
        <p className="gestao__dica">Em branco, vale a soma dos itens. Total diferente (frete, ajustes) será justificado na conferência.</p>
        {erro && (
          <p role="alert" className="estado estado--erro">
            ✖ {erro}
          </p>
        )}
        <div className="gestao__acoes">
          <button type="submit" disabled={enviando}>
            {enviando ? 'Registrando…' : 'Registrar documento'}
          </button>
        </div>
      </form>
    </Janela>
  );
}

// ---------- detalhe ----------

function DetalheDocumento({
  servico,
  documentoId,
  permissoes,
  aoFechar,
  aoMudar,
}: {
  servico: ServicoDocumentosCompra;
  documentoId: string;
  permissoes: PermissoesDocumentos;
  aoFechar: () => void;
  aoMudar: (texto: string) => void;
}) {
  const [doc, setDoc] = useState<DocumentoCompra | null>(null);
  const [devolucoes, setDevolucoes] = useState<DevolucaoFornecedor[]>([]);
  const [erro, setErro] = useState<string | null>(null);
  const [ok, setOk] = useState<string | null>(null);
  const [acao, setAcao] = useState<'conferir' | 'obrigacao' | 'devolver' | null>(null);

  const recarregar = useCallback(() => {
    servico.documento(documentoId).then(setDoc, (e) => setErro(mensagem(e)));
    servico.devolucoes({ documentoId }).then(setDevolucoes, () => setDevolucoes([]));
  }, [servico, documentoId]);
  useEffect(recarregar, [recarregar]);

  const depois = (texto: string) => {
    setOk(texto);
    setErro(null);
    setAcao(null);
    recarregar();
    aoMudar(texto);
  };
  const alterna = (a: 'conferir' | 'obrigacao' | 'devolver') => setAcao(acao === a ? null : a);

  return (
    <Janela titulo={doc ? `Documento ${doc.numero}` : 'Documento'} aoFechar={aoFechar}>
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
      {!doc ? (
        !erro && <p>Carregando documento…</p>
      ) : (
        <>
          <p>
            <strong>{doc.fornecedorNome}</strong> · {STATUS[doc.status]}
          </p>
          <p className="gestao__sku">
            Emitido em {dia(doc.emissao)} · total {reais(doc.valorTotal)} (itens {reais(doc.valorItens)})
            {doc.chaveAcesso ? ` · chave ${doc.chaveAcesso}` : ''}
            {doc.contaPagarId ? ' · obrigação gerada em A pagar' : ''}
          </p>

          <h3>Itens</h3>
          <ul className="gestao__cartoes" aria-label="Itens do documento">
            {doc.itens.map((i) => (
              <li key={i.id} className="gestao__cartao">
                <strong>{i.descricao}</strong>
                <span className="gestao__sku">
                  {i.sku} · custo {reais(i.custoUnitario)}
                </span>
                <span>
                  Documento {qtd(i.quantidade)}
                  {i.quantidadeEntregue != null ? ` · entregue ${qtd(i.quantidadeEntregue)}` : ''}
                  {i.quantidadeDevolvida > 0 ? ` · devolvido ${qtd(i.quantidadeDevolvida)}` : ''}
                </span>
              </li>
            ))}
          </ul>

          {doc.divergencias.length > 0 && (
            <>
              <h3>Divergências</h3>
              <ul className="gestao__cartoes" aria-label="Divergências">
                {doc.divergencias.map((d) => (
                  <li key={d.id} className="gestao__cartao">
                    <strong>{TIPOS_DIVERGENCIA[d.tipo] ?? d.tipo}</strong>
                    {d.esperado != null && d.encontrado != null && (
                      <span>
                        Esperado {qtd(d.esperado)} · encontrado {qtd(d.encontrado)}
                      </span>
                    )}
                    <span>Justificativa: {d.justificativa}</span>
                  </li>
                ))}
              </ul>
            </>
          )}

          {devolucoes.length > 0 && (
            <>
              <h3>Devoluções ao fornecedor</h3>
              <ul className="gestao__cartoes" aria-label="Devoluções">
                {devolucoes.map((d) => (
                  <li key={d.id} className="gestao__cartao">
                    <strong>
                      {reais(d.valorTotal)} · {MOTIVOS[d.motivo]}
                    </strong>
                    <span className="gestao__sku">{new Date(d.criadoEm).toLocaleString('pt-BR', { dateStyle: 'short', timeStyle: 'short' })}</span>
                    {d.observacao && <span>{d.observacao}</span>}
                  </li>
                ))}
              </ul>
            </>
          )}

          <div className="gestao__acoes">
            {doc.status === 'REGISTRADO' && permissoes.conferir && (
              <button type="button" onClick={() => alterna('conferir')}>
                {acao === 'conferir' ? 'Cancelar conferência' : 'Conferir entrega'}
              </button>
            )}
            {doc.status === 'CONFERIDO' && !doc.contaPagarId && permissoes.obrigacao && (
              <button type="button" onClick={() => alterna('obrigacao')}>
                {acao === 'obrigacao' ? 'Cancelar obrigação' : 'Gerar obrigação a pagar'}
              </button>
            )}
            {doc.status === 'CONFERIDO' && permissoes.devolver && (
              <button type="button" onClick={() => alterna('devolver')}>
                {acao === 'devolver' ? 'Cancelar devolução' : 'Devolver ao fornecedor'}
              </button>
            )}
          </div>
          {acao === 'conferir' && <FormConferencia servico={servico} doc={doc} aoConferir={depois} />}
          {acao === 'obrigacao' && <FormObrigacao servico={servico} doc={doc} aoGerar={depois} />}
          {acao === 'devolver' && <FormDevolucao servico={servico} doc={doc} aoDevolver={depois} />}
        </>
      )}
    </Janela>
  );
}

function FormConferencia({ servico, doc, aoConferir }: { servico: ServicoDocumentosCompra; doc: DocumentoCompra; aoConferir: (t: string) => void }) {
  const [linhas, setLinhas] = useState(() => doc.itens.map((i) => ({ id: i.id, descricao: i.descricao, doc: i.quantidade, entregue: campo(i.quantidade), lote: '', validade: '', justificativa: '' })));
  const [obs, setObs] = useState('');
  const [justTotal, setJustTotal] = useState('');
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);
  const totalDiverge = paraCentavos(doc.valorTotal) !== paraCentavos(doc.valorItens);
  const muda = (i: number, c: 'entregue' | 'lote' | 'validade' | 'justificativa', v: string) => setLinhas((l) => l.map((x, k) => (k === i ? { ...x, [c]: v } : x)));

  async function enviar(e: FormEvent) {
    e.preventDefault();
    const itens: NovaConferenciaDocumento['itens'] = [];
    for (const l of linhas) {
      const q = lerQtd(l.entregue);
      if (q === null) return setErro(`Quantidade entregue inválida em ${l.descricao} (use 0 se não chegou).`);
      if (q !== l.doc && l.justificativa.trim().length < 3) return setErro(`Justifique a diferença de ${l.descricao}: documento ${qtd(l.doc)}, entregue ${qtd(q)}.`);
      itens.push({
        documentoItemId: l.id,
        quantidadeEntregue: q,
        ...(l.lote.trim() ? { lote: l.lote.trim() } : {}),
        ...(l.validade ? { validade: l.validade } : {}),
        ...(l.justificativa.trim() ? { justificativa: l.justificativa.trim() } : {}),
      });
    }
    if (totalDiverge && justTotal.trim().length < 3) return setErro('O total do documento difere da soma dos itens: justifique (frete, desconto ou ajuste).');
    setErro(null);
    setEnviando(true);
    try {
      await servico.conferir(doc.id, {
        ...(obs.trim() ? { observacao: obs.trim() } : {}),
        ...(totalDiverge ? { justificativaTotal: justTotal.trim() } : {}),
        itens,
      });
      aoConferir(`Documento ${doc.numero} conferido: a entrega entrou no estoque.`);
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label="Conferir entrega">
      <p className="gestao__dica">Informe o que de fato chegou (0 se não chegou). A entrada no estoque é lançada uma única vez. Diferenças pedem justificativa.</p>
      {linhas.map((l, i) => (
        <fieldset key={l.id}>
          <legend>
            {l.descricao} (documento {qtd(l.doc)})
          </legend>
          <label>
            Entregue de {l.descricao}
            <input inputMode="decimal" value={l.entregue} onChange={(e) => muda(i, 'entregue', e.target.value)} autoComplete="off" />
          </label>
          <label>
            Lote de {l.descricao}
            <input value={l.lote} onChange={(e) => muda(i, 'lote', e.target.value)} maxLength={40} autoComplete="off" />
          </label>
          <label>
            Validade de {l.descricao}
            <input type="date" value={l.validade} onChange={(e) => muda(i, 'validade', e.target.value)} />
          </label>
          <label>
            Justificativa de {l.descricao}
            <input value={l.justificativa} onChange={(e) => muda(i, 'justificativa', e.target.value)} maxLength={200} autoComplete="off" />
          </label>
        </fieldset>
      ))}
      {totalDiverge && (
        <label>
          Justificativa do total ({reais(doc.valorTotal)} contra itens {reais(doc.valorItens)})
          <input value={justTotal} onChange={(e) => setJustTotal(e.target.value)} maxLength={200} autoComplete="off" />
        </label>
      )}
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
          {enviando ? 'Conferindo…' : 'Confirmar conferência'}
        </button>
      </div>
    </form>
  );
}

function FormObrigacao({ servico, doc, aoGerar }: { servico: ServicoDocumentosCompra; doc: DocumentoCompra; aoGerar: (t: string) => void }) {
  const [parcelas, setParcelas] = useState('1');
  const [primeiro, setPrimeiro] = useState(somarMeses(hojeIso(), 1));
  const [categoria, setCategoria] = useState('Mercadorias');
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);

  async function enviar(e: FormEvent) {
    e.preventDefault();
    const n = Number(parcelas);
    if (!Number.isInteger(n) || n < 1 || n > 24) return setErro('O número de parcelas deve ser de 1 a 24.');
    if (!primeiro) return setErro('Informe o primeiro vencimento.');
    const total = paraCentavos(doc.valorTotal);
    if (total < n) return setErro('O valor é pequeno demais para esse número de parcelas.');
    const lista = dividir(total, n).map((v, i) => ({ vencimento: somarMeses(primeiro, i), valor: v / 100 }));
    setErro(null);
    setEnviando(true);
    try {
      const conta = await servico.gerarObrigacao(doc.id, lista, categoria.trim() || undefined);
      aoGerar(`Obrigação ${conta.numero} gerada: ${reais(conta.valorTotal)} em ${conta.parcelas.length} parcela(s). Ela já aparece em A pagar.`);
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label="Gerar obrigação">
      <p>
        Total a pagar: <strong>{reais(doc.valorTotal)}</strong>. As parcelas somam o total do documento e vencem a cada mês.
      </p>
      <label>
        Parcelas
        <input inputMode="numeric" value={parcelas} onChange={(e) => setParcelas(e.target.value)} autoComplete="off" />
      </label>
      <label>
        Primeiro vencimento
        <input type="date" value={primeiro} onChange={(e) => setPrimeiro(e.target.value)} />
      </label>
      <label>
        Categoria
        <input value={categoria} onChange={(e) => setCategoria(e.target.value)} maxLength={60} autoComplete="off" />
      </label>
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      <div className="gestao__acoes">
        <button type="submit" disabled={enviando}>
          {enviando ? 'Gerando…' : 'Gerar obrigação'}
        </button>
      </div>
    </form>
  );
}

function FormDevolucao({ servico, doc, aoDevolver }: { servico: ServicoDocumentosCompra; doc: DocumentoCompra; aoDevolver: (t: string) => void }) {
  const [linhas, setLinhas] = useState(() =>
    doc.itens.map((i) => ({ id: i.id, descricao: i.descricao, maximo: Math.max(0, Math.round(((i.quantidadeEntregue ?? i.quantidade) - i.quantidadeDevolvida) * 1000) / 1000), qtd: '' })),
  );
  const [motivo, setMotivo] = useState<MotivoDevolucaoFornecedor>('DEFEITO');
  const [obs, setObs] = useState('');
  const [erro, setErro] = useState<string | null>(null);
  const [enviando, setEnviando] = useState(false);
  const chavePara = useChavePorConteudo();
  const muda = (i: number, v: string) => setLinhas((l) => l.map((x, k) => (k === i ? { ...x, qtd: v } : x)));

  async function enviar(e: FormEvent) {
    e.preventDefault();
    const itens = [];
    for (const l of linhas) {
      if (!l.qtd.trim()) continue;
      const q = lerQtd(l.qtd);
      if (q === null || q <= 0) return setErro(`Quantidade inválida em ${l.descricao}.`);
      if (q > l.maximo) return setErro(`${l.descricao}: só é possível devolver até ${qtd(l.maximo)}.`);
      itens.push({ documentoItemId: l.id, quantidade: q });
    }
    if (itens.length === 0) return setErro('Informe a quantidade a devolver de ao menos um item.');
    setErro(null);
    setEnviando(true);
    try {
      const d = await servico.devolverAoFornecedor({
        chaveOperacao: chavePara(JSON.stringify([doc.id, motivo, obs.trim(), itens])),
        documentoId: doc.id,
        motivo,
        ...(obs.trim() ? { observacao: obs.trim() } : {}),
        itens,
      });
      aoDevolver(`Devolução de ${reais(d.valorTotal)} registrada: o estoque foi baixado e o crédito lançado com o fornecedor.`);
    } catch (falha) {
      setErro(mensagem(falha));
    } finally {
      setEnviando(false);
    }
  }

  return (
    <form className="gestao__form" onSubmit={(e) => void enviar(e)} aria-label="Devolver ao fornecedor">
      <p className="gestao__dica">Deixe em branco o item que não volta. A devolução baixa o estoque e gera crédito com o fornecedor.</p>
      {linhas.map((l, i) => (
        <label key={l.id}>
          Devolver de {l.descricao} (até {qtd(l.maximo)})
          <input inputMode="decimal" value={l.qtd} onChange={(e) => muda(i, e.target.value)} disabled={l.maximo <= 0} autoComplete="off" />
        </label>
      ))}
      <label>
        Motivo
        <select value={motivo} onChange={(e) => setMotivo(e.target.value as MotivoDevolucaoFornecedor)}>
          {(Object.keys(MOTIVOS) as MotivoDevolucaoFornecedor[]).map((m) => (
            <option key={m} value={m}>
              {MOTIVOS[m]}
            </option>
          ))}
        </select>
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
          {enviando ? 'Devolvendo…' : 'Confirmar devolução'}
        </button>
      </div>
    </form>
  );
}

/** Saldo de crédito do fornecedor e seus lançamentos (devoluções). */
export function CreditoFornecedor({ servico, fornecedorId, aoFechar }: { servico: Pick<ServicoDocumentosCompra, 'creditos'>; fornecedorId: string; aoFechar: () => void }) {
  const [saldo, setSaldo] = useState<SaldoCreditoFornecedor | null>(null);
  const [erro, setErro] = useState<string | null>(null);
  useEffect(() => {
    servico.creditos(fornecedorId).then(setSaldo, (e) => setErro(mensagem(e)));
  }, [servico, fornecedorId]);
  return (
    <Janela titulo={saldo ? `Crédito de ${saldo.fornecedorNome}` : 'Crédito do fornecedor'} aoFechar={aoFechar}>
      {erro && (
        <p role="alert" className="estado estado--erro">
          ✖ {erro}
        </p>
      )}
      {saldo && (
        <>
          <p>
            Saldo de crédito: <strong>{reais(saldo.saldo)}</strong>
          </p>
          {saldo.lancamentos.length === 0 ? (
            <p>Nenhum lançamento de crédito.</p>
          ) : (
            <ul className="gestao__cartoes" aria-label="Lançamentos de crédito">
              {saldo.lancamentos.map((l) => (
                <li key={l.id} className="gestao__cartao">
                  <strong>{reais(l.valor)}</strong>
                  <span className="gestao__sku">{new Date(l.criadoEm).toLocaleString('pt-BR', { dateStyle: 'short', timeStyle: 'short' })}</span>
                </li>
              ))}
            </ul>
          )}
        </>
      )}
    </Janela>
  );
}
