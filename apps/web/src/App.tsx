import {
  clienteCaixa,
  clienteBalanca,
  clienteCatalogo,
  clienteCompras,
  clienteContasReceber,
  clienteDocumentosCompra,
  clienteClientes,
  clienteDashboard,
  clienteDevolucoes,
  clienteEstoque,
  clienteFechamento,
  clienteFinanceiro,
  clienteSaldosAbertura,
  clienteGestaoAcesso,
  clienteRelatorios,
  type RelatorioOrigem as OrigemRelatorio,
  clientePrivacidade,
  clientePromocoes,
  clienteConciliacao,
  clienteConfiguracao,
  clienteVendas,
  consultarSaude,
  classificarFalhaDeAcesso,
  consultarSessao,
  ErroApi,
  sair,
  trocarSenha,
  temPermissao,
  type LoginResposta,
  type Permissao,
  type SaudeResposta,
  type SessaoResposta,
  type TurnoCaixa,
  type VendaRegistrada,
} from '@mercadinho/contracts';
import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { Entrada } from './acesso/Entrada';
import { cofreDeSessao } from './acesso/cofreSessao';
import { useSessaoInvalida } from './acesso/sessaoInvalida';
import type { ServicoGestaoAcesso } from './acesso/Gestao';
import type { ServicoProdutos } from './catalogo/Produtos';
import type { ServicoPromocoes } from './catalogo/Promocoes';
import type { ServicoPrivacidade } from './privacidade/Privacidade';
import type { ServicoClientes } from './clientes/Clientes';
import type { ServicoRecebimento } from './estoque/Recebimento';
import type { ServicoExpediente } from './configuracao/Expediente';
import type { ServicoLoja } from './configuracao/Loja';
import type { ServicoAjustes } from './estoque/AprovacaoAjustes';
import type { ServicoCompras } from './compras/Compras';
import type { ServicoDocumentosCompra } from './compras/Documentos';
import { Contagem } from './estoque/Contagem';
import type { ServicoConciliacao } from './financeiro/Conciliacao';
import type { ServicoContasPagar } from './financeiro/ContasPagar';
import type { ServicoContasReceber } from './financeiro/ContasReceber';
import type { PeriodoPainel } from './painel/Painel';
import type { FontesOrigem } from './painel/origem';
import type { ServicoFinanceiro } from './financeiro/Financeiro';
import type { ServicoSaldosAbertura } from './migracao/SaldosAbertura';
import { Shell, type ItemMenu } from './layout/Layout';
import { useTema } from './tema/useTema';
import { LogoLoja } from './logo/LogoLoja';
import { LogoContext, useLogo } from './logo/useLogo';
import { InstalarApp } from './offline/InstalarApp';
import { armazenamentoNavegador } from './offline/armazenamento';
import { limparDadosLocais, limparEscoposAlheios } from './offline/privacidade';
import { catalogoComReserva } from './offline/catalogo';
import { useConexao } from './offline/conexao';
import { PainelContingencia } from './offline/PainelContingencia';
import { esquecerTurno, guardarTurno, lerTurnoGuardado, motivoDaContingencia } from './offline/contingencia';
import { useContingenciaCaixa, type ContingenciaCaixa } from './offline/contingenciaCaixa';
import { carregarPromocoes, type PromocoesDoPdv } from './offline/promocoes';
import { lerRascunhoCarrinho, salvarRascunhoCarrinho } from './offline/rascunho';
import { useSincronizacao } from './offline/sincronizacao';
import { Pdv, type ContingenciaPdv, type ImpressaoPdv, type ServicoClientesPdv, type ServicoVendasPdv } from './pdv/Pdv';
import { Devolucao, type ServicoDevolucaoPdv } from './pdv/Devolucao';
import { Perifericos } from './pdv/Perifericos';
import { AbrirTurno, FecharTurno } from './pdv/Turno';
import type { Carrinho } from './pdv/carrinho';
import { sobDemanda, TelaSobDemanda } from './layout/TelaSobDemanda';
import { definirFusoDaLoja, mesCorrenteNaLoja } from './loja/hoje';

const Gestao = sobDemanda(() => import('./acesso/Gestao'), 'Gestao');
const MinhaSenha = sobDemanda(() => import('./acesso/MinhaSenha'), 'MinhaSenha');
const Produtos = sobDemanda(() => import('./catalogo/Produtos'), 'Produtos');
const Promocoes = sobDemanda(() => import('./catalogo/Promocoes'), 'Promocoes');
const Privacidade = sobDemanda(() => import('./privacidade/Privacidade'), 'Privacidade');
const Clientes = sobDemanda(() => import('./clientes/Clientes'), 'Clientes');
const Recebimento = sobDemanda(() => import('./estoque/Recebimento'), 'Recebimento');
const PerfisBalanca = sobDemanda(() => import('./catalogo/PerfisBalanca'), 'PerfisBalanca');
const Expediente = sobDemanda(() => import('./configuracao/Expediente'), 'Expediente');
const Loja = sobDemanda(() => import('./configuracao/Loja'), 'Loja');
const AprovacaoAjustes = sobDemanda(() => import('./estoque/AprovacaoAjustes'), 'AprovacaoAjustes');
const Compras = sobDemanda(() => import('./compras/Compras'), 'Compras');
const Conciliacao = sobDemanda(() => import('./financeiro/Conciliacao'), 'Conciliacao');
const ContasPagar = sobDemanda(() => import('./financeiro/ContasPagar'), 'ContasPagar');
const ContasReceber = sobDemanda(() => import('./financeiro/ContasReceber'), 'ContasReceber');
const Painel = sobDemanda(() => import('./painel/Painel'), 'Painel');
const RelatorioOrigem = sobDemanda(() => import('./painel/RelatorioOrigem'), 'RelatorioOrigem');
const Financeiro = sobDemanda(() => import('./financeiro/Financeiro'), 'Financeiro');
const SaldosAbertura = sobDemanda(() => import('./migracao/SaldosAbertura'), 'SaldosAbertura');
const Aparencia = sobDemanda(() => import('./tema/Aparencia'), 'Aparencia');

type Estado =
  | { tipo: 'carregando' }
  | { tipo: 'ok'; saude: SaudeResposta }
  | { tipo: 'erro'; mensagem: string };

const API_URL = import.meta.env.VITE_API_URL ?? '';
const armazenamento = armazenamentoNavegador();

const mesmasPermissoes = (a: readonly string[], b: readonly string[]) => a.length === b.length && a.every((p) => b.includes(p));

/** No Desktop a consulta passa pelo IPC do preload; na Web usa fetch. */
export function buscarSaude(): Promise<SaudeResposta> {
  return window.mercadinho ? window.mercadinho.consultarSaude() : consultarSaude(API_URL);
}

const reais = (centavos: number) => (centavos / 100).toLocaleString('pt-BR', { style: 'currency', currency: 'BRL' });

function TelaPdv({ login, online, catalogo, catalogoLocalEm, contingencia, aoMudarTurno }: {
  login: LoginResposta;
  /** O cabeçalho do Desktop mostra terminal e turno: recebe o turno sempre que ele muda. */
  aoMudarTurno?: (turno: TurnoCaixa | null) => void;
  online: boolean;
  contingencia: ContingenciaCaixa | null;
  catalogo: ReturnType<typeof clienteCatalogo>;
  catalogoLocalEm?: string;
}) {
  const { sessao, token } = login;
  const escopo = useMemo(() => ({ lojaId: sessao.loja.id, usuarioId: sessao.usuario.id }), [sessao.loja.id, sessao.usuario.id]);
  const [turno, setTurno] = useState<TurnoCaixa | null | undefined>(undefined);
  const [inicial, setInicial] = useState<Carrinho | null | undefined>(undefined);
  const [fechando, setFechando] = useState(false);
  const [acessoNegado, setAcessoNegado] = useState<string | null>(null);
  useEffect(() => {
    if (turno !== undefined) aoMudarTurno?.(turno);
  }, [turno, aoMudarTurno]);
  const caixa = useMemo(() => clienteCaixa(sessao.loja.id, token, API_URL), [sessao.loja.id, token]);
  const vendas = useMemo<ServicoVendasPdv>(() => {
    const c = clienteVendas(sessao.loja.id, token, API_URL);
    return {
      finalizar: (v) => c.finalizar(v),
      localizarPorReferencia: (r) => c.localizarPorReferencia(r),
      ultimaDoTurno: async (turnoId) => (await c.vendas({ turnoId })).reduce<VendaRegistrada | null>((a, v) => (!a || v.numero > a.numero ? v : a), null),
    };
  }, [sessao.loja.id, token]);
  const clientes = useMemo<ServicoClientesPdv>(() => {
    const c = clienteClientes(sessao.loja.id, token, API_URL);
    return { buscar: (q) => c.buscar(q, { limite: 10 }), fiado: (id) => c.fiado(id) };
  }, [sessao.loja.id, token]);
  const balanca = useMemo(() => clienteBalanca(sessao.loja.id, token, API_URL), [sessao.loja.id, token]);
  const saldosDoPdv = useMemo(() => {
    const e = clienteEstoque(sessao.loja.id, token, API_URL);
    return (ids: string[]) => e.saldos({ produtoIds: ids, limite: ids.length });
  }, [sessao.loja.id, token]);
  // Promoções (CAT-03): vêm da API quando há rede e do aparelho quando não há. A API reconfere o desconto na venda.
  const promocoesApi = useMemo(() => clientePromocoes(sessao.loja.id, token, API_URL), [sessao.loja.id, token]);
  const [promocoesCarregadas, setPromocoesCarregadas] = useState<PromocoesDoPdv | null>(null);
  // Sem rede usa a lista do aparelho (inclusive com a 500 do proxy); um erro da API não apaga a lista já carregada.
  const recarregarPromocoes = useCallback(() => {
    carregarPromocoes(promocoesApi, armazenamento, escopo, !online).then(setPromocoesCarregadas, () => undefined);
  }, [promocoesApi, escopo, online]);
  useEffect(() => {
    recarregarPromocoes();
  }, [recarregarPromocoes]);
  const promocoesPdv = useMemo(
    () =>
      promocoesCarregadas
        ? {
            lista: promocoesCarregadas.promocoes,
            aoDesatualizar: recarregarPromocoes,
            atualizadoEmLocal: promocoesCarregadas.origem === 'local' ? promocoesCarregadas.atualizadoEm : undefined,
          }
        : undefined,
    [promocoesCarregadas, recarregarPromocoes],
  );
  // No Desktop, imprimir e ler a balança passam pelo IPC; na Web não há periféricos.
  const periferico = window.mercadinho?.perifericos;
  const impressao = useMemo<ImpressaoPdv | undefined>(
    () => (periferico ? { imprimir: (comprovante, o) => periferico.imprimirComprovante({ comprovante, ...o }) } : undefined),
    [periferico],
  );

  // O rascunho do carrinho é restaurado antes do PDV abrir e regravado a cada mudança.
  useEffect(() => {
    let ativo = true;
    lerRascunhoCarrinho(armazenamento, escopo)
      .catch(() => null)
      .then((c) => ativo && setInicial(c));
    return () => {
      ativo = false;
    };
  }, [escopo]);
  const rascunho = useMemo(
    () => (inicial === undefined ? undefined : { inicial: inicial ?? { itens: [] }, aoMudar: (c: Carrinho) => void salvarRascunhoCarrinho(armazenamento, escopo, c) }),
    [inicial, escopo],
  );

  // O turno aberto fica guardado no aparelho: queda de rede ou reinício não "fecham" o caixa na tela. A API continua
  // sendo quem vale (turno já fechado lá devolve a venda como conflito, nunca a perde).
  const atualizarPolitica = useRef(contingencia?.atualizarPolitica);
  atualizarPolitica.current = contingencia?.atualizarPolitica;
  useEffect(() => {
    let ativo = true;
    caixa
      .turnos({ status: 'ABERTO', operadorId: sessao.usuario.id })
      .then(async (turnos) => {
        const aberto = turnos[0] ?? null;
        if (aberto) {
          await guardarTurno(armazenamento, escopo, aberto).catch(() => undefined);
          void atualizarPolitica.current?.(aberto.terminal);
        } else {
          await esquecerTurno(armazenamento, escopo).catch(() => undefined);
        }
        if (ativo) setTurno(aberto);
      })
      .catch(async (e) => {
        if (!ativo) return;
        // 401 (sessão revogada) é tratado de forma central; 403 mantém a sessão e mostra acesso negado.
        const falha = classificarFalhaDeAcesso(e);
        setAcessoNegado(falha.tipo === 'sem-acesso' ? falha.mensagem : null);
        const semResposta = !(e instanceof ErroApi) || e.status >= 500;
        setTurno(semResposta ? ((await lerTurnoGuardado(armazenamento, escopo).catch(() => null)) ?? null) : null);
      });
    return () => {
      ativo = false;
    };
  }, [caixa, sessao.usuario.id, online, escopo]);

  const pendenciasDoTurno = contingencia && turno ? contingencia.fila.doTurno(turno.id) : [];
  const bloqueioFechamento = !turno
    ? null
    : pendenciasDoTurno.length > 0
      ? `Há ${pendenciasDoTurno.length} venda(s) de contingência sem confirmação (${reais(pendenciasDoTurno.reduce((t, v) => t + v.totalCentavos, 0))}). Envie ou trate na aba Contingência antes de fechar o turno.`
      : !online
        ? 'Sem rede o turno permanece aberto: o fechamento exige a API. O fechamento provisório com pendências ainda não foi decidido pela loja.'
        : null;
  const contingenciaPdv = useMemo<ContingenciaPdv | undefined>(() => {
    if (!contingencia) return undefined;
    const r = contingencia.resumo;
    const motivoBloqueio = motivoDaContingencia({
      politica: contingencia.politica,
      turnoAberto: !!turno,
      sessaoInvalida: contingencia.sessaoInvalida,
      terminalDoTurno: turno?.terminal,
    });
    return {
      motivoBloqueio,
      aceitaCartaoPix: contingencia.politica?.cartaoPix ?? false,
      versaoPolitica: contingencia.politica?.versao ?? 0,
      situacao:
        r.pendentes + r.comProblema > 0
          ? `Contingência: ${r.pendentes} venda(s) aguardando envio (${reais(r.valorPendente)}) e ${r.comProblema} com problema (${reais(r.valorComProblema)}). Veja a aba Contingência.`
          : '',
      guardar: async (venda, info) => {
        const g = await contingencia.fila.enfileirar({ venda, ...info });
        return { numeroLocal: g.numeroLocal };
      },
    };
  }, [contingencia, turno]);

  if (!temPermissao(sessao, 'PDV_OPERAR')) {
    return (
      <p role="alert" className="estado estado--erro">
        ✖ O perfil {sessao.perfil.nome} não pode operar o PDV.
      </p>
    );
  }
  if (!rascunho) return <p>Carregando carrinho…</p>;
  const podeCaixa = temPermissao(sessao, 'CAIXA_OPERAR');
  // acesso negado (403) na consulta do turno: mostra a mensagem em vez do formulário, que só levaria a outro 403
  if (turno === null && online && podeCaixa && !acessoNegado) {
    return (
      <AbrirTurno
        abrir={(a) => caixa.abrirTurno(a)}
        terminalInicial={window.localStorage?.getItem('mercadinho.terminal') ?? 'CAIXA-01'}
        aoAbrir={(t) => {
          window.localStorage?.setItem('mercadinho.terminal', t.terminal);
          setTurno(t);
        }}
      />
    );
  }
  if (fechando && turno) {
    return (
      <FecharTurno
        turno={turno}
        caixa={caixa}
        aoVoltar={() => setFechando(false)}
        aoFechar={() => {
          setFechando(false);
          setTurno(null);
          void esquecerTurno(armazenamento, escopo).catch(() => undefined);
        }}
      />
    );
  }
  return (
    <>
      {acessoNegado && (
        <p role="alert" className="estado estado--erro">
          ✖ {acessoNegado}
        </p>
      )}
      <Pdv
      vendas={turno ? vendas : undefined}
      clientes={turno ? clientes : undefined}
      impressao={impressao}
      pesar={periferico?.lerPeso}
      balanca={balanca}
      saldos={saldosDoPdv}
      aoFecharTurno={turno && podeCaixa ? () => setFechando(true) : undefined}
      bloqueioFechamento={bloqueioFechamento}
      contingencia={contingenciaPdv}
      catalogo={catalogo}
      loja={sessao.loja.nome}
      operador={sessao.usuario.nome}
      turno={turno}
      online={online}
      rascunho={rascunho}
      catalogoLocalEm={catalogoLocalEm}
      promocoes={promocoesPdv}
      />
    </>
  );
}

type Aba = 'pdv' | 'devolucao' | 'produtos' | 'promocoes' | 'clientes' | 'receber' | 'pagar' | 'compras' | 'conciliacao' | 'ajustes' | 'financeiro' | 'acesso' | 'contagem' | 'perifericos' | 'contingencia' | 'aparencia' | 'expediente' | 'privacidade' | 'abertura' | 'balanca' | 'recebimento' | 'painel' | 'senha' | 'loja';

type MotivoEncerramento = 'sair' | 'trocar' | 'loja' | 'expirada';
type Recuperacao = 'verificando' | 'indisponivel' | 'nenhuma';

const AVISO: Record<MotivoEncerramento, string> = {
  sair: 'Sessão encerrada.',
  trocar: 'Informe o próximo operador.',
  loja: 'Informe a loja para a nova sessão.',
  expirada: 'Sua sessão expirou ou foi revogada. Entre novamente.',
};

function SemRede() {
  return (
    <p role="status" className="estado estado--alerta">
      ⚠ Sem conexão: cadastros só são confirmados pelo servidor. Volte quando a rede voltar; nada foi alterado.
    </p>
  );
}

/** Área autenticada: abas por permissão, sincronização do aparelho e avisos de conexão. */
function AreaLogada({ login, online, semRevalidar, abaInicial, aoMudarAba, aoFalharRede, aoRevalidar, aoEncerrar, avisosGerais, tema, logo }: {
  login: LoginResposta;
  /** Aba em que o mesmo operador estava quando a sessão expirou; vale só se o perfil ainda a permite. */
  abaInicial?: Aba;
  aoMudarAba: (aba: Aba) => void;
  online: boolean;
  /** Faixa de rede, convite de instalação e saúde da API: ficam no conteúdo, sob o cabeçalho fixo. */
  avisosGerais: ReactNode;
  tema: ReturnType<typeof useTema>;
  logo: ReturnType<typeof useLogo>;
  /** Terminal reaberto sem rede com a última sessão verificada: a API ainda não a confirmou. */
  semRevalidar: boolean;
  aoFalharRede: () => void;
  aoRevalidar: (sessao: SessaoResposta) => void;
  aoEncerrar: (motivo: MotivoEncerramento) => void;
}) {
  const { sessao, token } = login;
  const escopo = useMemo(() => ({ lojaId: sessao.loja.id, usuarioId: sessao.usuario.id }), [sessao.loja.id, sessao.usuario.id]);
  const sync = useSincronizacao({ arm: armazenamento, escopo, token, apiUrl: API_URL, online, aoFalharRede, aoRevalidar });
  const conting = useContingenciaCaixa({ arm: armazenamento, escopo, token, apiUrl: API_URL, online });
  const [turnoAtual, setTurnoAtual] = useState<TurnoCaixa | null>(null);
  const turnoGuardado = !!turnoAtual;
  useEffect(() => {
    void lerTurnoGuardado(armazenamento, escopo).then(setTurnoAtual).catch(() => setTurnoAtual(null));
  }, [escopo, conting?.vendas.length, online]);
  const [usouLocalEm, setUsouLocalEm] = useState<string | undefined>();
  const onlineAtual = useRef(online);
  onlineAtual.current = online;
  const aoFalharRedeAtual = useRef(aoFalharRede);
  aoFalharRedeAtual.current = aoFalharRede;
  const catalogo = useMemo(
    () =>
      catalogoComReserva(clienteCatalogo(sessao.loja.id, token, API_URL), armazenamento, escopo, setUsouLocalEm, {
        jaOffline: () => !onlineAtual.current,
        aoFalharRede: () => aoFalharRedeAtual.current?.(),
      }),
    [sessao.loja.id, token, escopo],
  ) as ReturnType<typeof clienteCatalogo>;
  const podePdv = temPermissao(sessao, 'PDV_OPERAR');
  const podeContar = temPermissao(sessao, 'CONTAGEM_REGISTRAR');
  const podeReceberMercadoria = temPermissao(sessao, 'ESTOQUE_MOVIMENTAR');
  const podeProdutos = temPermissao(sessao, 'CATALOGO_GERENCIAR');
  const podeClientesGerenciar = temPermissao(sessao, 'CLIENTE_GERENCIAR');
  const podeClientes = podeClientesGerenciar || temPermissao(sessao, 'CLIENTE_CADASTRAR');
  const podeUsuarios = temPermissao(sessao, 'USUARIO_GERENCIAR');
  const podePerfis = temPermissao(sessao, 'PERFIL_GERENCIAR');
  const podeAuditoria = temPermissao(sessao, 'AUDITORIA_CONSULTAR');
  const podeAcesso = podeUsuarios || podePerfis || podeAuditoria;
  const podeReceber = temPermissao(sessao, 'RECEBIVEL_RECEBER') || temPermissao(sessao, 'FINANCEIRO_GERENCIAR');
  const podeDecidirAjuste = temPermissao(sessao, 'AJUSTE_APROVAR');
  const podeVerAjustes = podeDecidirAjuste || temPermissao(sessao, 'ESTOQUE_MOVIMENTAR') || temPermissao(sessao, 'RELATORIO_CONSULTAR');
  const podeConciliacaoGerenciar = temPermissao(sessao, 'CONCILIACAO_GERENCIAR');
  const podeConciliacao = podeConciliacaoGerenciar || temPermissao(sessao, 'RELATORIO_CONSULTAR');
  const podeVerCompras = (['COMPRA_GERENCIAR', 'COMPRA_APROVAR', 'ESTOQUE_MOVIMENTAR', 'RELATORIO_CONSULTAR'] as const).some((p) => temPermissao(sessao, p));
  const servicoCompras = useMemo<ServicoCompras>(() => {
    const c = clienteCompras(sessao.loja.id, token, API_URL);
    const cat = clienteCatalogo(sessao.loja.id, token, API_URL);
    return { ...c, produtos: (q) => cat.buscar({ q, limite: 8 }) };
  }, [sessao.loja.id, token]);
  const servicoDocumentos = useMemo<ServicoDocumentosCompra>(() => {
    const c = clienteCompras(sessao.loja.id, token, API_URL);
    const d = clienteDocumentosCompra(sessao.loja.id, token, API_URL);
    const cat = clienteCatalogo(sessao.loja.id, token, API_URL);
    return {
      ...d,
      fornecedores: () => c.fornecedores(),
      pedidosEmAberto: async (fornecedorId) => (await Promise.all([c.pedidos({ fornecedorId, status: 'APROVADO' }), c.pedidos({ fornecedorId, status: 'PARCIAL' })])).flat(),
      pedido: c.pedido,
      produtos: (q) => cat.buscar({ q, limite: 8 }),
    };
  }, [sessao.loja.id, token]);
  const podeVerPagar = temPermissao(sessao, 'FINANCEIRO_GERENCIAR') || temPermissao(sessao, 'FINANCEIRO_CONSULTAR') || temPermissao(sessao, 'RELATORIO_CONSULTAR');
  const servicoPagar = useMemo<ServicoContasPagar>(() => clienteFinanceiro(sessao.loja.id, token, API_URL), [sessao.loja.id, token]);
  const podeVerReceber = podeReceber || temPermissao(sessao, 'FINANCEIRO_CONSULTAR') || temPermissao(sessao, 'RELATORIO_CONSULTAR');
  const podeFinanceiro = (['FINANCEIRO_CONSULTAR', 'RELATORIO_CONSULTAR', 'FECHAMENTO_FINANCEIRO'] as Permissao[]).some((p) => temPermissao(sessao, p));
  const servicoFinanceiro = useMemo<ServicoFinanceiro>(() => {
    const fin = clienteFinanceiro(sessao.loja.id, token, API_URL);
    const fech = clienteFechamento(sessao.loja.id, token, API_URL);
    return { apurar: (de, ate) => fech.apurar(de, ate), fluxoCaixa: (p) => fin.fluxoCaixa(p), fechamento: fech };
  }, [sessao.loja.id, token]);
  const servicoProdutos = useMemo<ServicoProdutos>(() => {
    const est = clienteEstoque(sessao.loja.id, token, API_URL);
    return { ...clienteCatalogo(sessao.loja.id, token, API_URL), saldos: (ids) => est.saldos({ produtoIds: ids, limite: ids.length }) };
  }, [sessao.loja.id, token]);
  const servicoPromocoes = useMemo<ServicoPromocoes>(() => {
    const promo = clientePromocoes(sessao.loja.id, token, API_URL);
    const cat = clienteCatalogo(sessao.loja.id, token, API_URL);
    return { listar: promo.listar, criar: promo.criar, atualizar: promo.atualizar, encerrar: promo.encerrar, buscarProdutos: cat.buscar };
  }, [sessao.loja.id, token]);
  const servicoRecebimento = useMemo<ServicoRecebimento>(() => {
    const est = clienteEstoque(sessao.loja.id, token, API_URL);
    const cat = clienteCatalogo(sessao.loja.id, token, API_URL);
    return { buscarProdutos: (f) => cat.buscar(f), fornecedores: () => est.fornecedores(), receber: (r) => est.receber(r), recebimentos: (l) => est.recebimentos(l) };
  }, [sessao.loja.id, token]);
  const servicoBalanca = useMemo(() => clienteBalanca(sessao.loja.id, token, API_URL), [sessao.loja.id, token]);
  const servicoReceber = useMemo<ServicoContasReceber>(() => {
    const cr = clienteContasReceber(sessao.loja.id, token, API_URL);
    const cli = clienteClientes(sessao.loja.id, token, API_URL);
    const vendas = clienteVendas(sessao.loja.id, token, API_URL);
    const conc = clienteConciliacao(sessao.loja.id, token, API_URL);
    const lerCadastroClientes = temPermissao(sessao, 'CLIENTE_CADASTRAR') || temPermissao(sessao, 'CLIENTE_GERENCIAR') || temPermissao(sessao, 'PDV_OPERAR');
    const consultaConciliacao = temPermissao(sessao, 'CONCILIACAO_GERENCIAR') || temPermissao(sessao, 'RELATORIO_CONSULTAR');
    return {
      ...cr,
      faixasDeAtraso: () => cr.faixasDeAtraso(),
      ...(lerCadastroClientes ? { nomeCliente: async (id: string) => (await cli.cliente(id)).nome } : {}),
      vendasPorReferencia: (referencia) => vendas.vendas({ referenciaPagamento: referencia }),
      ...(consultaConciliacao ? { transacoesConciliadas: async (vendaId: string) => (await conc.transacoes({ status: 'CONCILIADA', vendaId })).filter((t) => t.vendaId === vendaId) } : {}),
    };
  }, [sessao.loja.id, token]);
  const servicoConciliacao = useMemo<ServicoConciliacao>(() => clienteConciliacao(sessao.loja.id, token, API_URL), [sessao.loja.id, token]);
  const servicoAjustes = useMemo<ServicoAjustes>(() => clienteEstoque(sessao.loja.id, token, API_URL), [sessao.loja.id, token]);
  definirFusoDaLoja(sessao.loja.fuso);
  const servicoExpediente = useMemo<ServicoExpediente>(() => clienteConfiguracao(sessao.loja.id, token, API_URL), [sessao.loja.id, token]);
  const servicoLoja = useMemo<ServicoLoja>(() => clienteConfiguracao(sessao.loja.id, token, API_URL), [sessao.loja.id, token]);
  const servicoAbertura = useMemo<ServicoSaldosAbertura>(() => clienteSaldosAbertura(sessao.loja.id, token, API_URL), [sessao.loja.id, token]);
  const podeGerenciarAbertura = temPermissao(sessao, 'FINANCEIRO_GERENCIAR');
  const podeAbertura = podeGerenciarAbertura || temPermissao(sessao, 'FINANCEIRO_CONSULTAR');
  const servicoPrivacidade = useMemo<ServicoPrivacidade>(() => {
    const priv = clientePrivacidade(sessao.loja.id, token, API_URL);
    const cli = clienteClientes(sessao.loja.id, token, API_URL);
    return { ...priv, buscarClientes: (q, opcoes) => cli.buscar(q, opcoes) };
  }, [sessao.loja.id, token]);
  const servicoClientes = useMemo<ServicoClientes>(() => {
    const priv = clientePrivacidade(sessao.loja.id, token, API_URL);
    return { ...clienteClientes(sessao.loja.id, token, API_URL), aviso: () => priv.aviso() };
  }, [sessao.loja.id, token]);
  const servicoAcesso = useMemo<ServicoGestaoAcesso>(() => clienteGestaoAcesso(sessao.loja.id, token, API_URL), [sessao.loja.id, token]);
  const podeDevolver = podePdv && temPermissao(sessao, 'ESTORNO_APROVAR');
  const servicoDevolucao = useMemo<ServicoDevolucaoPdv>(() => {
    const vendas = clienteVendas(sessao.loja.id, token, API_URL);
    const devolucoes = clienteDevolucoes(sessao.loja.id, token, API_URL);
    return {
      vendas: (filtro) => vendas.vendas(filtro),
      elegibilidade: (id) => devolucoes.elegibilidadeDevolucao(id),
      devolver: (id, d) => devolucoes.devolver(id, d),
    };
  }, [sessao.loja.id, token]);
  const podeAparencia = temPermissao(sessao, 'LOJA_CONFIGURAR');
  const podeGerenciarPrivacidade = temPermissao(sessao, 'PRIVACIDADE_GERENCIAR');
  const podeAtenderPrivacidade = podeGerenciarPrivacidade || temPermissao(sessao, 'CLIENTE_GERENCIAR');
  const podeSuportePrivacidade = podeGerenciarPrivacidade || temPermissao(sessao, 'AUDITORIA_CONSULTAR');
  const podePrivacidade = podeAtenderPrivacidade || podeSuportePrivacidade;
  const podePainel = temPermissao(sessao, 'RELATORIO_CONSULTAR');
  const [periodoPainel, setPeriodoPainel] = useState<PeriodoPainel>(() => mesCorrenteNaLoja());
  const [origemAberta, setOrigemAberta] = useState<OrigemRelatorio | null>(null);
  const painelApi = useMemo(() => clienteDashboard(sessao.loja.id, token, API_URL), [sessao.loja.id, token]);
  const consultarPainel = useCallback((de: string, ate: string) => painelApi.consultar(de, ate), [painelApi]);
  const fontesOrigem = useMemo<FontesOrigem>(() => {
    const rel = clienteRelatorios(sessao.loja.id, token, API_URL);
    const est = clienteEstoque(sessao.loja.id, token, API_URL);
    const fin = clienteFinanceiro(sessao.loja.id, token, API_URL);
    const rec = clienteContasReceber(sessao.loja.id, token, API_URL);
    const fec = clienteFechamento(sessao.loja.id, token, API_URL);
    return {
      vendas: rel.vendas,
      fechamentos: rel.fechamentos,
      apuracao: fec.apurar,
      alertasEstoque: () => est.alertas(),
      fluxoPagar: (de, ate) => fin.fluxoCaixa({ de, ate }),
      faixasReceber: () => rec.faixasDeAtraso(),
    };
  }, [sessao.loja.id, token]);
  const permitida = (a: Aba | undefined): a is Aba =>
    a === 'pdv' || a === 'contingencia' ? podePdv : a === 'devolucao' ? podeDevolver : a === 'produtos' || a === 'promocoes' || a === 'balanca' ? podeProdutos : a === 'clientes' ? podeClientes : a === 'receber' ? podeVerReceber : a === 'pagar' ? podeVerPagar : a === 'compras' ? podeVerCompras : a === 'conciliacao' ? podeConciliacao : a === 'ajustes' ? podeVerAjustes : a === 'financeiro' ? podeFinanceiro : a === 'acesso' ? podeAcesso : a === 'perifericos' ? podePdv && !!window.mercadinho : a === 'contagem' ? podeContar : a === 'recebimento' ? podeReceberMercadoria : a === 'aparencia' || a === 'expediente' || a === 'loja' ? podeAparencia : a === 'privacidade' ? podePrivacidade : a === 'abertura' ? podeAbertura : a === 'painel' ? podePainel : a === 'senha';
  const [aba, setAbaEstado] = useState<Aba>(permitida(abaInicial) ? abaInicial : podePdv ? 'pdv' : podeContar ? 'contagem' : podeProdutos ? 'produtos' : podeFinanceiro ? 'financeiro' : podeAcesso ? 'acesso' : podePainel ? 'painel' : 'contagem');
  const setAba = (a: Aba) => {
    setAbaEstado(a);
    aoMudarAba(a);
  };
  const pendenciasContingencia = conting ? conting.resumo.pendentes + conting.resumo.comProblema : 0;
  const pendenciasContagem = sync ? sync.pendentes + sync.comProblema : 0;
  const itensMenu: ItemMenu[] = [
    ...(podePdv ? [{ id: 'pdv', rotulo: 'PDV', grupo: 'Operação' }] : []),
    ...(podeDevolver ? [{ id: 'devolucao', rotulo: 'Devolução', grupo: 'Operação' }] : []),
    ...(podePdv ? [{ id: 'contingencia', rotulo: 'Contingência', grupo: 'Operação', contagem: pendenciasContingencia }] : []),
    ...(podePdv && window.mercadinho ? [{ id: 'perifericos', rotulo: 'Periféricos', grupo: 'Operação' }] : []),
    ...(podeReceberMercadoria ? [{ id: 'recebimento', rotulo: 'Recebimento', grupo: 'Operação' }] : []),
    ...(podeContar ? [{ id: 'contagem', rotulo: 'Contagem', grupo: 'Operação', contagem: pendenciasContagem }] : []),
    ...(podeProdutos ? [{ id: 'produtos', rotulo: 'Produtos', grupo: 'Cadastros' }] : []),
    ...(podeProdutos ? [{ id: 'promocoes', rotulo: 'Promoções', grupo: 'Cadastros' }] : []),
    ...(podeProdutos ? [{ id: 'balanca', rotulo: 'Balança', grupo: 'Cadastros' }] : []),
    ...(podeClientes ? [{ id: 'clientes', rotulo: 'Clientes', grupo: 'Cadastros' }] : []),
    ...(podeAcesso ? [{ id: 'acesso', rotulo: 'Acesso', grupo: 'Cadastros' }] : []),
    ...(podeVerCompras ? [{ id: 'compras', rotulo: 'Compras', grupo: 'Gestão' }] : []),
    ...(podeVerPagar ? [{ id: 'pagar', rotulo: 'A pagar', grupo: 'Gestão' }] : []),
    ...(podeVerReceber ? [{ id: 'receber', rotulo: 'A receber', grupo: 'Gestão' }] : []),
    ...(podeVerAjustes ? [{ id: 'ajustes', rotulo: 'Ajustes', grupo: 'Gestão' }] : []),
    ...(podeConciliacao ? [{ id: 'conciliacao', rotulo: 'Conciliação', grupo: 'Gestão' }] : []),
    ...(podeFinanceiro ? [{ id: 'financeiro', rotulo: 'Financeiro', grupo: 'Gestão' }] : []),
    ...(podeAbertura ? [{ id: 'abertura', rotulo: 'Saldos de abertura', grupo: 'Gestão' }] : []),
    ...(podePainel ? [{ id: 'painel', rotulo: 'Painel', grupo: 'Gestão' }] : []),
    ...(podePrivacidade ? [{ id: 'privacidade', rotulo: 'Privacidade', grupo: 'Sistema' }] : []),
    ...(podeAparencia ? [{ id: 'loja', rotulo: 'Loja', grupo: 'Sistema' }] : []),
    ...(podeAparencia ? [{ id: 'expediente', rotulo: 'Expediente', grupo: 'Sistema' }] : []),
    ...(podeAparencia ? [{ id: 'aparencia', rotulo: 'Aparência', grupo: 'Sistema' }] : []),
    { id: 'senha', rotulo: 'Minha senha', grupo: 'Sistema' },
  ];
  const resumoTurno = turnoAtual ? `aberto às ${new Date(turnoAtual.abertoEm).toLocaleTimeString('pt-BR', { hour: '2-digit', minute: '2-digit' })}` : undefined;

  return (
    <Shell
      canal={window.mercadinho ? 'desktop' : 'web'}
      loja={sessao.loja.nome}
      operador={sessao.usuario.nome}
      perfil={sessao.perfil.nome}
      terminal={turnoAtual?.terminal}
      turno={resumoTurno}
      itens={itensMenu}
      ativo={aba}
      aoSelecionar={(id) => setAba(id as Aba)}
      status={{ online, pendencias: (conting?.resumo.pendentes ?? 0) + (sync?.pendentes ?? 0), comProblema: (conting?.resumo.comProblema ?? 0) + (sync?.comProblema ?? 0), semRevalidar }}
      aoTrocar={() => aoEncerrar('trocar')}
      aoTrocarLoja={() => aoEncerrar('loja')}
      aoSair={() => aoEncerrar('sair')}
    >
      <main>
      {avisosGerais}
      {semRevalidar && (
        <p role="status" className="estado estado--alerta">
          ⚠ Terminal reaberto sem rede com a última sessão verificada. Catálogo e contagens salvos continuam disponíveis; as permissões serão
          revalidadas na API ao reconectar, antes de enviar qualquer pendência.
        </p>
      )}
      {sync?.sessaoInvalida && (
        <p role="alert" className="estado estado--erro">
          ✖ {sync.aviso}{' '}
          <button type="button" onClick={() => aoEncerrar('expirada')}>
            Entrar de novo
          </button>
        </p>
      )}
      {conting && conting.sessaoInvalida && !sync?.sessaoInvalida && (
        <p role="alert" className="estado estado--erro">
          ✖ {conting.aviso}{' '}
          <button type="button" onClick={() => aoEncerrar('expirada')}>
            Entrar de novo
          </button>
        </p>
      )}
      {conting && conting.resumo.pendentes + conting.resumo.comProblema > 0 && aba !== 'contingencia' && (
        <p role="status" className="estado estado--alerta">
          ⏳ {conting.resumo.pendentes} venda(s) de contingência aguardando envio e {conting.resumo.comProblema} com problema neste aparelho.
        </p>
      )}
      {sync && sync.pendentes + sync.comProblema > 0 && aba !== 'contagem' && (
        <p role="status" className="estado estado--alerta">
          ⏳ {sync.pendentes} contagem(ns) pendente(s) e {sync.comProblema} com problema na fila deste aparelho.
        </p>
      )}
      {/* a chave descarta o erro de uma tela ao trocar de área */}
      <TelaSobDemanda key={aba}>
        {aba === 'pdv' && <TelaPdv login={login} online={online} catalogo={catalogo} catalogoLocalEm={online ? undefined : usouLocalEm} contingencia={conting} aoMudarTurno={setTurnoAtual} />}
        {aba === 'devolucao' && podeDevolver &&
          (online ? (
            <Devolucao servico={servicoDevolucao} turnoId={turnoAtual?.id ?? null} />
          ) : (
            <p role="status" className="estado estado--alerta">
              ⚠ Sem conexão: a devolução só é confirmada pelo servidor. Volte quando a rede voltar; nada foi registrado.
            </p>
          ))}
        {aba === 'produtos' && podeProdutos && (online ? <Produtos servico={servicoProdutos} /> : <SemRede />)}
        {aba === 'recebimento' && podeReceberMercadoria && (online ? <Recebimento servico={servicoRecebimento} /> : <SemRede />)}
        {aba === 'promocoes' && podeProdutos && (online ? <Promocoes servico={servicoPromocoes} /> : <SemRede />)}
        {aba === 'balanca' && podeProdutos && (online ? <PerfisBalanca servico={servicoBalanca} podeEditar={podeProdutos} /> : <SemRede />)}
        {aba === 'clientes' && podeClientes && (online ? <Clientes servico={servicoClientes} permissoes={{ gerenciar: podeClientesGerenciar, historico: podeClientesGerenciar || temPermissao(sessao, 'FINANCEIRO_CONSULTAR') }} /> : <SemRede />)}
        {aba === 'compras' && podeVerCompras && (online ? <Compras servico={servicoCompras} documentos={servicoDocumentos} permissoes={{ gerenciar: temPermissao(sessao, 'COMPRA_GERENCIAR'), aprovar: temPermissao(sessao, 'COMPRA_APROVAR'), receber: temPermissao(sessao, 'ESTOQUE_MOVIMENTAR') }} permissoesDocumentos={{ registrar: temPermissao(sessao, 'COMPRA_GERENCIAR'), conferir: temPermissao(sessao, 'ESTOQUE_MOVIMENTAR'), obrigacao: temPermissao(sessao, 'FINANCEIRO_GERENCIAR'), devolver: temPermissao(sessao, 'COMPRA_GERENCIAR') && temPermissao(sessao, 'ESTOQUE_MOVIMENTAR') }} /> : <SemRede />)}
        {aba === 'pagar' && podeVerPagar && (online ? <ContasPagar servico={servicoPagar} permissoes={{ gerenciar: temPermissao(sessao, 'FINANCEIRO_GERENCIAR'), estornar: temPermissao(sessao, 'ESTORNO_APROVAR') }} /> : <SemRede />)}
        {aba === 'receber' && podeVerReceber && (online ? <ContasReceber servico={servicoReceber} permissoes={{ receber: podeReceber, estornar: temPermissao(sessao, 'ESTORNO_APROVAR'), gerenciar: temPermissao(sessao, 'FINANCEIRO_GERENCIAR') }} turnoId={turnoAtual?.id ?? null} /> : <SemRede />)}
        {aba === 'ajustes' && podeVerAjustes && (online ? <AprovacaoAjustes servico={servicoAjustes} podeDecidir={podeDecidirAjuste} podeAlcadaSuperior={temPermissao(sessao, 'ALCADA_SUPERIOR')} usuarioId={sessao.usuario.id} /> : <SemRede />)}
        {aba === 'conciliacao' && podeConciliacao && (online ? <Conciliacao servico={servicoConciliacao} gerenciar={podeConciliacaoGerenciar} /> : <SemRede />)}
        {aba === 'financeiro' && podeFinanceiro && (online ? <Financeiro servico={servicoFinanceiro} permissoes={{ fechar: temPermissao(sessao, 'FECHAMENTO_FINANCEIRO'), reabrir: temPermissao(sessao, 'FECHAMENTO_REABRIR'), classificar: temPermissao(sessao, 'FINANCEIRO_GERENCIAR') }} /> : <SemRede />)}
        {aba === 'acesso' && podeAcesso && (online ? <Gestao servico={servicoAcesso} podeUsuarios={podeUsuarios} podePerfis={podePerfis} podeAuditoria={podeAuditoria} usuarioAtualId={sessao.usuario.id} /> : <SemRede />)}
        {aba === 'contingencia' &&
          (conting ? (
            <PainelContingencia
              contingencia={conting}
              online={online}
              turnoAberto={turnoGuardado}
              contagensPendentes={sync ? sync.pendentes : undefined}
              podeDescartar={temPermissao(sessao, 'CAIXA_AUTORIZAR')}
            />
          ) : (
            <p>Carregando dados do aparelho…</p>
          ))}
        {aba === 'perifericos' && window.mercadinho && (
          <Perifericos bridge={window.mercadinho.perifericos} podeTestar={temPermissao(sessao, 'CAIXA_AUTORIZAR')} />
        )}
        {aba === 'contagem' &&
          (podeContar ? (
            sync ? (
              <Contagem catalogo={catalogo} arm={armazenamento} escopo={escopo} online={online} sync={sync} />
            ) : (
              <p>Carregando dados do aparelho…</p>
            )
          ) : (
            <p role="alert" className="estado estado--erro">
              ✖ O perfil {sessao.perfil.nome} não pode registrar contagens.
            </p>
          ))}
        {aba === 'painel' &&
          podePainel &&
          (origemAberta ? (
            <RelatorioOrigem origem={origemAberta} de={periodoPainel.de} ate={periodoPainel.ate} fontes={fontesOrigem} online={online} aoVoltar={() => setOrigemAberta(null)} />
          ) : (
            <Painel
              loja={sessao.loja.nome}
              online={online}
              periodo={periodoPainel}
              aoMudarPeriodo={setPeriodoPainel}
              consultar={consultarPainel}
              aoAbrirOrigem={(origem, periodo) => {
                setPeriodoPainel(periodo);
                setOrigemAberta(origem);
              }}
            />
          ))}
        {aba === 'abertura' && podeAbertura && (online ? <SaldosAbertura servico={servicoAbertura} permissoes={{ gerenciar: podeGerenciarAbertura }} /> : <SemRede />)}
        {aba === 'privacidade' && podePrivacidade && (online ? (
          <Privacidade
            servico={servicoPrivacidade}
            permissoes={{ atender: podeAtenderPrivacidade, gerenciar: podeGerenciarPrivacidade, suporte: podeSuportePrivacidade }}
          />
        ) : <SemRede />)}
        {aba === 'senha' && <MinhaSenha trocar={(d) => trocarSenha(token, d, API_URL)} online={online} />}
        {aba === 'loja' && podeAparencia && (
          <Loja
            servico={servicoLoja}
            online={online}
            // o nome aparece no cabeçalho: revalida a sessão para adotá-lo sem novo login
            aoRenomear={() => void consultarSessao(token, API_URL).then(aoRevalidar, () => undefined)}
          />
        )}
        {aba === 'expediente' && podeAparencia && <Expediente servico={servicoExpediente} podeEditar={podeAparencia} online={online} />}
        {aba === 'aparencia' && podeAparencia && (
          <Aparencia
            vigente={tema.vigente}
            previa={tema.previa}
            definirPrevia={tema.definirPrevia}
            salvar={tema.salvar}
            recarregar={tema.recarregar}
            podeEditar={podeAparencia}
            online={online}
          />
        )}
        {aba === 'aparencia' && podeAparencia && (
          <LogoLoja
            nomeLoja={sessao.loja.nome}
            vigente={logo.vigente}
            salvar={logo.salvar}
            restaurarPadrao={logo.restaurarPadrao}
            recarregar={logo.recarregar}
            podeEditar={podeAparencia}
            online={online}
          />
        )}
      </TelaSobDemanda>
      </main>
    </Shell>
  );
}

export function App() {
  const [estado, setEstado] = useState<Estado>({ tipo: 'carregando' });
  const [login, setLogin] = useState<LoginResposta | null>(null);
  const [aviso, setAviso] = useState<string | null>(null);
  // Contexto da tela: só sobrevive à expiração da sessão e só para o mesmo operador e a mesma loja.
  const abaAtual = useRef<Aba>('pdv');
  const [retorno, setRetorno] = useState<{ usuarioId: string; lojaId: string; aba: Aba } | null>(null);
  /** Verdadeiro enquanto a sessão em uso veio do instantâneo guardado e a API ainda não a confirmou. */
  const [semRevalidar, setSemRevalidar] = useState(false);
  // Há uma sessão guardada a recuperar: no Desktop, o cofre cifrado do terminal; na Web/PWA, a da aba (sobrevive ao F5).
  const [recuperacao, setRecuperacao] = useState<Recuperacao>(cofreDeSessao() ? 'verificando' : 'nenhuma');
  const { online, informarFalhaDeRede } = useConexao(buscarSaude);
  // O menu Sistema do Desktop libera configurações e backup conforme o perfil em uso.
  const perfilEmUso = login?.sessao.perfil.nome ?? null;
  useEffect(() => {
    void window.mercadinho?.sessao.informarPerfil?.(perfilEmUso)?.catch(() => undefined);
  }, [perfilEmUso]);
  // O tema vale já na tela de entrada (última loja do aparelho) e passa a ser o da loja da sessão.
  const tema = useTema({ arm: armazenamento, lojaId: login?.sessao.loja.id ?? null, token: login?.token ?? null, apiUrl: API_URL, online });
  const logo = useLogo({ arm: armazenamento, lojaId: login?.sessao.loja.id ?? null, token: login?.token ?? null, apiUrl: API_URL, online });

  /**
   * Reabre a sessão guardada só depois de a API confirmá-la: sessão expirada ou revogada (401) é apagada
   * e pede nova entrada; sem rede ou API fora do ar, nenhum acesso é concedido até conseguir verificar.
   */
  const recuperarSessao = useCallback(async () => {
    const cofre = cofreDeSessao();
    if (!cofre) return setRecuperacao('nenhuma');
    setRecuperacao('verificando');
    const guardada = await cofre.ler().catch(() => null);
    if (!guardada) return setRecuperacao('nenhuma');
    try {
      const sessao = await consultarSessao(guardada.token, API_URL);
      setLogin({ token: guardada.token, expiraEm: guardada.expiraEm, sessao });
      setSemRevalidar(false);
      setRecuperacao('nenhuma');
      void cofre.guardar({ token: guardada.token, expiraEm: guardada.expiraEm, sessao }).catch(() => undefined);
    } catch (falha) {
      if (falha instanceof ErroApi && falha.status === 401) {
        await cofre.limpar().catch(() => undefined);
        setAviso(AVISO.expirada);
        setRecuperacao('nenhuma');
      } else if (guardada.sessao) {
        // Sem rede: reabre com a última sessão que a API confirmou, só até a validade do token. Nada é enviado
        // antes de a API revalidar a sessão (ver useSincronizacao) e ela reconfere cada operação protegida.
        setLogin({ token: guardada.token, expiraEm: guardada.expiraEm, sessao: guardada.sessao });
        setSemRevalidar(true);
        setRecuperacao('nenhuma');
      } else {
        setRecuperacao('indisponivel');
      }
    }
  }, []);

  useEffect(() => {
    void recuperarSessao();
  }, [recuperarSessao]);

  // Ao reconectar, revalida a sessão guardada antes de liberar qualquer operação protegida.
  useEffect(() => {
    if (recuperacao === 'indisponivel' && online) void recuperarSessao();
  }, [recuperacao, online, recuperarSessao]);

  const entrou = useCallback((novo: LoginResposta) => {
    setAviso(null);
    setSemRevalidar(false);
    setLogin(novo);
    setRetorno((r) => (r && r.usuarioId === novo.sessao.usuario.id && r.lojaId === novo.sessao.loja.id ? r : null));
    // Aparelho compartilhado: o que ficou de outro usuário ou loja sai daqui (as pendências dele continuam só dele).
    void limparEscoposAlheios(armazenamento, { lojaId: novo.sessao.loja.id, usuarioId: novo.sessao.usuario.id }).catch(() => undefined);
    void cofreDeSessao()?.guardar({ token: novo.token, expiraEm: novo.expiraEm, sessao: novo.sessao }).catch(() => undefined);
  }, []);

  /** A API confirmou a sessão: adota o perfil e as permissões atuais e atualiza o instantâneo guardado. */
  const revalidada = useCallback((atual: SessaoResposta) => {
    setSemRevalidar(false);
    setLogin((anterior) => {
      if (!anterior) return anterior;
      const mudouEscopo = atual.usuario.id !== anterior.sessao.usuario.id || atual.loja.id !== anterior.sessao.loja.id;
      if (mudouEscopo) return anterior; // token de outro usuário ou loja: não adota; o erro de sessão é tratado abaixo
      if (mesmasPermissoes(atual.permissoes, anterior.sessao.permissoes) && atual.perfil.id === anterior.sessao.perfil.id && atual.loja.nome === anterior.sessao.loja.nome) return anterior;
      void cofreDeSessao()?.guardar({ token: anterior.token, expiraEm: anterior.expiraEm, sessao: atual }).catch(() => undefined);
      return { ...anterior, sessao: atual };
    });
  }, []);

  /** Logout, troca de operador e sessão expirada: a tela volta à entrada e o aparelho esquece o token. */
  const encerrar = useCallback(
    async (motivo: MotivoEncerramento) => {
      const anterior = login;
      setLogin(null);
      setRetorno(anterior && motivo === 'expirada' ? { usuarioId: anterior.sessao.usuario.id, lojaId: anterior.sessao.loja.id, aba: abaAtual.current } : null);
      setAviso(AVISO[motivo]);
      await cofreDeSessao()?.limpar().catch(() => undefined);
      // O aparelho esquece o que é do usuário que saiu; só ficam as pendências de envio, isoladas por loja e usuário.
      if (anterior) {
        const limpeza = await limparDadosLocais(armazenamento, {
          lojaId: anterior.sessao.loja.id,
          usuarioId: anterior.sessao.usuario.id,
        }).catch(() => null);
        if (limpeza && limpeza.pendencias > 0) {
          setAviso(
            `${AVISO[motivo]} Ficaram ${limpeza.pendencias} pendência(s) de envio guardada(s) neste aparelho, só para este operador; ela(s) segue(m) quando ele entrar de novo.`,
          );
        }
      }
      // Revoga no servidor; sem rede, a sessão só deixa de valer ao expirar.
      if (anterior) await sair(anterior.token, API_URL).catch(() => undefined);
    },
    [login],
  );

  const encerrarEmSegundoPlano = useCallback((m: MotivoEncerramento) => void encerrar(m), [encerrar]);
  useSessaoInvalida(login?.token ?? null, () => encerrarEmSegundoPlano('expirada'));

  async function entrarComOutraConta() {
    await cofreDeSessao()?.limpar().catch(() => undefined);
    setAviso(null);
    setRecuperacao('nenhuma');
  }

  useEffect(() => {
    let ativo = true;
    buscarSaude()
      .then((saude) => ativo && setEstado({ tipo: 'ok', saude }))
      .catch((e: unknown) => {
        if (!ativo) return;
        informarFalhaDeRede();
        setEstado({ tipo: 'erro', mensagem: e instanceof Error ? e.message : 'Falha desconhecida' });
      });
    return () => {
      ativo = false;
    };
  }, []);

  /** Na entrada a saúde aparece sempre; depois dela, só quando há problema (o rodapé já diz "Conectado"). */
  const avisosGerais = (logado: boolean) => (
    <>
      {!online && (
        <p role="status" className="estado estado--alerta faixa-rede">
          ⚠ Sem conexão: venda, pagamento, caixa e fiscal só são confirmados com a rede.{' '}
          <span className="faixa-rede__extra">O catálogo salvo e as contagens continuam disponíveis.</span>
        </p>
      )}
      <InstalarApp />
      <section aria-live="polite" className="saude">
        {estado.tipo === 'carregando' && <p>Verificando API…</p>}
        {/* A saúde é lida uma vez, no carregamento: sem conexão ela não vale mais e a faixa de rede já avisa. */}
        {estado.tipo === 'ok' && online && !(logado && estado.saude.status === 'UP' && estado.saude.banco === 'UP') && (
          <p className={`estado ${estado.saude.status === 'UP' ? 'estado--ok' : 'estado--erro'}`}>
            ✔ API: {estado.saude.status} · Banco: {estado.saude.banco}
          </p>
        )}
        {estado.tipo === 'erro' && <p className="estado estado--erro">✖ API indisponível: {estado.mensagem}</p>}
      </section>
    </>
  );

  if (login) {
    return (
      <LogoContext.Provider value={logo.url}>
      <AreaLogada
        login={login}
        online={online}
        semRevalidar={semRevalidar}
        aoFalharRede={informarFalhaDeRede}
        aoRevalidar={revalidada}
        abaInicial={retorno?.aba}
        aoMudarAba={(a) => (abaAtual.current = a)}
        aoEncerrar={encerrarEmSegundoPlano}
        avisosGerais={avisosGerais(true)}
        tema={tema}
        logo={logo}
      />
      </LogoContext.Provider>
    );
  }
  return (
    <LogoContext.Provider value={logo.url}>
    <main>
      {avisosGerais(false)}
      {recuperacao === 'verificando' ? (
        <p role="status">Verificando a sessão deste terminal…</p>
      ) : recuperacao === 'indisponivel' ? (
        <section className="entrada" aria-label="Sessão guardada">
          <p role="alert" className="estado estado--alerta">
            ⚠ Não foi possível verificar a sessão deste terminal: sem conexão com a API. Nenhum acesso é liberado até a verificação.
          </p>
          <button type="button" onClick={() => void recuperarSessao()}>
            Tentar novamente
          </button>
          <button type="button" onClick={() => void entrarComOutraConta()}>
            Entrar com outra conta
          </button>
        </section>
      ) : (
        <Entrada apiUrl={API_URL} online={online} aviso={aviso} aoEntrar={entrou} />
      )}
    </main>
    </LogoContext.Provider>
  );
}
