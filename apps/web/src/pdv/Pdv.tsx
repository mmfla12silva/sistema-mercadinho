import {
  ErroApi,
  type Cliente,
  type ComprovanteDados,
  type NovaVenda,
  type NovoPagamentoVenda,
  type Produto,
  type Promocao,
  type ResultadoPeriferico,
  type SituacaoFiadoCliente,
  type SaldoEstoque,
  type TurnoCaixa,
  type VendaRegistrada,
  type clienteBalanca,
  type clienteCatalogo,
} from '@mercadinho/contracts';
import { useReservaBarraFixa } from '../layout/reservaBarraFixa';
import { useEffect, useMemo, useReducer, useRef, useState, type KeyboardEvent } from 'react';
import {
  carrinhoVazio,
  type Carrinho,
  passoQuantidade,
  pareceCodigoDeBarras,
  reduzirCarrinho,
  resumoCarrinho,
  separarEntrada,
  totalItem,
} from './carrinho';
import { comprovanteDaVenda, pedeGaveta } from './comprovante';
import { indexarPromocoes, precificarCarrinho } from './precificacao';
import { montarVenda, novaChaveOperacao, validarPagamento } from './venda';
import { useJanelaModal } from '../layout/useJanelaModal';
import {
  MILESIMOS,
  QUANTIDADE_MAXIMA_MILESIMOS,
  centavosParaCampo,
  formatarMoeda,
  formatarQuantidade,
  lerQuantidade,
  unidadeInteira,
} from './dinheiro';

export type CatalogoPdv = Pick<ReturnType<typeof clienteCatalogo>, 'porCodigo' | 'buscar'>;

/** Leitura de etiqueta de balança na API (CAT-02). */
export type BalancaPdv = Pick<ReturnType<typeof clienteBalanca>, 'interpretarEtiqueta'>;

/** Vendas na API (PDV-02): finalizar é idempotente pela `chaveOperacao`; as consultas servem à conciliação e à reimpressão. */
export interface ServicoVendasPdv {
  finalizar: (venda: NovaVenda) => Promise<VendaRegistrada>;
  localizarPorReferencia: (referencia: string) => Promise<VendaRegistrada | null>;
  /** Última venda do turno (maior número), para reimprimir depois de reiniciar o terminal. */
  ultimaDoTurno: (turnoId: string) => Promise<VendaRegistrada | null>;
}

/**
 * Contingência do caixa (PDV-04). `motivoBloqueio` nulo significa que a política da loja, o terminal e o turno
 * permitem concluir venda avulsa sem rede: ela é guardada no aparelho e enviada ao reconectar, com a mesma chave.
 */
export interface ContingenciaPdv {
  motivoBloqueio: string | null;
  /** Cartão e Pix só com a referência já confirmada, e só se a política da loja permitir. */
  aceitaCartaoPix: boolean;
  versaoPolitica: number;
  /** Texto curto de situação (pendências, conflitos) para o cabeçalho; vazio quando não há nada a mostrar. */
  situacao: string;
  guardar: (venda: NovaVenda, info: { totalCentavos: number; resumo: string; meios: string[]; terminal: string; versaoPolitica: number }) => Promise<{ numeroLocal: number }>;
}

/**
 * Clientes na API (CLI-01): buscar e consultar o saldo de fiado. Só funcionam com a rede; sem ela o PDV não identifica
 * cliente nem vende a prazo, porque o saldo não pode ser verificado. A API revalida tudo na finalização.
 */
export interface ServicoClientesPdv {
  buscar: (q: string) => Promise<Cliente[]>;
  fiado: (clienteId: string) => Promise<SituacaoFiadoCliente>;
}

/** Impressora do caixa (Desktop). Imprimir nunca chama a API de venda. */
export interface ImpressaoPdv {
  imprimir: (dados: ComprovanteDados, opcoes: { reimpressao: boolean; abrirGaveta: boolean }) => Promise<ResultadoPeriferico>;
}

export interface PdvProps {
  /** Saldo dos produtos dos cartões de toque; sem ela (ou sem rede) os cartões não mostram estoque. */
  saldos?: (produtoIds: string[]) => Promise<SaldoEstoque[]>;
  /** Com ela e a API online, código de 13 dígitos é interpretado como etiqueta de balança antes da busca comum. */
  balanca?: BalancaPdv;
  /** Com `vendas` e turno aberto, o PDV conclui a venda na API (DESK-02); sem elas, só monta o carrinho (PDV-01). */
  vendas?: ServicoVendasPdv;
  /** Com ela, o pagamento permite identificar o cliente e vender a prazo (fiado), só com a rede. */
  clientes?: ServicoClientesPdv;
  impressao?: ImpressaoPdv;
  /** Lê o peso da balança do terminal (Desktop), em kg. */
  pesar?: () => Promise<ResultadoPeriferico<number>>;
  aoFecharTurno?: () => void;
  /** Motivo para não fechar o turno agora (ex.: vendas de contingência por enviar); mostrado no lugar de fechar. */
  bloqueioFechamento?: string | null;
  contingencia?: ContingenciaPdv;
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
  /**
   * Promoções da loja (CAT-03). Com a lista carregada, o PDV mostra o preço promocional e envia o desconto exibido como
   * esperado; a API reconfere. Sem ela, a API aplica as vigentes ao receber a venda. `aoDesatualizar` é chamado quando a
   * API recusa a venda por PROMOCAO_ALTERADA, para recarregar a lista. `atualizadoEm` só aparece quando a lista veio do aparelho.
   */
  promocoes?: { lista: Promocao[]; aoDesatualizar?: () => void; atualizadoEmLocal?: string };
}

type Aviso = { nivel: 'info' | 'erro'; texto: string };
type Painel = 'venda' | 'pagamento' | 'recebimento' | 'comprovante' | 'limpar';

/** Tentativa de venda em andamento. `incerta`: a API pode ter registrado a venda sem o PDV saber (rede, timeout). */
interface Tentativa {
  chave: string;
  forma: FormaEscolhida;
  /** Nulo na venda toda a prazo (fiado). */
  pagamento: NovoPagamentoVenda | null;
  incerta: boolean;
  /** Cliente identificado e fiado, fixos na tentativa para o reenvio levar o mesmo conteúdo. */
  cliente?: { clienteId: string; nome: string; fiado?: { valor: number; prazoDias: 15 | 30 } };
}

interface Concluida {
  venda: VendaRegistrada;
  /** 'imprimindo', 'ok' ou a mensagem de falha da impressão. A venda já está registrada em qualquer caso. */
  impressao: 'imprimindo' | 'ok' | 'indisponivel' | { falha: string };
}

interface Guardada {
  numeroLocal: number;
  totalCentavos: number;
  trocoCentavos: number;
}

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
type FormaEscolhida = FormaId | 'FIADO';

/**
 * PDV-01: carrinho operado só pelo teclado e pelo leitor (que "digita" o código e tecla Enter).
 * Atalhos: Enter busca/adiciona, ↑/↓ escolhem a linha, F4 edita a quantidade, +/− ajustam, Delete remove,
 * F2 abre o pagamento, F8 limpa o carrinho e Esc cancela. Código desconhecido nunca mexe no carrinho.
 */
function SaldoDoCartao({ saldo, unidade }: { saldo: SaldoEstoque; unidade: string }) {
  const quantos = `${saldo.quantidade.toLocaleString('pt-BR', { maximumFractionDigits: 3 })} ${unidade}`;
  if (saldo.quantidade <= 0) return <span className="pdv__saldo pdv__saldo--erro">✖ Sem estoque</span>;
  if (saldo.quantidade < saldo.estoqueMinimo) return <span className="pdv__saldo pdv__saldo--alerta">⚠ Estoque baixo: {quantos}</span>;
  return <span className="pdv__saldo">Estoque: {quantos}</span>;
}

export function Pdv({ saldos, balanca, clientes, catalogo, loja, operador, turno, online = true, rascunho, catalogoLocalEm, promocoes, vendas, impressao, pesar, aoFecharTurno, bloqueioFechamento, contingencia }: PdvProps) {
  const [carrinho, despachar] = useReducer(reduzirCarrinho, rascunho?.inicial ?? carrinhoVazio);
  const [texto, setTexto] = useState('');
  const [aviso, setAviso] = useState<Aviso | null>(null);
  const [opcoes, setOpcoes] = useState<Opcoes | null>(null);
  const [selecionado, setSelecionado] = useState(0);
  const [editando, setEditando] = useState<string | null>(null);
  const [painel, setPainel] = useState<Painel>('venda');
  const [forma, setForma] = useState<FormaEscolhida>('DINHEIRO');
  const [cliente, setCliente] = useState<Cliente | null>(null);
  const [saldoCliente, setSaldoCliente] = useState<SituacaoFiadoCliente | null>(null);
  const [consultaCliente, setConsultaCliente] = useState('');
  const [achados, setAchados] = useState<Cliente[] | null>(null);
  const [avisoCliente, setAvisoCliente] = useState<string | null>(null);
  const [prazoFiado, setPrazoFiado] = useState<15 | 30>(15);
  const [pagamentoPronto, setPagamentoPronto] = useState<FormaId | null>(null);
  const [buscando, setBuscando] = useState(0);
  const [recebido, setRecebido] = useState('');
  const [referencia, setReferencia] = useState('');
  const [enviando, setEnviando] = useState(false);
  const [erroVenda, setErroVenda] = useState<string | null>(null);
  /** Recusa de uma forma de pagamento já na escolha (ex.: cartão sem rede quando a loja só aceita dinheiro). */
  const [avisoForma, setAvisoForma] = useState<string | null>(null);
  const [concluida, setConcluida] = useState<Concluida | null>(null);
  const [guardada, setGuardada] = useState<Guardada | null>(null);
  const tentativa = useRef<Tentativa | null>(null);
  const clienteDaVenda = useRef<string | undefined>(undefined);
  const ultimaVenda = useRef<VendaRegistrada | null>(null);
  const campoRecebimento = useRef<HTMLInputElement>(null);

  const busca = useRef<HTMLInputElement>(null);
  const [barraTotal, setBarraTotal] = useState<HTMLElement | null>(null);
  const edicao = useRef<HTMLInputElement>(null);
  const painelPagamento = useRef<HTMLDivElement>(null);
  const textoAtual = useRef(texto);
  textoAtual.current = texto;
  const carrinhoAtual = useRef(carrinho);
  carrinhoAtual.current = carrinho;
  // Leituras em sequência (leitor rápido) são atendidas na ordem, sem travar a digitação.
  const fila = useRef<Promise<void>>(Promise.resolve());

  // Promoções: o preço mostrado é o de tabela menos as regras vigentes no instante; o instante avança a cada 30 s
  // para uma promoção que começa ou termina com o carrinho aberto. A API reconfere ao receber a venda.
  const [instante, setInstante] = useState(() => new Date());
  // A barra de total é fixa em tela estreita: reserva a altura dela no fim da página (último item do carrinho visível).
  useReservaBarraFixa(barraTotal, '.pdv', '--pdv-total-h');
  useEffect(() => {
    if (!promocoes) return;
    const id = setInterval(() => setInstante(new Date()), 30_000);
    return () => clearInterval(id);
  }, [promocoes]);
  const indicePromocoes = useMemo(() => (promocoes ? indexarPromocoes(promocoes.lista) : undefined), [promocoes]);
  const precificado = useMemo(() => precificarCarrinho(carrinho, indicePromocoes, instante), [carrinho, indicePromocoes, instante]);
  const precificadoAtual = useRef(precificado);
  precificadoAtual.current = precificado;
  const total = precificado.totalCentavos;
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
    else if (painel === 'recebimento') campoRecebimento.current?.select();
    else painelPagamento.current?.focus();
  }, [painel]);
  useJanelaModal(painelPagamento, painel !== 'venda');

  // Qualquer mudança no carrinho invalida a forma de pagamento já escolhida.
  function alterar(acao: Parameters<typeof despachar>[0]) {
    despachar(acao);
    setPagamentoPronto(null);
  }

  /** Venda com retorno incerto: o carrinho fica como está até a API confirmar ou recusar (sem risco de vender duas vezes). */
  function travado(): boolean {
    if (!tentativa.current?.incerta) return false;
    setAviso({ nivel: 'erro', texto: 'Há uma venda sem confirmação. Tecle F2 e reenvie para conferir antes de mexer no carrinho.' });
    return true;
  }

  // Produtos de toque (modelo 2 do PDV): os ativos do catálogo, só de unidade contável (peso entra pela balança ou pelo código).
  const [rapidos, setRapidos] = useState<Produto[]>([]);
  useEffect(() => {
    let vivo = true;
    Promise.resolve(catalogo.buscar({ limite: 24 })).then(
      (lista) => vivo && setRapidos((lista ?? []).filter((p) => p.ativo && !p.pesavel && unidadeInteira(p.unidade))),
      () => vivo && setRapidos([]),
    );
    return () => {
      vivo = false;
    };
  }, [catalogo, online]);

  // Saldo dos cartões: só com rede (o guardado estaria velho) e relido ao voltar de uma venda. É informação; não barra a venda.
  const [estoque, setEstoque] = useState<Map<string, SaldoEstoque>>(new Map());
  const naVenda = painel === 'venda';
  useEffect(() => {
    if (!saldos || !online) return setEstoque(new Map());
    if (!naVenda || rapidos.length === 0) return;
    let vivo = true;
    saldos(rapidos.map((p) => p.id)).then(
      (lista) => vivo && setEstoque(new Map(lista.map((s) => [s.produtoId, s]))),
      () => vivo && setEstoque(new Map()),
    );
    return () => {
      vivo = false;
    };
  }, [saldos, online, naVenda, rapidos]);

  function adicionar(produto: Produto, quantidade: string | null) {
    if (travado()) return;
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
      if (balanca && online && !quantidade && /^\d{13}$/.test(termo)) {
        try {
          const leitura = await balanca.interpretarEtiqueta(termo);
          adicionar(leitura.produto, leitura.quantidade.toFixed(3));
          if (!leitura.saldoSuficiente) {
            setAviso({
              nivel: 'info',
              texto: `Saldo registrado de ${leitura.produto.descricao} (${formatarQuantidade(Math.round(leitura.saldo * MILESIMOS), leitura.produto.unidade)} ${leitura.produto.unidade}) é menor que a etiqueta; a API confere ao finalizar.`,
            });
          }
          return;
        } catch (e) {
          // Código que não é de etiqueta segue como código de barras comum; erro da etiqueta é explicado ao operador.
          if (!(e instanceof ErroApi && e.status === 404 && e.codigo === 'ETIQUETA_NAO_RECONHECIDA')) {
            if (e instanceof ErroApi && (e.status === 400 || e.status === 404)) {
              setAviso({ nivel: 'erro', texto: `Etiqueta ${termo}: ${e.message} O carrinho foi mantido.` });
              if (textoAtual.current === '') setTexto(entrada);
              return;
            }
            throw e;
          }
        }
      }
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
    if (!itemSelecionado || travado()) return;
    const nova = itemSelecionado.quantidadeMilesimos + delta * passoQuantidade(itemSelecionado.unidade);
    if (nova <= 0) {
      setAviso({ nivel: 'info', texto: 'A quantidade mínima é o passo da unidade. Use Delete para remover a linha.' });
      return;
    }
    if (nova > QUANTIDADE_MAXIMA_MILESIMOS) return;
    alterar({ tipo: 'definirQuantidade', produtoId: itemSelecionado.produtoId, quantidadeMilesimos: nova });
  }

  /** Remove a linha `i` do carrinho (botão da linha ou tecla Delete na linha selecionada). */
  function removerLinha(i: number) {
    const item = carrinho.itens[i];
    if (!item || travado()) return;
    alterar({ tipo: 'remover', produtoId: item.produtoId });
    setSelecionado(Math.max(i <= indiceValido ? indiceValido - 1 : indiceValido, 0));
    setAviso({ nivel: 'info', texto: `Removido: ${item.descricao}.` });
  }

  function remover() {
    removerLinha(indiceValido);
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
    if (vendas && !turno) {
      setAviso({ nivel: 'erro', texto: 'Abra o caixa antes de concluir a venda: a API só registra vendas em turno aberto.' });
      return;
    }
    const pendente = tentativa.current;
    if (vendas && pendente) {
      // Reenvio da mesma operação: forma e valores ficam travados.
      iniciarRecebimento(pendente.forma, pendente);
      return;
    }
    setAvisoCliente(null);
    setPainel('pagamento');
  }

  /** Busca o cliente cadastrado (nome, CPF/CNPJ ou telefone). Só com a rede: o saldo de fiado vem da API. */
  async function buscarCliente() {
    if (!clientes) return;
    const q = consultaCliente.trim();
    if (q.length < 2) {
      setAvisoCliente('Digite ao menos 2 caracteres do nome, CPF/CNPJ ou telefone.');
      return;
    }
    if (!online) {
      setAvisoCliente('Sem conexão: não é possível identificar o cliente nem vender a prazo, porque o saldo não pode ser verificado.');
      return;
    }
    try {
      const lista = await clientes.buscar(q);
      setAchados(lista);
      setAvisoCliente(lista.length === 0 ? 'Nenhum cliente encontrado. Cadastre o cliente antes de vender a prazo.' : null);
    } catch (e) {
      setAvisoCliente(`Não foi possível buscar clientes (${mensagemDeErro(e)}).`);
    }
  }

  async function escolherCliente(c: Cliente) {
    if (!clientes) return;
    setAvisoCliente(null);
    try {
      const saldo = await clientes.fiado(c.id);
      // O botão clicado some com a escolha: leva o foco ao painel para que Esc, Enter e 1–5 sigam valendo.
      painelPagamento.current?.focus();
      setCliente(c);
      setSaldoCliente(saldo);
      setAchados(null);
      setConsultaCliente('');
      if (saldo.bloqueado && forma === 'FIADO') setForma('DINHEIRO');
    } catch (e) {
      setAvisoCliente(`Não foi possível consultar o saldo de fiado de ${c.nome} (${mensagemDeErro(e)}). Sem o saldo, o cliente não é identificado.`);
    }
  }

  function removerCliente() {
    painelPagamento.current?.focus();
    setCliente(null);
    setSaldoCliente(null);
    setAvisoCliente(null);
    if (forma === 'FIADO') setForma('DINHEIRO');
  }

  /** Fiado disponível: com a rede, cliente cadastrado escolhido e sem saldo em aberto. */
  const fiadoLiberado = Boolean(clientes && online && cliente && saldoCliente && !saldoCliente.bloqueado);
  /** Sem rede e com a contingência liberada só para dinheiro: cartão e Pix não podem ser escolhidos (a API também recusa). */
  const soDinheiroSemRede = !online && !!contingencia && !contingencia.motivoBloqueio && !contingencia.aceitaCartaoPix;
  useEffect(() => {
    if (soDinheiroSemRede && forma !== 'DINHEIRO') setForma('DINHEIRO');
  }, [soDinheiroSemRede, forma]);
  useEffect(() => {
    setAvisoForma(null);
  }, [painel]);

  function iniciarRecebimento(formaEscolhida: FormaEscolhida, pendente: Tentativa | null = null) {
    setForma(formaEscolhida);
    setRecebido(pendente?.pagamento ? centavosParaCampo(Math.round(pendente.pagamento.valor * 100)) : formaEscolhida === 'DINHEIRO' ? centavosParaCampo(total) : '');
    setReferencia(pendente?.pagamento?.referenciaExterna ?? '');
    if (pendente?.cliente?.fiado) setPrazoFiado(pendente.cliente.fiado.prazoDias);
    setErroVenda(pendente?.incerta ? 'A venda anterior não teve confirmação. Enter reenvia a mesma operação: a API não cobra nem baixa estoque duas vezes.' : null);
    setPainel('recebimento');
  }

  function confirmarForma() {
    if (forma === 'FIADO' && !fiadoLiberado) {
      setAvisoCliente('Para vender a prazo, identifique um cliente cadastrado e sem fiado em aberto.');
      return;
    }
    if (cliente && saldoCliente?.bloqueado) {
      setAvisoCliente(`Cliente com fiado em aberto (${formatarMoeda(Math.round(saldoCliente.saldoEmAberto * 100))}): a venda fica bloqueada até a quitação integral. Remova o cliente para seguir sem identificação.`);
      return;
    }
    if (vendas) iniciarRecebimento(forma);
    else if (forma !== 'FIADO') {
      setPagamentoPronto(forma);
      setPainel('venda');
    }
  }

  function mensagemDeErro(e: unknown): string {
    if (e instanceof ErroApi) {
      if (e.codigo === 'PRECO_ALTERADO') return 'O preço de um item mudou no catálogo. Volte, remova e leia o item de novo para usar o preço atual.';
      if (e.codigo === 'PROMOCAO_ALTERADA') return 'As promoções mudaram desde que o preço foi mostrado. As promoções foram atualizadas: confira o novo total e confirme de novo.';
      return e.message;
    }
    return e instanceof Error ? e.message : 'falha desconhecida';
  }

  async function confirmarVenda() {
    if (!vendas || !turno || enviando) return;
    if (!online && !contingencia) {
      setErroVenda('Sem conexão com o servidor: a venda só é registrada com a rede. O carrinho foi mantido.');
      return;
    }
    if (!online && contingencia?.motivoBloqueio) {
      setErroVenda(`Sem conexão e sem contingência: ${contingencia.motivoBloqueio} O carrinho foi mantido.`);
      return;
    }
    let t = tentativa.current;
    if (!t) {
      // Sem rede não há cliente identificado nem fiado: o saldo não pode ser verificado (a API também recusa).
      if (!online && (cliente || forma === 'FIADO')) {
        setErroVenda('Sem conexão: cliente identificado e venda a prazo exigem o saldo de fiado confirmado pelo servidor. Volte e remova o cliente para a venda avulsa, ou aguarde a rede. O carrinho foi mantido.');
        return;
      }
      const identificado = cliente ? { clienteId: cliente.id, nome: cliente.nome } : undefined;
      if (forma === 'FIADO') {
        if (!identificado || !fiadoLiberado || total <= 0) {
          setErroVenda('Venda a prazo exige cliente cadastrado e sem fiado em aberto.');
          return;
        }
        t = { chave: novaChaveOperacao(), forma, pagamento: null, incerta: false, cliente: { ...identificado, fiado: { valor: total / 100, prazoDias: prazoFiado } } };
      } else {
        const v = validarPagamento(total, forma, { recebido, referencia });
        if (!v.ok) {
          setErroVenda(v.erro);
          return;
        }
        t = { chave: novaChaveOperacao(), forma, pagamento: v.pagamento, incerta: false, cliente: identificado };
      }
      tentativa.current = t;
    }
    if (!online && t.cliente) {
      setErroVenda('Sem conexão: a venda com cliente identificado só é confirmada com a rede. Reenvie ao voltar a conexão. O carrinho foi mantido.');
      return;
    }
    if (!online && contingencia) {
      await guardarEmContingencia(t, contingencia);
      return;
    }
    setEnviando(true);
    setErroVenda(null);
    try {
      let venda: VendaRegistrada | null = null;
      // Após retorno incerto de cartão ou Pix, consulta pela referência original antes de reenviar.
      if (t.incerta && t.pagamento?.referenciaExterna) {
        venda = await vendas.localizarPorReferencia(t.pagamento.referenciaExterna).catch(() => null);
      }
      venda ??= await vendas.finalizar(montarVenda(carrinhoAtual.current, turno.id, t.pagamento, t.chave, t.cliente, promocoes ? precificadoAtual.current : undefined));
      clienteDaVenda.current = t.cliente?.nome;
      concluir(venda);
    } catch (e) {
      if (e instanceof ErroApi && e.status < 500) {
        // Recusa definitiva da API: nada foi registrado, a tentativa acaba e o carrinho continua.
        tentativa.current = null;
        setErroVenda(`Venda não registrada: ${mensagemDeErro(e)} O carrinho foi mantido.`);
        // Cliente bloqueado ou inválido: a situação mudou no servidor; o PDV mostra o aviso e relê o saldo ao reabrir.
        if (e instanceof ErroApi && ['CLIENTE_BLOQUEADO_FIADO', 'CLIENTE_INVALIDO', 'CLIENTE_INATIVO'].includes(e.codigo)) {
          removerCliente();
        }
        // Promoção diferente da que o operador viu: recarrega a lista; o painel segue aberto com a explicação e o total novo.
        if (e instanceof ErroApi && e.codigo === 'PROMOCAO_ALTERADA') {
          promocoes?.aoDesatualizar?.();
          setInstante(new Date());
        }
      } else {
        t.incerta = true;
        setErroVenda('Sem confirmação do servidor (rede ou tempo esgotado). A venda pode ou não ter sido registrada: tecle Enter para reenviar a mesma operação, sem cobrança duplicada.');
      }
    } finally {
      setEnviando(false);
    }
  }

  /** Sem rede: guarda a venda no aparelho com a chave já gerada. Enviar de novo nunca duplica cobrança nem baixa. */
  async function guardarEmContingencia(t: Tentativa, c: ContingenciaPdv) {
    if (!turno || !t.pagamento) return;
    if (t.forma !== 'DINHEIRO' && !c.aceitaCartaoPix) {
      tentativa.current = null;
      setErroVenda('Sem rede a loja só aceita dinheiro: cartão e Pix exigem a confirmação do servidor. Escolha dinheiro ou aguarde a rede. O carrinho foi mantido.');
      return;
    }
    const carrinhoVenda = carrinhoAtual.current;
    // O horário da venda é o instante em que o preço foi calculado: a API avalia as promoções nele (PDV-04, #30).
    const precificadoVenda = precificarCarrinho(carrinhoVenda, indicePromocoes, instante);
    const venda: NovaVenda = {
      ...montarVenda(carrinhoVenda, turno.id, t.pagamento, t.chave, undefined, promocoes ? precificadoVenda : undefined),
      contingencia: { realizadaEm: instante.toISOString() },
    };
    const totalCentavos = precificadoVenda.totalCentavos;
    const resumoVenda = resumoCarrinho(carrinhoVenda);
    setEnviando(true);
    setErroVenda(null);
    try {
      const { numeroLocal } = await c.guardar(venda, {
        totalCentavos,
        resumo: `${resumoVenda.linhas} linha(s)`,
        meios: [t.forma],
        terminal: turno.terminal,
        versaoPolitica: c.versaoPolitica,
      });
      tentativa.current = null;
      despachar({ tipo: 'limpar' });
      setPagamentoPronto(null);
      setSelecionado(0);
      setConcluida(null);
      setGuardada({ numeroLocal, totalCentavos, trocoCentavos: Math.max(0, Math.round(t.pagamento.valor * 100) - totalCentavos) });
      setPainel('comprovante');
    } catch (e) {
      setErroVenda(`Não foi possível guardar a venda neste aparelho: ${e instanceof Error ? e.message : 'falha desconhecida'}. A venda NÃO foi registrada; o carrinho foi mantido.`);
    } finally {
      setEnviando(false);
    }
  }

  function concluir(venda: VendaRegistrada) {
    tentativa.current = null;
    ultimaVenda.current = venda;
    setGuardada(null);
    setCliente(null);
    setSaldoCliente(null);
    setAchados(null);
    setConsultaCliente('');
    setAvisoCliente(null);
    setPrazoFiado(15);
    despachar({ tipo: 'limpar' });
    setPagamentoPronto(null);
    setSelecionado(0);
    setErroVenda(null);
    setConcluida({ venda, impressao: impressao ? 'imprimindo' : 'indisponivel' });
    setPainel('comprovante');
    void imprimir(venda, false);
  }

  /** Imprime a venda já registrada. Falha de impressora só muda o aviso; reimprimir não chama a API de venda. */
  async function imprimir(venda: VendaRegistrada, reimpressao: boolean) {
    if (!impressao) return;
    setConcluida({ venda, impressao: 'imprimindo' });
    const dados = comprovanteDaVenda(venda, { loja, operador, terminal: turno?.terminal ?? '-', cliente: clienteDaVenda.current });
    let resultado: ResultadoPeriferico;
    try {
      resultado = await impressao.imprimir(dados, { reimpressao, abrirGaveta: !reimpressao && pedeGaveta(venda) });
    } catch (e) {
      resultado = { ok: false, codigo: 'INDISPONIVEL', mensagem: e instanceof Error ? e.message : 'Falha ao imprimir.' };
    }
    setConcluida((atual) =>
      atual?.venda.id === venda.id ? { venda, impressao: resultado.ok ? 'ok' : { falha: resultado.mensagem } } : atual,
    );
  }

  async function reimprimirUltima() {
    if (!vendas || !turno) return;
    try {
      const venda = ultimaVenda.current ?? (await vendas.ultimaDoTurno(turno.id));
      if (!venda) {
        setAviso({ nivel: 'info', texto: 'Nenhuma venda neste turno para reimprimir.' });
        return;
      }
      ultimaVenda.current = venda;
      setConcluida({ venda, impressao: impressao ? 'imprimindo' : 'indisponivel' });
      setPainel('comprovante');
      void imprimir(venda, true);
    } catch (e) {
      setAviso({ nivel: 'erro', texto: `Não foi possível buscar a última venda (${mensagemDeErro(e)}).` });
    }
  }

  async function lerPeso() {
    if (!pesar) return;
    const r = await pesar();
    if (!r.ok) {
      setAviso({ nivel: 'erro', texto: `Balança: ${r.mensagem} Digite a quantidade (ex.: 0,350*código).` });
      return;
    }
    const kg = r.valor.toFixed(3).replace('.', ',');
    setTexto(`${kg}*`);
    setAviso({ nivel: 'info', texto: `Peso lido: ${kg} kg. Leia o código do produto pesável.` });
    busca.current?.focus();
  }

  function confirmarEdicao() {
    if (!itemSelecionado || editando === null || travado()) return;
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
    } else if (e.key === 'F9' && vendas) {
      e.preventDefault();
      void reimprimirUltima();
    } else if (e.key === 'F6' && pesar) {
      e.preventDefault();
      void lerPeso();
    } else if (e.key === 'F10' && aoFecharTurno) {
      e.preventDefault();
      tentarFecharTurno();
    }
  }

  function tentarFecharTurno() {
    if (bloqueioFechamento) {
      setAviso({ nivel: 'erro', texto: bloqueioFechamento });
      return;
    }
    aoFecharTurno?.();
  }

  function limparCarrinho() {
    if (travado()) {
      setPainel('venda');
      return;
    }
    alterar({ tipo: 'limpar' });
    setSelecionado(0);
    setAviso({ nivel: 'info', texto: 'Carrinho limpo.' });
    setPainel('venda');
  }

  function aoTeclarPainel(e: KeyboardEvent<HTMLElement>) {
    if (e.key === 'Escape') {
      e.preventDefault();
      if (!enviando) setPainel('venda');
      return;
    }
    // Campo de busca de cliente: as teclas 1–5 e Enter são do campo, não da escolha da forma.
    if (painel === 'pagamento' && e.target instanceof HTMLInputElement && e.target.id === 'pdv-cliente') {
      if (e.key === 'Enter') {
        e.preventDefault();
        void buscarCliente();
      }
      return;
    }
    if (painel === 'recebimento') {
      if (e.key === 'Enter') {
        e.preventDefault();
        void confirmarVenda();
      }
      return;
    }
    if (painel === 'comprovante') {
      if (e.key === 'F9' && concluida) {
        e.preventDefault();
        void imprimir(concluida.venda, true);
      } else if (e.key === 'Enter') {
        e.preventDefault();
        setPainel('venda');
      }
      return;
    }
    if (painel === 'limpar' && e.key === 'Enter') {
      e.preventDefault();
      limparCarrinho();
    } else if (painel === 'pagamento') {
      const f = FORMAS_PAGAMENTO.find((x) => x.tecla === e.key);
      if (f && soDinheiroSemRede && f.id !== 'DINHEIRO') {
        e.preventDefault();
        setAvisoForma('Sem rede a loja só aceita dinheiro: cartão e Pix exigem a confirmação do servidor.');
      } else if (f) {
        e.preventDefault();
        setForma(f.id);
      } else if (e.key === '5' && clientes && vendas) {
        e.preventDefault();
        if (fiadoLiberado) setForma('FIADO');
        else setAvisoCliente('Para vender a prazo, identifique um cliente cadastrado e sem fiado em aberto, com a rede disponível.');
      } else if (e.key === 'Enter') {
        e.preventDefault();
        confirmarForma();
      }
    }
  }

  return (
    <div className="pdv" onKeyDown={aoTeclarVenda}>
      <header className="pdv__topo">
        <h1>PDV</h1>
        <p className="pdv__quem">
          {loja} · {operador}
        </p>
        <p className={`pdv__turno ${turno ? 'pdv__turno--ok' : 'pdv__turno--alerta'}`}>
          {turno === undefined
            ? 'Verificando caixa…'
            : turno
              ? `✔ Caixa aberto · terminal ${turno.terminal}`
              : '⚠ Nenhum turno aberto: abra o caixa para concluir vendas'}
        </p>
        {contingencia?.situacao && (
          <p className="pdv__turno--alerta" role="status" data-testid="situacao-contingencia">
            {contingencia.situacao}
          </p>
        )}
        <details className="pdv__atalhos" onToggle={() => busca.current?.focus()}>
          <summary>Atalhos do teclado</summary>
          <p id="pdv-ajuda" className="pdv__ajuda">
            Enter adiciona · 3*código define a quantidade · ↑↓ linha · +/− ajusta · F4 quantidade · Delete remove · F2 pagamento · F8 limpa
          </p>
        </details>
        {!online && (
          <p className="pdv__turno--alerta" role="status">
            ⚠ Sem conexão com o servidor: {contingencia && !contingencia.motivoBloqueio ? 'vendas avulsas seguem em contingência, guardadas neste aparelho e enviadas depois; pagamento, caixa e fiscal só são confirmados com a rede.' : 'venda, pagamento, caixa e fiscal só são confirmados com a rede. O carrinho fica salvo neste aparelho.'}
            {promocoes?.atualizadoEmLocal && ` Promoções do aparelho, salvas em ${new Date(promocoes.atualizadoEmLocal).toLocaleString('pt-BR', { dateStyle: 'short', timeStyle: 'short' })}: a API confere ao enviar a venda.`}
            {catalogoLocalEm && ` Produtos lidos do catálogo salvo em ${new Date(catalogoLocalEm).toLocaleString('pt-BR', { dateStyle: 'short', timeStyle: 'short' })} (preços podem estar desatualizados).`}
          </p>
        )}
      </header>

      <div className="pdv__esq">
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

      {rapidos.length > 0 && (
        <section className="pdv__grade" aria-label="Produtos para toque">
          <h2>Produtos</h2>
          <div className="pdv__produtos">
            {rapidos.map((p) => (
              <button
                key={p.id}
                type="button"
                className="pdv__produto"
                disabled={painel !== 'venda'}
                onClick={() => {
                  adicionar(p, null);
                  busca.current?.focus();
                }}
              >
                <b>{p.descricao}</b>
                {estoque.has(p.id) && <SaldoDoCartao saldo={estoque.get(p.id)!} unidade={p.unidade} />}
                <span className="pdv__preco">
                  {formatarMoeda(Math.round(p.preco * 100))} <small>/ {p.unidade}</small>
                </span>
              </button>
            ))}
          </div>
        </section>
      )}
      </div>

      <div className="pdv__dir">
      <section className="pdv__carrinho" aria-label="Carrinho">
        <table>
          <caption>
            Carrinho · {resumo.linhas} linha(s)
          </caption>
          <thead>
            <tr>
              <th scope="col">Produto</th>
              <th scope="col" className="num">Qtd.</th>
              <th scope="col" className="num">Total</th>
              <th scope="col" className="pdv__acao">
                <span className="pdv__so-leitor">Remover</span>
              </th>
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
                  {/* Nome em até duas linhas (completo no title); o preço unitário fica aqui para a tabela caber na coluna. */}
                  <span className="pdv__nome" title={item.descricao}>{item.descricao}</span>
                  <small>
                    {item.sku} · <span className="pdv__unit">{formatarMoeda(item.precoCentavos)} / {item.unidade}</span>
                  </small>
                  {precificado.linhas[i] && precificado.linhas[i].descontoPromocionalCentavos > 0 && (
                    <small className="pdv__promo" data-testid={`promocao-${item.sku}`}>
                      {precificado.linhas[i].aplicadas.map((a) => a.nome).join(' + ')}: −{formatarMoeda(precificado.linhas[i].descontoPromocionalCentavos)}
                    </small>
                  )}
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
                <td className="num">
                  {precificado.linhas[i] && precificado.linhas[i].descontoPromocionalCentavos > 0 ? (
                    <>
                      <s aria-label={`Sem promoção: ${formatarMoeda(precificado.linhas[i].brutoCentavos)}`}>{formatarMoeda(precificado.linhas[i].brutoCentavos)}</s>
                      {formatarMoeda(precificado.linhas[i].totalCentavos)}
                    </>
                  ) : (
                    formatarMoeda(totalItem(item))
                  )}
                </td>
                <td className="pdv__acao">
                  <button type="button" className="pdv__remover" aria-label={`Remover ${item.descricao}`} title="Remover item" onClick={() => removerLinha(i)}>
                    <span aria-hidden="true">✕</span>
                  </button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </section>

      <footer className="pdv__total" ref={setBarraTotal} aria-label="Total e pagamento">
        <div>
          <span>Total</span>
          {/* Acima de R$ 99.999,99 o número diminui para não passar da coluna. */}
          <strong data-testid="total" className={formatarMoeda(total).length > 12 ? 'pdv__total-longo' : undefined}>{formatarMoeda(total)}</strong>
        </div>
        {precificado.descontoPromocionalCentavos > 0 && (
          <p data-testid="desconto-promocional">Promoções aplicadas: −{formatarMoeda(precificado.descontoPromocionalCentavos)} (já descontado do total)</p>
        )}
        <p>
          {pagamentoPronto
            ? `Pagamento: ${pagamentoNome}. Este canal ainda não conclui a venda: use o PDV com o caixa aberto.`
            : 'Pagamento: não escolhido'}
        </p>
        <button type="button" className="botao-primario" onClick={abrirPagamento}>
          Pagamento (F2)
        </button>
        {vendas && (
          <button type="button" onClick={() => void reimprimirUltima()}>
            Reimprimir última (F9)
          </button>
        )}
        {pesar && (
          <button type="button" onClick={() => void lerPeso()}>
            Balança (F6)
          </button>
        )}
        {aoFecharTurno && turno && (
          <button type="button" onClick={tentarFecharTurno}>
            Fechar turno (F10)
          </button>
        )}
      </footer>
      </div>

      {painel !== 'venda' && (
        <div className="pdv__modal" role="dialog" aria-modal="true" aria-label={painel === 'pagamento' ? 'Forma de pagamento' : painel === 'recebimento' ? 'Recebimento' : painel === 'comprovante' ? 'Comprovante' : 'Limpar carrinho'} onMouseDown={(e) => e.target === e.currentTarget && e.preventDefault()}>
          <div ref={painelPagamento} tabIndex={-1} onKeyDown={aoTeclarPainel} className="pdv__modal-caixa">
            {painel === 'pagamento' ? (
              <>
                <h2>Forma de pagamento · {formatarMoeda(total)}</h2>
                {!online && (
                  <p role="status" className="pdv__aviso pdv__aviso--erro">
                    {contingencia && !contingencia.motivoBloqueio
                      ? `Sem conexão: contingência. A venda fica guardada neste aparelho e é enviada ao voltar a rede. ${contingencia.aceitaCartaoPix ? 'Cartão e Pix só com a transação já confirmada.' : 'Só dinheiro.'}`
                      : `Sem conexão: a confirmação do pagamento e da venda depende da rede.${contingencia?.motivoBloqueio ? ` ${contingencia.motivoBloqueio}` : ''}`}
                  </p>
                )}
                <fieldset>
                  <legend>Escolha com {clientes ? '1–5' : '1–4'} ou ↑↓ e confirme com Enter</legend>
                  {FORMAS_PAGAMENTO.map((f) => (
                    <label key={f.id} className={soDinheiroSemRede && f.id !== 'DINHEIRO' ? 'is-desabilitado' : undefined}>
                      <input
                        type="radio"
                        name="forma"
                        checked={forma === f.id}
                        disabled={soDinheiroSemRede && f.id !== 'DINHEIRO'}
                        onChange={() => setForma(f.id)}
                      />
                      {f.tecla} · {f.nome}
                      {soDinheiroSemRede && f.id !== 'DINHEIRO' ? ' — sem rede só dinheiro' : ''}
                    </label>
                  ))}
                  {avisoForma && (
                    <p role="alert" className="pdv__aviso pdv__aviso--erro">
                      {avisoForma}
                    </p>
                  )}
                  {clientes && vendas ? (
                    <label className={fiadoLiberado ? undefined : 'is-desabilitado'}>
                      <input type="radio" name="forma" checked={forma === 'FIADO'} disabled={!fiadoLiberado} onChange={() => setForma('FIADO')} />
                      5 · Fiado (a prazo){fiadoLiberado ? '' : ' — exige a rede e um cliente cadastrado sem fiado em aberto'}
                    </label>
                  ) : (
                    <label className="is-desabilitado">
                      <input type="radio" name="forma" disabled />5 · Fiado — indisponível sem o caixa aberto, a rede e a identificação do cliente cadastrado
                    </label>
                  )}
                </fieldset>
                {clientes && vendas && (
                  <details className="pdv__cliente" data-testid="cliente-venda" open={forma === 'FIADO' || !!cliente || !!avisoCliente}>
                    <summary>{forma === 'FIADO' ? 'Cliente (obrigatório no fiado)' : cliente ? 'Cliente identificado' : 'Identificar cliente (opcional)'}</summary>
                    {cliente && saldoCliente ? (
                      <>
                        <p>
                          <strong>{cliente.nome}</strong> · {cliente.documento}
                        </p>
                        <p role="status" className={saldoCliente.bloqueado ? 'pdv__aviso pdv__aviso--erro' : 'pdv__aviso'} data-testid="saldo-cliente">
                          {saldoCliente.bloqueado
                            ? `✖ Fiado em aberto: ${formatarMoeda(Math.round(saldoCliente.saldoEmAberto * 100))}${saldoCliente.saldoVencido > 0 ? ` (vencido ${formatarMoeda(Math.round(saldoCliente.saldoVencido * 100))})` : ''}. Venda bloqueada até a quitação integral.`
                            : '✔ Sem fiado em aberto.'}
                        </p>
                        <button type="button" onClick={removerCliente} disabled={tentativa.current !== null}>
                          Remover cliente
                        </button>
                      </>
                    ) : (
                      <>
                        <label htmlFor="pdv-cliente">Buscar cliente (nome, CPF/CNPJ ou telefone) e tecle Enter</label>
                        <input
                          id="pdv-cliente"
                          value={consultaCliente}
                          onChange={(e) => setConsultaCliente(e.target.value)}
                          autoComplete="off"
                          disabled={!online}
                        />
                        {achados && achados.length > 0 && (
                          <ul aria-label="Clientes encontrados">
                            {achados.map((c) => (
                              <li key={c.id}>
                                <button type="button" onClick={() => void escolherCliente(c)}>
                                  {c.nome} · {c.documento}
                                </button>
                              </li>
                            ))}
                          </ul>
                        )}
                      </>
                    )}
                    {avisoCliente && (
                      <p role="alert" className="pdv__aviso pdv__aviso--erro">
                        {avisoCliente}
                      </p>
                    )}
                  </details>
                )}
                <div className="pdv__acoes">
                  <button
                    type="button"
                    className="botao-primario"
                    onClick={confirmarForma}
                  >
                    Confirmar (Enter)
                  </button>
                  <button type="button" onClick={() => setPainel('venda')}>
                    Voltar (Esc)
                  </button>
                </div>
              </>
            ) : painel === 'recebimento' ? (
              <>
                <h2>
                  {forma === 'FIADO' ? 'Fiado (a prazo)' : FORMAS_PAGAMENTO.find((f) => f.id === forma)?.nome} · {formatarMoeda(total)}
                </h2>
                {forma === 'FIADO' ? (
                  <>
                    <p data-testid="resumo-fiado">
                      Cliente: <strong>{tentativa.current?.cliente?.nome ?? cliente?.nome}</strong>. O valor total fica a prazo e o cliente fica bloqueado para novas vendas até a quitação integral.
                    </p>
                    <fieldset disabled={enviando || tentativa.current !== null}>
                      <legend>Prazo</legend>
                      {([15, 30] as const).map((dias) => (
                        <label key={dias}>
                          <input type="radio" name="prazo-fiado" checked={prazoFiado === dias} onChange={() => setPrazoFiado(dias)} />
                          {dias} dias
                        </label>
                      ))}
                    </fieldset>
                    <p className="pdv__ajuda">O vencimento é calculado pela API a partir da data da venda (domingo e feriado nacional passam para o próximo dia com expediente); nada entra no caixa agora.</p>
                  </>
                ) : forma === 'DINHEIRO' ? (
                  <>
                    <label htmlFor="pdv-recebido">Valor recebido (R$)</label>
                    <input
                      id="pdv-recebido"
                      ref={campoRecebimento}
                      value={recebido}
                      onChange={(e) => setRecebido(e.target.value)}
                      disabled={enviando || tentativa.current !== null}
                      inputMode="decimal"
                      autoComplete="off"
                    />
                    {(() => {
                      const v = validarPagamento(total, 'DINHEIRO', { recebido, referencia: '' });
                      return v.ok ? (
                        <p data-testid="troco">Troco: <strong>{formatarMoeda(v.trocoCentavos)}</strong></p>
                      ) : null;
                    })()}
                  </>
                ) : (
                  <>
                    <label htmlFor="pdv-referencia">Referência da operação (NSU, autorização ou Pix)</label>
                    <input
                      id="pdv-referencia"
                      ref={campoRecebimento}
                      value={referencia}
                      onChange={(e) => setReferencia(e.target.value)}
                      disabled={enviando || tentativa.current !== null}
                      autoComplete="off"
                    />
                    <p className="pdv__ajuda">Confirme o pagamento na maquininha ou no Pix antes de concluir.</p>
                  </>
                )}
                {erroVenda && (
                  <p role="alert" className="pdv__aviso pdv__aviso--erro">
                    {erroVenda}
                  </p>
                )}
                <div className="pdv__acoes">
                  <button type="button" className="botao-primario" onClick={() => void confirmarVenda()} disabled={enviando}>
                    {enviando ? 'Registrando…' : tentativa.current?.incerta ? 'Reenviar (Enter)' : 'Concluir venda (Enter)'}
                  </button>
                  <button type="button" onClick={() => setPainel('venda')} disabled={enviando}>
                    Voltar (Esc)
                  </button>
                </div>
              </>
            ) : painel === 'comprovante' && guardada ? (
              <>
                <h2>Venda guardada · contingência nº {guardada.numeroLocal}</h2>
                <p>
                  Total {formatarMoeda(guardada.totalCentavos)}
                  {guardada.trocoCentavos > 0 && (
                    <>
                      {' '}· Troco: <strong data-testid="troco-final">{formatarMoeda(guardada.trocoCentavos)}</strong>
                    </>
                  )}
                </p>
                <p role="status" aria-live="polite" className="pdv__aviso pdv__aviso--erro">
                  ⚠ Venda feita sem rede. Ela só vale depois de enviada: o número oficial, o comprovante e o documento fiscal saem ao reconectar.
                  O estoque e o caixa ainda não foram atualizados no servidor.
                </p>
                <div className="pdv__acoes">
                  <button type="button" className="botao-primario" onClick={() => { setGuardada(null); setPainel('venda'); }}>
                    Nova venda (Enter)
                  </button>
                </div>
              </>
            ) : painel === 'comprovante' && concluida ? (
              <>
                <h2>Venda {concluida.venda.numero} registrada</h2>
                <p>
                  Total {formatarMoeda(Math.round(concluida.venda.total * 100))} · Pago {formatarMoeda(Math.round(concluida.venda.totalPago * 100) - Math.round((concluida.venda.fiado ?? 0) * 100))}
                  {(concluida.venda.fiado ?? 0) > 0 && <> · A prazo (fiado) {formatarMoeda(Math.round(concluida.venda.fiado * 100))}</>}
                </p>
                {concluida.venda.troco > 0 && (
                  <p>
                    Troco: <strong data-testid="troco-final">{formatarMoeda(Math.round(concluida.venda.troco * 100))}</strong>
                  </p>
                )}
                <p role="status" aria-live="polite" className={typeof concluida.impressao === 'object' ? 'pdv__aviso pdv__aviso--erro' : 'pdv__aviso'}>
                  {concluida.impressao === 'imprimindo' && 'Imprimindo comprovante…'}
                  {concluida.impressao === 'ok' && '✔ Comprovante impresso.'}
                  {concluida.impressao === 'indisponivel' && 'Impressão disponível no aplicativo Desktop.'}
                  {typeof concluida.impressao === 'object' &&
                    `✖ Venda registrada, mas o comprovante não foi impresso: ${concluida.impressao.falha} Reimprima com F9; nada será cobrado de novo.`}
                </p>
                <div className="pdv__acoes">
                  {impressao && (
                    <button type="button" onClick={() => void imprimir(concluida.venda, true)} disabled={concluida.impressao === 'imprimindo'}>
                      Reimprimir (F9)
                    </button>
                  )}
                  <button type="button" className="botao-primario" onClick={() => setPainel('venda')}>
                    Nova venda (Enter)
                  </button>
                </div>
              </>
            ) : (
              <>
                <h2>Limpar o carrinho?</h2>
                <p>{resumo.linhas} linha(s), {formatarMoeda(total)}. Enter confirma, Esc volta.</p>
                <div className="pdv__acoes">
                  <button type="button" className="botao-primario botao-perigo" onClick={limparCarrinho}>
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
