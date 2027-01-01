/**
 * Contratos compartilhados entre Web/PWA, Desktop e Mobile.
 * Espelham os DTOs da API (apps/api) publicados em /v3/api-docs.
 */

/** Resposta de GET /api/v1/saude. */
export interface SaudeResposta {
  status: 'UP' | 'DEGRADED';
  banco: 'UP' | 'DOWN';
}

export const CAMINHO_SAUDE = '/api/v1/saude';

/** Consulta a saúde da API. `baseUrl` vazio usa a mesma origem (proxy em dev). */
export async function consultarSaude(
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
): Promise<SaudeResposta> {
  const resposta = await fetchImpl(`${baseUrl}${CAMINHO_SAUDE}`);
  // 503 também traz corpo válido (DEGRADED); outros erros não.
  if (!resposta.ok && resposta.status !== 503) {
    throw new Error(`API respondeu ${resposta.status}`);
  }
  return (await resposta.json()) as SaudeResposta;
}

// ---------- Acesso por perfil e loja (AUTH-01) ----------

/** Permissões por ação; a API é quem as aplica. Os clientes só refletem o resultado. */
export type Permissao =
  | 'USUARIO_GERENCIAR'
  | 'PERFIL_GERENCIAR'
  | 'AUDITORIA_CONSULTAR'
  | 'AJUSTE_APROVAR'
  | 'DESCONTO_APROVAR'
  | 'ESTORNO_APROVAR'
  | 'CATALOGO_GERENCIAR'
  | 'ESTOQUE_MOVIMENTAR'
  | 'CONTAGEM_REGISTRAR'
  | 'PDV_OPERAR'
  | 'CAIXA_OPERAR'
  | 'CAIXA_AUTORIZAR'
  | 'RELATORIO_CONSULTAR'
  | 'LOJA_CONFIGURAR'
  | 'ALCADA_SUPERIOR'
  | 'COMPRA_GERENCIAR'
  | 'COMPRA_APROVAR'
  | 'CONCILIACAO_GERENCIAR'
  | 'CLIENTE_CADASTRAR'
  | 'CLIENTE_GERENCIAR'
  | 'FINANCEIRO_CONSULTAR'
  | 'FINANCEIRO_GERENCIAR'
  | 'FECHAMENTO_FINANCEIRO'
  | 'FECHAMENTO_REABRIR'
  | 'RECEBIVEL_RECEBER'
  | 'PRIVACIDADE_GERENCIAR';

/** Corpo padrão de erro da API. */
export interface ErroResposta {
  codigo: string;
  mensagem: string;
  lojas?: LojaOpcao[];
}

/** Erro HTTP da API com o código estável (CREDENCIAIS_INVALIDAS, ACESSO_NEGADO, NAO_AUTENTICADO...). */
/** Loja que o usuário pode escolher ao entrar (vem com LOJA_OBRIGATORIA). */
export interface LojaOpcao {
  id: string;
  nome: string;
}

export class ErroApi extends Error {
  constructor(
    readonly status: number,
    readonly codigo: string,
    mensagem: string,
    /** Só em LOJA_OBRIGATORIA: as lojas do usuário, já autenticado. */
    readonly lojas?: LojaOpcao[],
  ) {
    super(mensagem);
    this.name = 'ErroApi';
  }
}

export interface LoginRequisicao {
  email: string;
  senha: string;
  /** Obrigatório apenas quando o usuário tem acesso a mais de uma loja. */
  lojaId?: string;
}

/** Resposta de GET /api/v1/auth/sessao. */
export interface SessaoResposta {
  usuario: { id: string; nome: string; email: string };
  /** `fuso` é o fuso horário da loja (IANA); ausente em sessão salva por versão anterior. */
  loja: { id: string; nome: string; fuso?: string };
  perfil: { id: string; nome: string };
  permissoes: Permissao[];
}

/** Resposta de POST /api/v1/auth/login. */
export interface LoginResposta {
  token: string;
  expiraEm: string;
  sessao: SessaoResposta;
}

export const CAMINHO_AUTH = '/api/v1/auth';

async function lerJson<T>(resposta: Response): Promise<T> {
  if (!resposta.ok) {
    let erro: Partial<ErroResposta> = {};
    try {
      erro = (await resposta.json()) as ErroResposta;
    } catch {
      // corpo vazio ou não JSON
    }
    throw new ErroApi(resposta.status, erro.codigo ?? 'ERRO', erro.mensagem ?? `API respondeu ${resposta.status}`, Array.isArray(erro.lojas) ? erro.lojas : undefined);
  }
  return (await resposta.json()) as T;
}

/** Login inicial: exige a API online. Guarde o token apenas em memória ou armazenamento seguro do canal. */
export async function entrar(
  dados: LoginRequisicao,
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
): Promise<LoginResposta> {
  const resposta = await fetchImpl(`${baseUrl}${CAMINHO_AUTH}/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(dados),
  });
  return lerJson<LoginResposta>(resposta);
}

/** Revalida a sessão (ex.: ao reconectar) e devolve perfil e permissões atuais. */
export async function consultarSessao(
  token: string,
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
): Promise<SessaoResposta> {
  const resposta = await fetchImpl(`${baseUrl}${CAMINHO_AUTH}/sessao`, {
    headers: { Authorization: `Bearer ${token}` },
  });
  return lerJson<SessaoResposta>(resposta);
}

/** Encerra a sessão no servidor. */
export async function sair(token: string, baseUrl = '', fetchImpl: typeof fetch = fetch): Promise<void> {
  const resposta = await fetchImpl(`${baseUrl}${CAMINHO_AUTH}/logout`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${token}` },
  });
  if (!resposta.ok) await lerJson<never>(resposta);
}

/** Troca a própria senha; a sessão atual continua e as outras do usuário são encerradas. */
export async function trocarSenha(
  token: string,
  dados: { senhaAtual: string; novaSenha: string },
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
): Promise<void> {
  const resposta = await fetchImpl(`${baseUrl}${CAMINHO_AUTH}/senha`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
    body: JSON.stringify(dados),
  });
  if (!resposta.ok) await lerJson<never>(resposta);
}

/** Atalho para a interface: a permissão só habilita o controle; a API decide de fato. */
export function temPermissao(sessao: Pick<SessaoResposta, 'permissoes'>, permissao: Permissao): boolean {
  return sessao.permissoes.includes(permissao);
}

// ---------- Login e sessão nos clientes (AUTH-02) ----------

/** Situações de falha de acesso que os quatro canais tratam do mesmo jeito. */
export type TipoFalhaDeAcesso =
  | 'credenciais' // e-mail ou senha inválidos (ou conta bloqueada: a API responde igual de propósito)
  | 'loja-obrigatoria' // o usuário tem mais de uma loja: pedir a loja e repetir
  | 'sem-acesso' // autenticado, mas sem vínculo ou permissão (403): a sessão é mantida
  | 'sessao-invalida' // sessão expirada ou revogada (401 fora do login): pedir nova entrada
  | 'offline' // sem rede: o primeiro login exige a API
  | 'api-indisponivel' // a API respondeu 5xx ou não está acessível
  | 'outro';

export interface FalhaDeAcesso {
  tipo: TipoFalhaDeAcesso;
  /** Texto pronto para a tela, sem detalhes técnicos, credenciais ou tokens. */
  mensagem: string;
  /** Lojas para escolher, quando a API as informa (tipo 'loja-obrigatoria'). */
  lojas?: LojaOpcao[];
  /** Verdadeiro quando tentar de novo pode resolver (rede e API), sem apagar o que o usuário digitou. */
  podeTentarDeNovo: boolean;
}

/** Falha de transporte (fetch sem resposta). O React Native e os navegadores lançam TypeError; o Electron também. */
export function ehFalhaDeRedeDeAcesso(e: unknown): boolean {
  return e instanceof TypeError || (e instanceof Error && /network|fetch|rede|failed to fetch/i.test(e.message) && !(e instanceof ErroApi));
}

/**
 * Traduz o erro de uma chamada de acesso (login, revalidação ou operação protegida) em estado de tela. `noLogin`
 * distingue o 401 de credenciais inválidas do 401 de sessão expirada. Nunca devolve o texto bruto de falhas de
 * transporte, que pode citar endereços internos.
 */
export function classificarFalhaDeAcesso(e: unknown, opcoes: { noLogin?: boolean; online?: boolean } = {}): FalhaDeAcesso {
  if (opcoes.online === false) {
    return {
      tipo: 'offline',
      mensagem: 'Sem conexão. O primeiro acesso exige a API: conecte-se à rede e tente de novo.',
      podeTentarDeNovo: true,
    };
  }
  if (e instanceof ErroApi) {
    if (e.codigo === 'LOJA_OBRIGATORIA') {
      return { tipo: 'loja-obrigatoria', mensagem: 'Seu usuário tem acesso a mais de uma loja. Escolha a loja para entrar.', ...(e.lojas?.length ? { lojas: e.lojas } : {}), podeTentarDeNovo: false };
    }
    if (opcoes.noLogin && (e.status === 401 || e.codigo === 'CREDENCIAIS_INVALIDAS')) {
      return { tipo: 'credenciais', mensagem: 'E-mail ou senha inválidos.', podeTentarDeNovo: false };
    }
    if (e.status === 401) {
      return { tipo: 'sessao-invalida', mensagem: 'Sua sessão expirou ou foi revogada. Entre novamente.', podeTentarDeNovo: false };
    }
    if (e.status === 403) {
      return {
        tipo: 'sem-acesso',
        mensagem: opcoes.noLogin
          ? 'Este usuário não tem acesso à loja informada.'
          : 'Acesso negado: seu perfil não tem permissão para esta ação. A sessão continua ativa.',
        podeTentarDeNovo: false,
      };
    }
    if (e.status >= 500) {
      return { tipo: 'api-indisponivel', mensagem: 'A API está indisponível no momento. Tente de novo em instantes.', podeTentarDeNovo: true };
    }
    return { tipo: 'outro', mensagem: e.message, podeTentarDeNovo: false };
  }
  if (ehFalhaDeRedeDeAcesso(e)) {
    return {
      tipo: 'api-indisponivel',
      mensagem: 'Não foi possível falar com a API. Verifique a rede e tente de novo; nenhum acesso é liberado sem a verificação.',
      podeTentarDeNovo: true,
    };
  }
  return { tipo: 'outro', mensagem: 'Não foi possível concluir a operação. Tente de novo.', podeTentarDeNovo: true };
}

// ---------- Catálogo: produtos, códigos e preços (CAT-01) ----------

export type Unidade = 'UN' | 'KG' | 'G' | 'L' | 'ML' | 'CX' | 'PCT';

export interface CodigoProduto {
  id: string;
  codigo: string;
}

/** Produto da loja da sessão. `preco` é o vigente, em reais com 2 casas. */
export interface Produto {
  id: string;
  sku: string;
  descricao: string;
  unidade: Unidade;
  preco: number;
  ativo: boolean;
  codigos: CodigoProduto[];
  /** Vendido por peso e identificado na etiqueta da balança (CAT-02). */
  pesavel?: boolean;
  /** Código de balança (PLU) sem zeros à esquerda; só em produto pesável. */
  codigoBalanca?: string | null;
  /** Opcionais: catálogos guardados offline antes da CAT-02 não os trazem. */
  embalagens?: EmbalagemProduto[];
  categoria?: string | null;
}

/** Caixa ou pacote: `fator` é quanto da unidade de venda do produto cabe nela. */
export interface EmbalagemProduto {
  id: string;
  nome: string;
  tipo: 'CX' | 'PCT';
  fator: number;
  ativo: boolean;
}

export interface DadosEmbalagem {
  nome: string;
  tipo: 'CX' | 'PCT';
  fator: number;
  ativo?: boolean;
}

export interface PrecoHistorico {
  id: string;
  preco: number;
  vigenteDe: string;
  /** Ausente no preço vigente. */
  vigenteAte?: string | null;
  operadorId?: string | null;
  motivo?: string | null;
}

export interface NovoProduto {
  sku: string;
  descricao: string;
  unidade: Unidade;
  preco: number;
  codigos?: string[];
  pesavel?: boolean;
  codigoBalanca?: string;
  categoria?: string;
}

export type FiltroEstoque = 'BAIXO' | 'ESGOTADO';
export type OrdemProdutos = 'DESCRICAO' | 'PRECO' | 'SALDO';

export interface BuscaProdutos {
  q?: string;
  incluirInativos?: boolean;
  categoria?: string;
  /** Filtro e ordem por estoque exigem permissão de consulta de saldo. */
  estoque?: FiltroEstoque;
  ordem?: OrdemProdutos;
  limite?: number;
  deslocamento?: number;
}

/** Cliente HTTP do catálogo. A API valida loja e permissão; os métodos só repassam o token da sessão. */
export function clienteCatalogo(
  lojaId: string,
  token: string,
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
) {
  const raiz = `${baseUrl}/api/v1/lojas/${encodeURIComponent(lojaId)}/produtos`;
  const chamar = async <T>(caminho: string, metodo = 'GET', corpo?: unknown): Promise<T> =>
    lerJson<T>(
      await fetchImpl(`${raiz}${caminho}`, {
        method: metodo,
        headers: {
          Authorization: `Bearer ${token}`,
          ...(corpo === undefined ? {} : { 'Content-Type': 'application/json' }),
        },
        ...(corpo === undefined ? {} : { body: JSON.stringify(corpo) }),
      }),
    );
  const id = encodeURIComponent;

  return {
    buscar(filtro: BuscaProdutos = {}): Promise<Produto[]> {
      const p = new URLSearchParams();
      if (filtro.q) p.set('q', filtro.q);
      if (filtro.incluirInativos) p.set('incluirInativos', 'true');
      if (filtro.estoque) p.set('estoque', filtro.estoque);
      if (filtro.ordem) p.set('ordem', filtro.ordem);
      if (filtro.categoria) p.set('categoria', filtro.categoria);
      if (filtro.limite !== undefined) p.set('limite', String(filtro.limite));
      if (filtro.deslocamento !== undefined) p.set('deslocamento', String(filtro.deslocamento));
      const qs = p.toString();
      return chamar<Produto[]>(qs ? `?${qs}` : '');
    },
    /** Quantos produtos o mesmo filtro de `buscar` alcança, para mostrar o total além da página. */
    categorias: () => chamar<string[]>('/categorias'),
    resumo(filtro: Pick<BuscaProdutos, 'q' | 'incluirInativos' | 'estoque' | 'categoria'> = {}) {
      const p = new URLSearchParams();
      if (filtro.q) p.set('q', filtro.q);
      if (filtro.incluirInativos) p.set('incluirInativos', 'true');
      if (filtro.estoque) p.set('estoque', filtro.estoque);
      if (filtro.categoria) p.set('categoria', filtro.categoria);
      const qs = p.toString();
      return chamar<{ total: number }>(`/resumo${qs ? `?${qs}` : ''}`);
    },
    /** Busca exata por código de barras ou SKU; rejeita com ErroApi 404 se não existir. */
    porCodigo: (codigo: string) => chamar<Produto>(`/codigo/${id(codigo)}`),
    obter: (produtoId: string) => chamar<Produto>(`/${id(produtoId)}`),
    criar: (produto: NovoProduto) => chamar<Produto>('', 'POST', produto),
    atualizar: (produtoId: string, dados: { descricao: string; unidade: Unidade; ativo: boolean; pesavel?: boolean; codigoBalanca?: string; categoria?: string }) =>
      chamar<Produto>(`/${id(produtoId)}`, 'PUT', dados),
    alterarPreco: (produtoId: string, preco: number, motivo?: string) =>
      chamar<Produto>(`/${id(produtoId)}/preco`, 'PUT', { preco, motivo }),
    historicoPrecos: (produtoId: string) => chamar<PrecoHistorico[]>(`/${id(produtoId)}/precos`),
    adicionarCodigo: (produtoId: string, codigo: string) =>
      chamar<Produto>(`/${id(produtoId)}/codigos`, 'POST', { codigo }),
    removerCodigo: (produtoId: string, codigoId: string) =>
      chamar<Produto>(`/${id(produtoId)}/codigos/${id(codigoId)}`, 'DELETE'),
    adicionarEmbalagem: (produtoId: string, dados: DadosEmbalagem) =>
      chamar<Produto>(`/${id(produtoId)}/embalagens`, 'POST', dados),
    alterarEmbalagem: (produtoId: string, embalagemId: string, dados: DadosEmbalagem) =>
      chamar<Produto>(`/${id(produtoId)}/embalagens/${id(embalagemId)}`, 'PUT', dados),
  };
}

// ---------- Gestão de usuários e perfis (AUTH-01) ----------

/** Permissão do catálogo de acesso da API (`GET /permissoes`): o código é estável; a descrição é para a tela. */
export interface PermissaoDescrita {
  codigo: string;
  descricao: string;
}

export interface UsuarioDaLoja {
  id: string;
  nome: string | null;
  email: string;
  perfilId: string;
  perfilNome: string;
  ativo: boolean;
}

export interface PerfilDaLoja {
  id: string;
  nome: string;
  padrao: boolean;
  /** O Administrador é protegido: a API recusa alterá-lo. */
  protegido: boolean;
  permissoes: string[];
}

export interface NovoUsuarioDaLoja {
  nome?: string;
  email: string;
  /** De 10 a 72 caracteres; só para usuário novo. Quem já existe é apenas vinculado à loja. */
  senhaInicial?: string;
  perfilId: string;
}

/** Registro da trilha de auditoria (`GET /lojas/{id}/auditoria`). Nunca traz senha, token nem hash. */
export interface RegistroAuditoria {
  id: string;
  lojaId: string | null;
  operadorId: string | null;
  operadorNome: string | null;
  operadorEmail: string | null;
  acao: string;
  /** Tipo do alvo da ação (USUARIO, PERFIL, VENDA...): é o "módulo" do filtro. */
  alvoTipo: string | null;
  alvoId: string | null;
  detalhe: string | null;
  requisicaoId: string | null;
  criadaEm: string;
}

/** Filtros opcionais; `de` inclusive e `ate` exclusivo, em ISO-8601. */
export interface FiltroAuditoria {
  operadorId?: string;
  acao?: string;
  modulo?: string;
  de?: string;
  ate?: string;
  limite?: number;
  deslocamento?: number;
}

/**
 * Cliente HTTP da gestão de acesso. Usuários exigem USUARIO_GERENCIAR; perfis, PERFIL_GERENCIAR. A API só deixa
 * conceder permissões que o próprio operador tem e nunca deixa a loja sem administrador.
 */
export function clienteGestaoAcesso(lojaId: string, token: string, baseUrl = '', fetchImpl: typeof fetch = fetch) {
  const raiz = `${baseUrl}/api/v1`;
  const loja = `/lojas/${encodeURIComponent(lojaId)}`;
  const enviar = (caminho: string, metodo: string, corpo?: unknown) =>
    fetchImpl(`${raiz}${caminho}`, {
      method: metodo,
      headers: { Authorization: `Bearer ${token}`, ...(corpo === undefined ? {} : { 'Content-Type': 'application/json' }) },
      ...(corpo === undefined ? {} : { body: JSON.stringify(corpo) }),
    });
  const chamar = async <T>(caminho: string, metodo = 'GET', corpo?: unknown): Promise<T> => lerJson<T>(await enviar(caminho, metodo, corpo));
  const id = encodeURIComponent;
  return {
    permissoes: () => chamar<PermissaoDescrita[]>('/permissoes'),
    usuarios: () => chamar<UsuarioDaLoja[]>(`${loja}/usuarios`),
    vincular: (usuario: NovoUsuarioDaLoja) => chamar<UsuarioDaLoja>(`${loja}/usuarios`, 'POST', usuario),
    alterarPerfil: (usuarioId: string, perfilId: string) => chamar<UsuarioDaLoja>(`${loja}/usuarios/${id(usuarioId)}/perfil`, 'PUT', { perfilId }),
    /** Revoga o acesso e encerra as sessões do usuário (204, sem corpo). */
    async revogar(usuarioId: string): Promise<void> {
      const resposta = await enviar(`${loja}/usuarios/${id(usuarioId)}`, 'DELETE');
      if (!resposta.ok) await lerJson<never>(resposta);
    },
    /** Redefine a senha de outro usuário e encerra as sessões dele (204, sem corpo). */
    async redefinirSenha(usuarioId: string, novaSenha: string): Promise<void> {
      const resposta = await enviar(`${loja}/usuarios/${id(usuarioId)}/senha`, 'PUT', { novaSenha });
      if (!resposta.ok) await lerJson<never>(resposta);
    },
    perfis: () => chamar<PerfilDaLoja[]>(`${loja}/perfis`),
    criarPerfil: (perfil: { nome: string; permissoes: string[] }) => chamar<PerfilDaLoja>(`${loja}/perfis`, 'POST', perfil),
    atualizarPerfil: (perfilId: string, perfil: { nome: string; permissoes: string[] }) => chamar<PerfilDaLoja>(`${loja}/perfis/${id(perfilId)}`, 'PUT', perfil),
    /** Trilha de auditoria da loja (AUDITORIA_CONSULTAR), mais recentes primeiro. */
    auditoria: (filtro: FiltroAuditoria = {}) => {
      const consulta = new URLSearchParams();
      for (const [chave, valor] of Object.entries(filtro)) if (valor !== undefined && valor !== '') consulta.set(chave, String(valor));
      const texto = consulta.toString();
      return chamar<RegistroAuditoria[]>(`${loja}/auditoria${texto ? `?${texto}` : ''}`);
    },
  };
}

// ---------- Promoções (CAT-03) ----------

export type TipoPromocao = 'PERCENTUAL' | 'PRECO_FIXO';
export type SituacaoPromocao = 'AGENDADA' | 'VIGENTE' | 'ENCERRADA' | 'CANCELADA';

/**
 * Promoção da loja. PERCENTUAL: `valor` é o % sobre o valor da linha. PRECO_FIXO: `valor` é o preço unitário
 * promocional. Vale em `inicio <= instante < fim` (fim exclusivo) e, se encerrada antes, só para instantes anteriores
 * a `encerradaEm`. Prioridade 1 vence; regra acumulável só soma com outras acumuláveis.
 */
export interface Promocao {
  id: string;
  nome: string;
  tipo: TipoPromocao;
  valor: number;
  quantidadeMinima: number;
  prioridade: number;
  acumulavel: boolean;
  inicio: string;
  fim: string;
  encerradaEm?: string | null;
  motivoEncerramento?: string | null;
  situacao: SituacaoPromocao;
  produtoIds: string[];
  criadaPor: string;
  criadaEm: string;
}

export interface NovaPromocao {
  nome: string;
  tipo: TipoPromocao;
  valor: number;
  /** Padrão 1. */
  quantidadeMinima?: number;
  /** De 1 (maior) a 999. Padrão 100. */
  prioridade?: number;
  /** Padrão falso. */
  acumulavel?: boolean;
  /** Não pode ser anterior a agora: promoção não vale retroativamente. */
  inicio: string;
  fim: string;
  produtoIds: string[];
}

/** Regra aplicada a uma linha de venda, como ficou gravada na hora da venda (preço aplicado e origem). */
export interface AplicacaoPromocaoRegistrada {
  promocaoId: string;
  ordem: number;
  nome: string;
  tipo: TipoPromocao;
  valorRegra: number;
  quantidadeMinima: number;
  prioridade: number;
  acumulavel: boolean;
  desconto: number;
}

export interface FiltroPromocoes {
  situacao?: SituacaoPromocao;
  produtoId?: string;
  limite?: number;
  deslocamento?: number;
}

/**
 * Cliente HTTP das promoções. Cadastrar, editar e encerrar exige CATALOGO_GERENCIAR; consultar e `paraPdv` aceitam
 * as permissões de leitura do catálogo e do PDV. Erros: PROMOCAO_INICIO_NO_PASSADO, PROMOCAO_FIM_NO_PASSADO,
 * PROMOCAO_JA_INICIADA, PROMOCAO_JA_ENCERRADA, PROMOCAO_NAO_ENCONTRADA, PRODUTO_NAO_ENCONTRADO.
 */
export function clientePromocoes(
  lojaId: string,
  token: string,
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
) {
  const raiz = `${baseUrl}/api/v1/lojas/${encodeURIComponent(lojaId)}/promocoes`;
  const chamar = async <T>(caminho: string, metodo = 'GET', corpo?: unknown): Promise<T> =>
    lerJson<T>(
      await fetchImpl(`${raiz}${caminho}`, {
        method: metodo,
        headers: {
          Authorization: `Bearer ${token}`,
          ...(corpo === undefined ? {} : { 'Content-Type': 'application/json' }),
        },
        ...(corpo === undefined ? {} : { body: JSON.stringify(corpo) }),
      }),
    );
  const id = encodeURIComponent;

  return {
    listar(filtro: FiltroPromocoes = {}): Promise<Promocao[]> {
      const p = new URLSearchParams();
      if (filtro.situacao) p.set('situacao', filtro.situacao);
      if (filtro.produtoId) p.set('produtoId', filtro.produtoId);
      if (filtro.limite !== undefined) p.set('limite', String(filtro.limite));
      if (filtro.deslocamento !== undefined) p.set('deslocamento', String(filtro.deslocamento));
      const qs = p.toString();
      return chamar<Promocao[]>(qs ? `?${qs}` : '');
    },
    /** Vigentes e agendadas ainda não encerradas: o PDV guarda a lista e avalia pelo relógio quando está sem rede. */
    paraPdv: () => chamar<Promocao[]>('/pdv'),
    obter: (promocaoId: string) => chamar<Promocao>(`/${id(promocaoId)}`),
    criar: (dados: NovaPromocao) => chamar<Promocao>('', 'POST', dados),
    /** Só antes do início; depois, encerre e cadastre outra. */
    atualizar: (promocaoId: string, dados: NovaPromocao) => chamar<Promocao>(`/${id(promocaoId)}`, 'PUT', dados),
    /** Encerra a vigente agora ou cancela a agendada. Vendas e devoluções já feitas não mudam. */
    encerrar: (promocaoId: string, motivo: string) =>
      chamar<Promocao>(`/${id(promocaoId)}/encerramento`, 'POST', { motivo }),
  };
}

/** Regra mínima que o cálculo precisa (subconjunto de `Promocao`). */
export type RegraPromocao = Pick<
  Promocao,
  'id' | 'nome' | 'tipo' | 'valor' | 'quantidadeMinima' | 'prioridade' | 'acumulavel' | 'inicio' | 'fim' | 'criadaEm'
> & { encerradaEm?: string | null };

export interface PromocaoAplicadaCalculo {
  promocaoId: string;
  nome: string;
  ordem: number;
  descontoCentavos: number;
}

export interface ResultadoPromocoes {
  brutoCentavos: number;
  descontoCentavos: number;
  totalCentavos: number;
  aplicadas: PromocaoAplicadaCalculo[];
}

export function promocaoVigente(r: Pick<RegraPromocao, 'inicio' | 'fim' | 'encerradaEm'>, instante: Date | number): boolean {
  const t = typeof instante === 'number' ? instante : instante.getTime();
  return (
    t >= Date.parse(r.inicio) && t < Date.parse(r.fim) && (r.encerradaEm == null || t < Date.parse(r.encerradaEm))
  );
}

/** Meio para cima, só para valores não negativos (a mesma regra do arredondamento da API). */
function dividirArredondando(numerador: number, divisor: number): number {
  return Math.floor((numerador + divisor / 2) / divisor);
}

/** Valor da linha sem promoção: quantidade (em milésimos) x preço (em centavos), em centavos. */
export function brutoDaLinhaCentavos(precoCentavos: number, quantidadeMilesimos: number): number {
  return dividirArredondando(precoCentavos * quantidadeMilesimos, 1000);
}

function descontoDaRegra(r: RegraPromocao, valorLinhaCentavos: number, quantidadeMilesimos: number): number {
  let d: number;
  if (r.tipo === 'PERCENTUAL') {
    d = dividirArredondando(valorLinhaCentavos * Math.round(r.valor * 100), 10000);
  } else {
    d = valorLinhaCentavos - dividirArredondando(Math.round(r.valor * 100) * quantidadeMilesimos, 1000);
  }
  return d <= 0 ? 0 : Math.min(d, valorLinhaCentavos);
}

/**
 * Mesma regra de preço da API (a API é quem decide e reconfere na venda): vigência, quantidade mínima, prioridade
 * (menor número vence; empate vai ao maior desconto, depois à regra mais antiga e ao id), acúmulo em sequência sobre o
 * valor já reduzido e arredondamento de 2 casas, meio para cima. Em centavos e milésimos, sem ponto flutuante.
 */
export function avaliarPromocoes(
  precoCentavos: number,
  quantidadeMilesimos: number,
  regras: readonly RegraPromocao[],
  instante: Date | number,
): ResultadoPromocoes {
  const bruto = brutoDaLinhaCentavos(precoCentavos, quantidadeMilesimos);
  const candidatas = regras
    .filter(
      (r) =>
        promocaoVigente(r, instante) &&
        quantidadeMilesimos >= Math.round(r.quantidadeMinima * 1000) &&
        descontoDaRegra(r, bruto, quantidadeMilesimos) > 0,
    )
    .map((r) => ({ r, sobreBruto: descontoDaRegra(r, bruto, quantidadeMilesimos) }))
    .sort(
      (a, b) =>
        a.r.prioridade - b.r.prioridade ||
        b.sobreBruto - a.sobreBruto ||
        Date.parse(a.r.criadaEm) - Date.parse(b.r.criadaEm) ||
        (a.r.id < b.r.id ? -1 : a.r.id > b.r.id ? 1 : 0),
    );
  let corrente = bruto;
  let todasAcumulaveis = true;
  const aplicadas: PromocaoAplicadaCalculo[] = [];
  for (const { r } of candidatas) {
    if (aplicadas.length > 0 && !(todasAcumulaveis && r.acumulavel)) continue;
    const d = descontoDaRegra(r, corrente, quantidadeMilesimos);
    if (d <= 0) continue;
    corrente -= d;
    todasAcumulaveis = todasAcumulaveis && r.acumulavel;
    aplicadas.push({ promocaoId: r.id, nome: r.nome, ordem: aplicadas.length + 1, descontoCentavos: d });
  }
  return { brutoCentavos: bruto, descontoCentavos: bruto - corrente, totalCentavos: corrente, aplicadas };
}

// ---------- Balança: perfis de etiqueta e leitura (CAT-02) ----------

export interface PerfilBalanca {
  id: string;
  nome: string;
  equipamento: string;
  prefixo: string;
  tamanhoCodigo: number;
  tamanhoValor: number;
  tipoValor: 'PESO' | 'TOTAL';
  unidadePeso?: 'KG' | 'G' | null;
  casasValor: number;
  digitoEan: boolean;
  ativo: boolean;
}

export type NovoPerfilBalanca = Omit<PerfilBalanca, 'id' | 'digitoEan' | 'ativo'> & {
  digitoEan?: boolean;
  ativo?: boolean;
};

/** Etiqueta interpretada. Venda `quantidade` pelo PDV: o total é quantidade x preço, arredondado a 2 casas. */
export interface LeituraEtiqueta {
  perfilId: string;
  equipamento: string;
  produto: Produto;
  quantidade: number;
  precoUnitario: number;
  total: number;
  /** Só quando a etiqueta traz o total impresso. */
  totalEtiqueta?: number | null;
  /** Total impresso menos total calculado, em centavos (etiqueta com total). */
  diferencaCentavos?: number | null;
  saldo: number;
  saldoSuficiente: boolean;
}

/**
 * Cliente da balança. `interpretarEtiqueta` rejeita com ErroApi 404 `ETIQUETA_NAO_RECONHECIDA` quando o código não
 * é de etiqueta: o PDV deve então buscá-lo como código de barras comum.
 */
export function clienteBalanca(
  lojaId: string,
  token: string,
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
) {
  const raiz = `${baseUrl}/api/v1/lojas/${encodeURIComponent(lojaId)}/balanca`;
  const chamar = async <T>(caminho: string, metodo = 'GET', corpo?: unknown): Promise<T> =>
    lerJson<T>(
      await fetchImpl(`${raiz}${caminho}`, {
        method: metodo,
        headers: {
          Authorization: `Bearer ${token}`,
          ...(corpo === undefined ? {} : { 'Content-Type': 'application/json' }),
        },
        ...(corpo === undefined ? {} : { body: JSON.stringify(corpo) }),
      }),
    );

  return {
    perfis: () => chamar<PerfilBalanca[]>('/perfis'),
    criarPerfil: (perfil: NovoPerfilBalanca) => chamar<PerfilBalanca>('/perfis', 'POST', perfil),
    alterarPerfil: (perfilId: string, perfil: NovoPerfilBalanca) =>
      chamar<PerfilBalanca>(`/perfis/${encodeURIComponent(perfilId)}`, 'PUT', perfil),
    interpretarEtiqueta: (codigo: string) =>
      chamar<LeituraEtiqueta>('/etiquetas/interpretar', 'POST', { codigo }),
  };
}

// ---------- Estoque: recebimentos, saldo e movimentos (EST-01) ----------

export interface Fornecedor {
  id: string;
  nome: string;
  documento?: string | null;
  ativo: boolean;
  contato?: string | null;
  telefone?: string | null;
  email?: string | null;
  observacao?: string | null;
}

/** Dados editáveis do fornecedor (COM-01). Nome é único na loja, sem diferenciar maiúsculas. */
export interface DadosFornecedor {
  nome: string;
  documento?: string;
  contato?: string;
  telefone?: string;
  email?: string;
  observacao?: string;
  /** Só na alteração; omitido mantém ativo. Fornecedor inativo não recebe novos pedidos. */
  ativo?: boolean;
}

/** Item do recebimento. Quantidade com até 3 casas (inteira para UN, CX e PCT); custo com até 4 casas. */
export interface ItemRecebimentoEntrada {
  produtoId: string;
  quantidade: number;
  custoUnitario: number;
  lote?: string;
  /** Data ISO (AAAA-MM-DD). */
  validade?: string;
  /**
   * Recebimento por caixa ou pacote: `quantidade` passa a ser o número de embalagens e `custoUnitario` o custo de
   * uma embalagem. A API converte pelo fator para a unidade de venda e guarda o fator usado.
   */
  embalagemId?: string;
}

export interface NovoRecebimento {
  /**
   * Gere uma vez por recebimento (ex.: UUID) e reutilize no reenvio: a mesma chave nunca cria
   * uma segunda entrada. Persista-a junto da operação pendente, inclusive offline.
   */
  chaveOperacao: string;
  fornecedorId?: string;
  documentoRef?: string;
  observacao?: string;
  itens: ItemRecebimentoEntrada[];
}

export interface ItemRecebimento {
  id: string;
  produtoId: string;
  sku: string;
  descricao: string;
  quantidade: number;
  custoUnitario: number;
  lote?: string | null;
  validade?: string | null;
  /** Presentes quando o item veio de uma entrega de pedido de compra. */
  pedidoItemId?: string | null;
  /** QUANTIDADE, CUSTO ou ambos separados por vírgula. */
  divergencia?: string | null;
  justificativa?: string | null;
  /** Presente quando o item foi recebido por embalagem; `quantidade` e `custoUnitario` já estão na unidade de venda. */
  embalagem?: ConversaoEmbalagem | null;
}

export interface ConversaoEmbalagem {
  embalagemId: string;
  nome: string;
  tipo: 'CX' | 'PCT';
  quantidadeEmbalagens: number;
  /** Fator vigente no recebimento; mudanças posteriores não o alteram. */
  fator: number;
  custoEmbalagem: number;
  quantidadeBase: number;
}

export interface Recebimento {
  id: string;
  chaveOperacao: string;
  fornecedorId?: string | null;
  fornecedorNome?: string | null;
  documentoRef?: string | null;
  observacao?: string | null;
  operadorId: string;
  confirmadoEm: string;
  pedidoCompraId?: string | null;
  itens: ItemRecebimento[];
}

export interface SaldoEstoque {
  produtoId: string;
  sku: string;
  descricao: string;
  unidade: Unidade;
  quantidade: number;
  /** Zero quando a loja não definiu mínimo para o produto. */
  estoqueMinimo: number;
  /** Ausente quando o produto ainda não teve movimento. */
  atualizadoEm?: string | null;
}

export type TipoMovimentoEstoque =
  | 'ENTRADA_RECEBIMENTO'
  | 'VENDA'
  | 'DEVOLUCAO_CLIENTE'
  | 'PERDA'
  | 'AJUSTE'
  | 'CARGA_INICIAL';

export interface MovimentoEstoque {
  id: string;
  produtoId: string;
  tipo: TipoMovimentoEstoque;
  /** Com sinal: entradas positivas, saídas negativas. */
  quantidade: number;
  origemTipo: string;
  origemId: string;
  operadorId: string;
  criadoEm: string;
}

// ---------- Estoque: contagem, perdas e ajustes (EST-02) ----------

export type TipoAjusteEstoque = 'CONTAGEM' | 'PERDA' | 'AJUSTE';
export type StatusAjusteEstoque = 'PENDENTE' | 'APROVADO' | 'REJEITADO' | 'SEM_DIVERGENCIA';

export interface NovoAjusteEstoque {
  /** Gere uma vez por pedido (ex.: UUID) e reutilize no reenvio, inclusive da fila offline de contagens. */
  chaveOperacao: string;
  tipo: TipoAjusteEstoque;
  produtoId: string;
  /**
   * CONTAGEM: quantidade física encontrada (zero ou mais). PERDA: quantidade perdida (maior que zero).
   * AJUSTE: variação com sinal, diferente de zero. Até 3 casas (inteira para UN, CX e PCT).
   */
  quantidade: number;
  /** De 3 a 200 caracteres. */
  motivo: string;
}

export interface AjusteEstoque {
  id: string;
  chaveOperacao: string;
  tipo: TipoAjusteEstoque;
  status: StatusAjusteEstoque;
  produtoId: string;
  sku: string;
  descricao: string;
  unidade: Unidade;
  /** Saldo do sistema no instante do registro. */
  saldoSistema: number;
  quantidadeContada?: number | null;
  /** Com sinal; é o que a aprovação soma ao saldo atual (contagem: contada menos saldoSistema). */
  variacao: number;
  /** Saldo no momento da consulta, para o aprovador ver o que mudou desde o registro. */
  saldoAtual: number;
  motivo: string;
  solicitanteId: string;
  /** Nome de quem pediu o ajuste (a API resolve o cadastro). */
  solicitanteNome?: string | null;
  /** Regra da alçada guardada no registro: aprovar exige a permissão ALCADA_SUPERIOR. */
  exigeAlcadaSuperior?: boolean;
  criadoEm: string;
  decisorId?: string | null;
  decididoEm?: string | null;
  decisaoMotivo?: string | null;
  /** Presente quando aprovado: o movimento do razão gerado pela aprovação. */
  movimentoId?: string | null;
}

// ---------- Estoque: validade, perdas e reposição (EST-03) ----------

/** SEM_VALIDADE (lote sem data), VENCIDO, A_VENCER (dentro dos dias de alerta da loja) ou VALIDO. */
export type SituacaoLote = 'SEM_VALIDADE' | 'VENCIDO' | 'A_VENCER' | 'VALIDO';

/** Lote rastreável: cada item recebido com lote ou validade cria um lote com saldo próprio. */
export interface LoteEstoque {
  id: string;
  produtoId: string;
  sku: string;
  descricao: string;
  lote?: string | null;
  /** Data (AAAA-MM-DD) até a qual o lote vale. */
  validade?: string | null;
  quantidadeInicial: number;
  quantidade: number;
  situacao: SituacaoLote;
  /** Negativo quando já venceu; nulo sem validade. */
  diasParaVencer?: number | null;
  recebimentoItemId: string;
  criadoEm: string;
}

/** Quanto do movimento entrou (positivo) ou saiu (negativo) do lote. */
export interface MovimentoLote {
  movimentoId: string;
  tipo: TipoMovimentoEstoque;
  quantidade: number;
  origemTipo: string;
  origemId: string;
  operadorId: string;
  criadoEm: string;
}

export interface RetiradaSugerida {
  loteId: string;
  lote?: string | null;
  validade?: string | null;
  quantidade: number;
}

/** De onde tirar a quantidade: lotes pelo primeiro vencimento, sem os vencidos quando a política bloqueia. */
export interface SugestaoSaida {
  produtoId: string;
  quantidade: number;
  bloquearVencido: boolean;
  retiradas: RetiradaSugerida[];
  /** Estoque do produto que não pertence a lote algum. */
  semLote: number;
  /** Quanto está parado em lotes vencidos (e não entra na sugestão). */
  vencidoBloqueado: number;
  /** Falso quando lotes e estoque sem lote não cobrem a quantidade. */
  completa: boolean;
}

export type MotivoPerda = 'VENCIMENTO' | 'AVARIA' | 'QUEBRA' | 'EXTRAVIO' | 'OUTRO';

export interface NovaPerda {
  /** Gere uma vez por perda (ex.: UUID) e reutilize no reenvio: a mesma chave nunca baixa duas vezes. */
  chaveOperacao: string;
  produtoId: string;
  /** Sem lote, a perda sai pelo primeiro vencimento. VENCIMENTO exige lote já vencido. */
  loteId?: string;
  /** Maior que zero, até 3 casas (inteira para UN, CX e PCT); nunca passa do saldo. */
  quantidade: number;
  motivo: MotivoPerda;
  /** Obrigatória (3+ caracteres) para EXTRAVIO e OUTRO. */
  observacao?: string;
}

export interface PerdaEstoque {
  id: string;
  chaveOperacao: string;
  produtoId: string;
  sku: string;
  descricao: string;
  loteId?: string | null;
  lote?: string | null;
  quantidade: number;
  motivo: MotivoPerda;
  observacao?: string | null;
  /** O movimento PERDA gerado no razão. */
  movimentoId: string;
  operadorId: string;
  criadoEm: string;
}

export interface PoliticaProdutoEstoque {
  produtoId: string;
  /** Zero desliga o alerta de reposição do produto. */
  estoqueMinimo: number;
  /** Com verdadeiro, o recebimento exige a validade do item. */
  controlaValidade: boolean;
  atualizadoEm?: string | null;
}

export interface PoliticaValidade {
  /** Com verdadeiro (padrão), a venda não tira lote vencido (409 ITEM_VENCIDO). */
  bloquearVencido: boolean;
  /** Quantos dias antes do vencimento o lote entra no alerta. Padrão 7. */
  diasAlerta: number;
  atualizadaEm?: string | null;
}

export interface ItemAbaixoDoMinimo {
  produtoId: string;
  sku: string;
  descricao: string;
  unidade: Unidade;
  saldo: number;
  estoqueMinimo: number;
  falta: number;
  /** O que ainda falta chegar de pedidos de compra aprovados ou parciais. */
  aReceber: number;
  sugestaoCompra: number;
}

export interface AlertasEstoque {
  dataBase: string;
  diasAlerta: number;
  vencidos: LoteEstoque[];
  aVencer: LoteEstoque[];
  abaixoDoMinimo: ItemAbaixoDoMinimo[];
}

export interface LoteEmRisco {
  loteId: string;
  lote?: string | null;
  validade: string;
  quantidade: number;
  vendaPrevista: number;
  quantidadeEmRisco: number;
  jaVencido: boolean;
}

export interface ProdutoSimulado {
  produtoId: string;
  sku: string;
  descricao: string;
  unidade: Unidade;
  saldo: number;
  estoqueMinimo: number;
  consumoDiario: number;
  diasDeCobertura?: number | null;
  saldoProjetado: number;
  abaixoDoMinimoHoje: boolean;
  abaixoDoMinimoNoHorizonte: boolean;
  faltaPrevista: boolean;
  dataPrevistaDeFalta?: string | null;
  sugestaoCompra: number;
  quantidadeEmRisco: number;
  lotesEmRisco: LoteEmRisco[];
}

/** Estimativa pelo ritmo de venda recente; só consulta, nada é gravado. */
export interface SimulacaoEstoque {
  dataBase: string;
  horizonteDias: number;
  janelaConsumoDias: number;
  bloqueiaVencido: boolean;
  resumo: {
    produtosAvaliados: number;
    produtosComVencimento: number;
    produtosComFalta: number;
    produtosAbaixoDoMinimo: number;
    quantidadeEmRisco: number;
  };
  produtos: ProdutoSimulado[];
}

/** Cliente HTTP do estoque. A API valida loja e permissão; os métodos só repassam o token da sessão. */
export function clienteEstoque(
  lojaId: string,
  token: string,
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
) {
  const raiz = `${baseUrl}/api/v1/lojas/${encodeURIComponent(lojaId)}`;
  const chamar = async <T>(caminho: string, metodo = 'GET', corpo?: unknown): Promise<T> =>
    lerJson<T>(
      await fetchImpl(`${raiz}${caminho}`, {
        method: metodo,
        headers: {
          Authorization: `Bearer ${token}`,
          ...(corpo === undefined ? {} : { 'Content-Type': 'application/json' }),
        },
        ...(corpo === undefined ? {} : { body: JSON.stringify(corpo) }),
      }),
    );
  const id = encodeURIComponent;
  const paginacao = (p: URLSearchParams, limite?: number, deslocamento?: number) => {
    if (limite !== undefined) p.set('limite', String(limite));
    if (deslocamento !== undefined) p.set('deslocamento', String(deslocamento));
    const qs = p.toString();
    return qs ? `?${qs}` : '';
  };

  return {
    /** Confirma o recebimento. Reenviar com a mesma `chaveOperacao` devolve o original, sem nova entrada. */
    receber: (recebimento: NovoRecebimento) => chamar<Recebimento>('/estoque/recebimentos', 'POST', recebimento),
    recebimentos: (limite?: number, deslocamento?: number) =>
      chamar<Recebimento[]>(`/estoque/recebimentos${paginacao(new URLSearchParams(), limite, deslocamento)}`),
    recebimento: (recebimentoId: string) => chamar<Recebimento>(`/estoque/recebimentos/${id(recebimentoId)}`),
    saldos(filtro: { q?: string; produtoIds?: string[]; limite?: number; deslocamento?: number } = {}) {
      const p = new URLSearchParams();
      if (filtro.q) p.set('q', filtro.q);
      for (const produto of filtro.produtoIds ?? []) p.append('produtoId', produto);
      return chamar<SaldoEstoque[]>(`/estoque/saldos${paginacao(p, filtro.limite, filtro.deslocamento)}`);
    },
    saldo: (produtoId: string) => chamar<SaldoEstoque>(`/estoque/saldos/${id(produtoId)}`),
    movimentos(filtro: { produtoId?: string; limite?: number; deslocamento?: number } = {}) {
      const p = new URLSearchParams();
      if (filtro.produtoId) p.set('produtoId', filtro.produtoId);
      return chamar<MovimentoEstoque[]>(`/estoque/movimentos${paginacao(p, filtro.limite, filtro.deslocamento)}`);
    },
    /** Registra contagem, perda ou ajuste pendente de aprovação. Reenviar com a mesma chave devolve o original. */
    registrarAjuste: (ajuste: NovoAjusteEstoque) => chamar<AjusteEstoque>('/estoque/ajustes', 'POST', ajuste),
    ajustes(filtro: { status?: StatusAjusteEstoque; produtoId?: string; limite?: number; deslocamento?: number } = {}) {
      const p = new URLSearchParams();
      if (filtro.status) p.set('status', filtro.status);
      if (filtro.produtoId) p.set('produtoId', filtro.produtoId);
      return chamar<AjusteEstoque[]>(`/estoque/ajustes${paginacao(p, filtro.limite, filtro.deslocamento)}`);
    },
    ajuste: (ajusteId: string) => chamar<AjusteEstoque>(`/estoque/ajustes/${id(ajusteId)}`),
    /** Exige AJUSTE_APROVAR. Gera um movimento e soma a variação ao saldo atual. */
    aprovarAjuste: (ajusteId: string) => chamar<AjusteEstoque>(`/estoque/ajustes/${id(ajusteId)}/aprovar`, 'POST'),
    rejeitarAjuste: (ajusteId: string, motivo: string) =>
      chamar<AjusteEstoque>(`/estoque/ajustes/${id(ajusteId)}/rejeitar`, 'POST', { motivo }),
    // ---- validade, perdas e reposição (EST-03) ----
    lotes(filtro: { produtoId?: string; incluirZerados?: boolean; limite?: number; deslocamento?: number } = {}) {
      const p = new URLSearchParams();
      if (filtro.produtoId) p.set('produtoId', filtro.produtoId);
      if (filtro.incluirZerados) p.set('incluirZerados', 'true');
      return chamar<LoteEstoque[]>(`/estoque/lotes${paginacao(p, filtro.limite, filtro.deslocamento)}`);
    },
    lote: (loteId: string) => chamar<LoteEstoque>(`/estoque/lotes/${id(loteId)}`),
    movimentosDoLote: (loteId: string) => chamar<MovimentoLote[]>(`/estoque/lotes/${id(loteId)}/movimentos`),
    /** Sugere de quais lotes tirar a quantidade (primeiro vencimento, sem vencidos se a política bloqueia). */
    saidaSugerida: (produtoId: string, quantidade: number) =>
      chamar<SugestaoSaida>(`/estoque/produtos/${id(produtoId)}/saida-sugerida?quantidade=${encodeURIComponent(String(quantidade))}`),
    /** Registra a perda. Reenviar com a mesma `chaveOperacao` devolve a original, sem nova baixa. */
    registrarPerda: (perda: NovaPerda) => chamar<PerdaEstoque>('/estoque/perdas', 'POST', perda),
    perdas(filtro: { produtoId?: string; limite?: number; deslocamento?: number } = {}) {
      const p = new URLSearchParams();
      if (filtro.produtoId) p.set('produtoId', filtro.produtoId);
      return chamar<PerdaEstoque[]>(`/estoque/perdas${paginacao(p, filtro.limite, filtro.deslocamento)}`);
    },
    perda: (perdaId: string) => chamar<PerdaEstoque>(`/estoque/perdas/${id(perdaId)}`),
    politicaProduto: (produtoId: string) => chamar<PoliticaProdutoEstoque>(`/estoque/produtos/${id(produtoId)}/politica`),
    definirPoliticaProduto: (produtoId: string, politica: { estoqueMinimo: number; controlaValidade: boolean }) =>
      chamar<PoliticaProdutoEstoque>(`/estoque/produtos/${id(produtoId)}/politica`, 'PUT', politica),
    politicaValidade: () => chamar<PoliticaValidade>('/estoque/politica-validade'),
    /** Exige LOJA_CONFIGURAR. */
    definirPoliticaValidade: (politica: { bloquearVencido: boolean; diasAlerta: number }) =>
      chamar<PoliticaValidade>('/estoque/politica-validade', 'PUT', politica),
    alertas(dias?: number) {
      const p = new URLSearchParams();
      if (dias !== undefined) p.set('dias', String(dias));
      const qs = p.toString();
      return chamar<AlertasEstoque>(`/estoque/alertas${qs ? `?${qs}` : ''}`);
    },
    simulacao(opcoes: { horizonteDias?: number; janelaConsumoDias?: number } = {}) {
      const p = new URLSearchParams();
      if (opcoes.horizonteDias !== undefined) p.set('horizonteDias', String(opcoes.horizonteDias));
      if (opcoes.janelaConsumoDias !== undefined) p.set('janelaConsumoDias', String(opcoes.janelaConsumoDias));
      const qs = p.toString();
      return chamar<SimulacaoEstoque>(`/estoque/simulacao${qs ? `?${qs}` : ''}`);
    },
    fornecedores(q?: string) {
      const p = new URLSearchParams();
      if (q) p.set('q', q);
      const qs = p.toString();
      return chamar<Fornecedor[]>(`/fornecedores${qs ? `?${qs}` : ''}`);
    },
    criarFornecedor: (nome: string, documento?: string) =>
      chamar<Fornecedor>('/fornecedores', 'POST', { nome, documento }),
  };
}

// ---------- Compras: fornecedores, pedidos e recebimento parcial (COM-01) ----------

/** RASCUNHO, APROVADO, PARCIAL (com entrega e saldo), RECEBIDO, SALDO_CANCELADO (saldo cancelado após entrega) ou CANCELADO. */
export type StatusPedidoCompra =
  | 'RASCUNHO'
  | 'APROVADO'
  | 'PARCIAL'
  | 'RECEBIDO'
  | 'SALDO_CANCELADO'
  | 'CANCELADO';

export interface ItemPedidoCompraEntrada {
  produtoId: string;
  /** Até 3 casas (inteira para UN, CX e PCT). Um item por produto. */
  quantidade: number;
  /** Até 4 casas, sem negativos. A unidade é a do produto. */
  custoUnitario: number;
}

export interface NovoPedidoCompra {
  fornecedorId: string;
  /** Data ISO (AAAA-MM-DD). */
  previsaoEntrega?: string;
  observacao?: string;
  itens: ItemPedidoCompraEntrada[];
}

export interface ItemPedidoCompra {
  id: string;
  produtoId: string;
  sku: string;
  descricao: string;
  unidade: Unidade;
  quantidade: number;
  custoUnitario: number;
  quantidadeRecebida: number;
  quantidadeCancelada: number;
  /** Pedida − recebida − cancelada, nunca negativa. */
  quantidadePendente: number;
}

export interface RecebimentoDoPedido {
  id: string;
  documentoRef?: string | null;
  operadorId: string;
  confirmadoEm: string;
}

export interface PedidoCompra {
  id: string;
  /** Sequencial por loja. */
  numero: number;
  fornecedorId: string;
  fornecedorNome: string;
  status: StatusPedidoCompra;
  previsaoEntrega?: string | null;
  observacao?: string | null;
  valorTotal: number;
  criadoPor: string;
  criadoEm: string;
  aprovadoPor?: string | null;
  aprovadoEm?: string | null;
  canceladoPor?: string | null;
  canceladoEm?: string | null;
  cancelamentoMotivo?: string | null;
  itens: ItemPedidoCompra[];
  recebimentos: RecebimentoDoPedido[];
}

export interface ResumoPedidoCompra {
  id: string;
  numero: number;
  fornecedorId: string;
  fornecedorNome: string;
  status: StatusPedidoCompra;
  previsaoEntrega?: string | null;
  valorTotal: number;
  criadoEm: string;
}

export interface ItemEntregaPedido {
  pedidoItemId: string;
  quantidade: number;
  custoUnitario: number;
  lote?: string;
  validade?: string;
  /** Obrigatória (422 JUSTIFICATIVA_OBRIGATORIA) quando a quantidade passa do saldo pendente ou o custo difere do pedido. */
  justificativa?: string;
}

export interface NovaEntregaPedido {
  /** Gere uma vez por entrega e reutilize no reenvio: a mesma chave nunca cria uma segunda entrada. */
  chaveOperacao: string;
  documentoRef?: string;
  observacao?: string;
  itens: ItemEntregaPedido[];
}

/**
 * Cliente HTTP de compras. Criar, editar e cancelar exigem COMPRA_GERENCIAR; aprovar, COMPRA_APROVAR; receber,
 * ESTOQUE_MOVIMENTAR. Erros: PEDIDO_NAO_EDITAVEL, PEDIDO_NAO_APROVAVEL, PEDIDO_NAO_RECEBIVEL, PEDIDO_NAO_CANCELAVEL,
 * JUSTIFICATIVA_OBRIGATORIA, CHAVE_OPERACAO_REUTILIZADA, FORNECEDOR_INATIVO.
 */
export function clienteCompras(
  lojaId: string,
  token: string,
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
) {
  const raiz = `${baseUrl}/api/v1/lojas/${encodeURIComponent(lojaId)}`;
  const chamar = async <T>(caminho: string, metodo = 'GET', corpo?: unknown): Promise<T> =>
    lerJson<T>(
      await fetchImpl(`${raiz}${caminho}`, {
        method: metodo,
        headers: {
          Authorization: `Bearer ${token}`,
          ...(corpo === undefined ? {} : { 'Content-Type': 'application/json' }),
        },
        ...(corpo === undefined ? {} : { body: JSON.stringify(corpo) }),
      }),
    );
  const id = encodeURIComponent;
  const pedidos = '/compras/pedidos';

  return {
    pedidos(filtro: { status?: StatusPedidoCompra; fornecedorId?: string; limite?: number; deslocamento?: number } = {}) {
      const p = new URLSearchParams();
      if (filtro.status) p.set('status', filtro.status);
      if (filtro.fornecedorId) p.set('fornecedorId', filtro.fornecedorId);
      if (filtro.limite !== undefined) p.set('limite', String(filtro.limite));
      if (filtro.deslocamento !== undefined) p.set('deslocamento', String(filtro.deslocamento));
      const qs = p.toString();
      return chamar<ResumoPedidoCompra[]>(`${pedidos}${qs ? `?${qs}` : ''}`);
    },
    pedido: (pedidoId: string) => chamar<PedidoCompra>(`${pedidos}/${id(pedidoId)}`),
    criarPedido: (pedido: NovoPedidoCompra) => chamar<PedidoCompra>(pedidos, 'POST', pedido),
    /** Só em rascunho: substitui fornecedor, previsão, observação e itens. */
    atualizarPedido: (pedidoId: string, pedido: NovoPedidoCompra) =>
      chamar<PedidoCompra>(`${pedidos}/${id(pedidoId)}`, 'PUT', pedido),
    aprovarPedido: (pedidoId: string) => chamar<PedidoCompra>(`${pedidos}/${id(pedidoId)}/aprovar`, 'POST'),
    /** Sem entrega cancela o pedido; com entrega parcial cancela só o saldo pendente e preserva o histórico. */
    cancelarPedido: (pedidoId: string, motivo: string) =>
      chamar<PedidoCompra>(`${pedidos}/${id(pedidoId)}/cancelar`, 'POST', { motivo }),
    /** Confirma uma entrega. Reenviar com a mesma `chaveOperacao` devolve o recebimento original, sem nova entrada. */
    receber: (pedidoId: string, entrega: NovaEntregaPedido) =>
      chamar<Recebimento>(`${pedidos}/${id(pedidoId)}/recebimentos`, 'POST', entrega),
    fornecedores(q?: string) {
      const p = new URLSearchParams();
      if (q) p.set('q', q);
      const qs = p.toString();
      return chamar<Fornecedor[]>(`/fornecedores${qs ? `?${qs}` : ''}`);
    },
    fornecedor: (fornecedorId: string) => chamar<Fornecedor>(`/fornecedores/${id(fornecedorId)}`),
    criarFornecedor: (dados: DadosFornecedor) => chamar<Fornecedor>('/fornecedores', 'POST', dados),
    atualizarFornecedor: (fornecedorId: string, dados: DadosFornecedor) =>
      chamar<Fornecedor>(`/fornecedores/${id(fornecedorId)}`, 'PUT', dados),
  };
}

export type StatusDocumentoCompra = 'REGISTRADO' | 'CONFERIDO';
export type TipoDivergenciaDocumento =
  | 'QUANTIDADE_DOCUMENTO_PEDIDO'
  | 'CUSTO_DOCUMENTO_PEDIDO'
  | 'ITEM_FORA_DO_PEDIDO'
  | 'QUANTIDADE_ENTREGA_DOCUMENTO'
  | 'TOTAL_DOCUMENTO';
export type MotivoDevolucaoFornecedor = 'DEFEITO' | 'VALIDADE' | 'AVARIA' | 'ENTREGA_ERRADA' | 'EXCESSO' | 'OUTRO';

export interface ItemDocumentoCompraEntrada {
  produtoId: string;
  quantidade: number;
  custoUnitario: number;
}

export interface NovoDocumentoCompra {
  fornecedorId: string;
  /** Zeros à esquerda não criam outro documento (000123 e 123 são o mesmo). */
  numero: string;
  serie?: string;
  /** 44 dígitos; também não admite duplicidade na loja. */
  chaveAcesso?: string;
  /** Data ISO (AAAA-MM-DD). */
  emissao: string;
  /** Total do documento; pode diferir da soma dos itens (frete, ajustes) com justificativa na conferência. */
  valorTotal: number;
  pedidoId?: string;
  observacao?: string;
  itens: ItemDocumentoCompraEntrada[];
}

export interface ItemDocumentoCompra {
  id: string;
  produtoId: string;
  sku: string;
  descricao: string;
  quantidade: number;
  custoUnitario: number;
  valor: number;
  pedidoItemId?: string | null;
  /** Preenchida na conferência. */
  quantidadeEntregue?: number | null;
  quantidadeDevolvida: number;
}

export interface DivergenciaDocumento {
  id: string;
  documentoItemId?: string | null;
  tipo: TipoDivergenciaDocumento;
  esperado?: number | null;
  encontrado?: number | null;
  justificativa: string;
  operadorId: string;
  criadoEm: string;
}

export interface DocumentoCompra {
  id: string;
  fornecedorId: string;
  fornecedorNome: string;
  numero: string;
  serie: string;
  chaveAcesso?: string | null;
  origem: 'MANUAL' | 'XML';
  emissao: string;
  valorTotal: number;
  valorItens: number;
  pedidoCompraId?: string | null;
  observacao?: string | null;
  status: StatusDocumentoCompra;
  recebimentoId?: string | null;
  contaPagarId?: string | null;
  criadoPor: string;
  criadoEm: string;
  conferidoPor?: string | null;
  conferidoEm?: string | null;
  itens: ItemDocumentoCompra[];
  divergencias: DivergenciaDocumento[];
}

export interface ResumoDocumentoCompra {
  id: string;
  fornecedorId: string;
  fornecedorNome: string;
  numero: string;
  serie: string;
  emissao: string;
  valorTotal: number;
  pedidoCompraId?: string | null;
  status: StatusDocumentoCompra;
  contaPagarId?: string | null;
  divergencias: number;
  criadoEm: string;
}

export interface ItemConferenciaDocumento {
  documentoItemId: string;
  /** O que de fato chegou; zero se não chegou. */
  quantidadeEntregue: number;
  lote?: string;
  validade?: string;
  /** Obrigatória (422 JUSTIFICATIVA_OBRIGATORIA) quando o item diverge do pedido ou do documento. */
  justificativa?: string;
}

export interface NovaConferenciaDocumento {
  observacao?: string;
  /** Obrigatória quando o total do documento difere da soma dos itens. */
  justificativaTotal?: string;
  /** Todos os itens do documento, uma vez cada. */
  itens: ItemConferenciaDocumento[];
}

export interface ItemDevolucaoFornecedorEntrada {
  documentoItemId: string;
  quantidade: number;
}

export interface NovaDevolucaoFornecedor {
  /** Gere uma vez por devolução e reutilize no reenvio: a mesma chave nunca baixa o estoque duas vezes. */
  chaveOperacao: string;
  documentoId: string;
  motivo: MotivoDevolucaoFornecedor;
  observacao?: string;
  itens: ItemDevolucaoFornecedorEntrada[];
}

export interface ItemDevolucaoFornecedor {
  id: string;
  documentoItemId: string;
  produtoId: string;
  sku: string;
  descricao: string;
  quantidade: number;
  custoUnitario: number;
  valor: number;
}

export interface DevolucaoFornecedor {
  id: string;
  chaveOperacao: string;
  documentoId: string;
  documentoNumero: string;
  fornecedorId: string;
  fornecedorNome: string;
  motivo: MotivoDevolucaoFornecedor;
  observacao?: string | null;
  valorTotal: number;
  /** Obrigação do documento de origem, se já foi gerada. */
  contaPagarId?: string | null;
  creditoId?: string | null;
  operadorId: string;
  criadoEm: string;
  itens: ItemDevolucaoFornecedor[];
}

export interface CreditoFornecedor {
  id: string;
  devolucaoId: string;
  documentoId: string;
  contaPagarId?: string | null;
  valor: number;
  criadoEm: string;
}

export interface SaldoCreditoFornecedor {
  fornecedorId: string;
  fornecedorNome: string;
  saldo: number;
  lancamentos: CreditoFornecedor[];
}

export interface ParcelaDocumentoCompra {
  /** Data ISO (AAAA-MM-DD). */
  vencimento: string;
  valor: number;
}

/**
 * Cliente HTTP da conferência documental de compras e da devolução ao fornecedor (COM-02). Registrar o documento e
 * devolver exigem COMPRA_GERENCIAR (devolver também ESTOQUE_MOVIMENTAR); conferir, ESTOQUE_MOVIMENTAR; gerar a
 * obrigação, FINANCEIRO_GERENCIAR. Registrar, conferir e gerar a obrigação são idempotentes (o repetido responde 200).
 * Erros: DOCUMENTO_DUPLICADO, DOCUMENTO_JA_CONFERIDO, DOCUMENTO_NAO_CONFERIDO, JUSTIFICATIVA_OBRIGATORIA,
 * CONFERENCIA_INCOMPLETA, PARCELAS_DIVERGEM_DO_DOCUMENTO, OBRIGACAO_JA_GERADA, QUANTIDADE_ACIMA_DO_RECEBIDO,
 * SALDO_INSUFICIENTE, CHAVE_OPERACAO_REUTILIZADA.
 */
export function clienteDocumentosCompra(
  lojaId: string,
  token: string,
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
) {
  const raiz = `${baseUrl}/api/v1/lojas/${encodeURIComponent(lojaId)}`;
  const chamar = async <T>(caminho: string, metodo = 'GET', corpo?: unknown): Promise<T> =>
    lerJson<T>(
      await fetchImpl(`${raiz}${caminho}`, {
        method: metodo,
        headers: {
          Authorization: `Bearer ${token}`,
          ...(corpo === undefined ? {} : { 'Content-Type': 'application/json' }),
        },
        ...(corpo === undefined ? {} : { body: JSON.stringify(corpo) }),
      }),
    );
  const id = encodeURIComponent;
  const consulta = (filtro: Record<string, string | number | boolean | undefined>) => {
    const p = new URLSearchParams();
    for (const [k, v] of Object.entries(filtro)) if (v !== undefined) p.set(k, String(v));
    const qs = p.toString();
    return qs ? `?${qs}` : '';
  };

  return {
    documentos: (
      filtro: {
        status?: StatusDocumentoCompra;
        fornecedorId?: string;
        comDivergencia?: boolean;
        limite?: number;
        deslocamento?: number;
      } = {},
    ) => chamar<ResumoDocumentoCompra[]>(`/compras/documentos${consulta(filtro)}`),
    documento: (documentoId: string) => chamar<DocumentoCompra>(`/compras/documentos/${id(documentoId)}`),
    registrarDocumento: (documento: NovoDocumentoCompra) =>
      chamar<DocumentoCompra>('/compras/documentos', 'POST', documento),
    /** Lança a entrada de estoque do que chegou, uma vez por documento; grava as divergências justificadas. */
    conferir: (documentoId: string, conferencia: NovaConferenciaDocumento) =>
      chamar<DocumentoCompra>(`/compras/documentos/${id(documentoId)}/conferencia`, 'POST', conferencia),
    /** A soma das parcelas deve ser o total do documento conferido; um documento gera uma única obrigação. */
    gerarObrigacao: (documentoId: string, parcelas: ParcelaDocumentoCompra[], categoria?: string) =>
      chamar<ContaPagar>(`/compras/documentos/${id(documentoId)}/obrigacao`, 'POST', { categoria, parcelas }),
    devolucoes: (
      filtro: { documentoId?: string; fornecedorId?: string; limite?: number; deslocamento?: number } = {},
    ) => chamar<DevolucaoFornecedor[]>(`/compras/devolucoes${consulta(filtro)}`),
    devolucao: (devolucaoId: string) => chamar<DevolucaoFornecedor>(`/compras/devolucoes/${id(devolucaoId)}`),
    /** Baixa o estoque e lança o crédito com o fornecedor; reenviar a mesma `chaveOperacao` devolve a original. */
    devolverAoFornecedor: (devolucao: NovaDevolucaoFornecedor) =>
      chamar<DevolucaoFornecedor>('/compras/devolucoes', 'POST', devolucao),
    creditos: (fornecedorId: string) =>
      chamar<SaldoCreditoFornecedor>(`/fornecedores/${id(fornecedorId)}/creditos`),
  };
}

/** ABERTURA: saldo importado na virada (MIG-02); não é compra recebida nem despesa do período. */
export type OrigemContaPagar = 'COMPRA' | 'DESPESA' | 'ABERTURA';
export type SituacaoContaPagar = 'ABERTA' | 'PARCIAL' | 'QUITADA';
export type MeioPagamentoContaPagar = 'DINHEIRO' | 'PIX' | 'TRANSFERENCIA' | 'BOLETO' | 'CARTAO' | 'CHEQUE' | 'OUTRO';

export interface ParcelaContaPagar {
  id: string;
  numero: number;
  vencimento: string;
  valor: number;
  valorPago: number;
  saldo: number;
  situacao: SituacaoContaPagar;
  emAtraso: boolean;
}

/** Pagamento ou estorno. O estorno aponta para a baixa original, que nunca é alterada. */
export interface BaixaContaPagar {
  id: string;
  parcelaId: string;
  tipo: 'PAGAMENTO' | 'ESTORNO';
  valor: number;
  dataEfetiva: string;
  meio?: string | null;
  observacao?: string | null;
  baixaOrigemId?: string | null;
  operadorId: string;
  criadoEm: string;
}

export interface ContaPagar {
  id: string;
  numero: number;
  origem: OrigemContaPagar;
  pedidoCompraId?: string | null;
  fornecedorId?: string | null;
  fornecedorNome?: string | null;
  descricao: string;
  categoria?: string | null;
  documentoRef?: string | null;
  valorTotal: number;
  valorPago: number;
  saldo: number;
  situacao: SituacaoContaPagar;
  criadoPor: string;
  criadoEm: string;
  parcelas: ParcelaContaPagar[];
  baixas: BaixaContaPagar[];
}

export interface ResumoContaPagar {
  id: string;
  numero: number;
  origem: OrigemContaPagar;
  pedidoCompraId?: string | null;
  fornecedorId?: string | null;
  fornecedorNome?: string | null;
  descricao: string;
  documentoRef?: string | null;
  valorTotal: number;
  valorPago: number;
  saldo: number;
  situacao: SituacaoContaPagar;
  proximoVencimento?: string | null;
  criadoEm: string;
}

export interface ParcelaNova {
  vencimento: string;
  valor: number;
}

export interface NovaObrigacaoCompra {
  pedidoId: string;
  /** Gere uma vez por lançamento e reutilize no reenvio: a mesma chave nunca cria uma segunda obrigação. */
  chaveOperacao: string;
  descricao?: string;
  categoria?: string;
  documentoRef?: string;
  parcelas: ParcelaNova[];
}

export interface NovaDespesa {
  fornecedorId?: string;
  chaveOperacao: string;
  descricao: string;
  categoria?: string;
  documentoRef?: string;
  /** Mês a que a despesa pertence (padrão: hoje); em período fechado é recusada (PERIODO_FECHADO). */
  competencia?: string;
  parcelas: ParcelaNova[];
}

export interface NovoPagamentoContaPagar {
  chaveOperacao: string;
  valor: number;
  /** Padrão: hoje. Não pode ser futura. */
  dataPagamento?: string;
  meio: MeioPagamentoContaPagar;
  observacao?: string;
}

export interface ResultadoBaixaContaPagar {
  baixa: BaixaContaPagar;
  conta: ContaPagar;
  repetido: boolean;
}

export interface DiaFluxoCaixa {
  data: string;
  pago: number;
  estornado: number;
  /** Realizado líquido: pago menos estornado na data efetiva. */
  saidaRealizada: number;
  /** Previsto: saldo em aberto das parcelas que vencem no dia. */
  saidaPrevista: number;
}

export interface FluxoCaixa {
  de: string;
  ate: string;
  hoje: string;
  dias: DiaFluxoCaixa[];
  totais: {
    pago: number;
    estornado: number;
    saidaRealizada: number;
    saidaPrevista: number;
    saidaProjetada: number;
    /** Saldo em aberto com vencimento anterior ao período. */
    vencidoAntesDoPeriodo: number;
  };
}

/**
 * Cliente HTTP de contas a pagar e fluxo de caixa (FIN-01). Gerar obrigação e pagar exigem FINANCEIRO_GERENCIAR;
 * estornar, ESTORNO_APROVAR; consultar, FINANCEIRO_CONSULTAR ou RELATORIO_CONSULTAR. Erros: OBRIGACAO_JA_GERADA,
 * PEDIDO_NAO_FATURAVEL, VALOR_ACIMA_DO_SALDO, DATA_FUTURA, BAIXA_JA_ESTORNADA, BAIXA_NAO_ESTORNAVEL,
 * CHAVE_OPERACAO_REUTILIZADA. Reenviar com a mesma `chaveOperacao` devolve o lançamento original (repetido).
 */
export function clienteFinanceiro(
  lojaId: string,
  token: string,
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
) {
  const raiz = `${baseUrl}/api/v1/lojas/${encodeURIComponent(lojaId)}/financeiro`;
  const chamar = async <T>(caminho: string, metodo = 'GET', corpo?: unknown): Promise<T> =>
    lerJson<T>(
      await fetchImpl(`${raiz}${caminho}`, {
        method: metodo,
        headers: {
          Authorization: `Bearer ${token}`,
          ...(corpo === undefined ? {} : { 'Content-Type': 'application/json' }),
        },
        ...(corpo === undefined ? {} : { body: JSON.stringify(corpo) }),
      }),
    );
  const id = encodeURIComponent;
  const contas = '/contas-pagar';
  const consulta = (params: Record<string, string | number | undefined>) => {
    const p = new URLSearchParams();
    for (const [k, v] of Object.entries(params)) if (v !== undefined && v !== '') p.set(k, String(v));
    const qs = p.toString();
    return qs ? `?${qs}` : '';
  };

  return {
    contas(
      filtro: {
        situacao?: SituacaoContaPagar;
        origem?: OrigemContaPagar;
        fornecedorId?: string;
        vencimentoDe?: string;
        vencimentoAte?: string;
        limite?: number;
        deslocamento?: number;
      } = {},
    ) {
      return chamar<ResumoContaPagar[]>(`${contas}${consulta(filtro)}`);
    },
    conta: (contaId: string) => chamar<ContaPagar>(`${contas}/${id(contaId)}`),
    /** Um pedido de compra gera uma única obrigação. */
    gerarDeCompra: (obrigacao: NovaObrigacaoCompra) => chamar<ContaPagar>(`${contas}/compras`, 'POST', obrigacao),
    gerarDespesa: (despesa: NovaDespesa) => chamar<ContaPagar>(`${contas}/despesas`, 'POST', despesa),
    pagar: (contaId: string, parcelaId: string, pagamento: NovoPagamentoContaPagar) =>
      chamar<ResultadoBaixaContaPagar>(`${contas}/${id(contaId)}/parcelas/${id(parcelaId)}/baixas`, 'POST', pagamento),
    estornar: (contaId: string, baixaId: string, estorno: { chaveOperacao: string; motivo: string }) =>
      chamar<ResultadoBaixaContaPagar>(`${contas}/${id(contaId)}/baixas/${id(baixaId)}/estornos`, 'POST', estorno),
    /** Saídas por dia: realizado (pagamentos menos estornos) separado do previsto (saldo por vencimento). */
    fluxoCaixa: (periodo: { de?: string; ate?: string } = {}) =>
      chamar<FluxoCaixa>(`/fluxo-caixa${consulta(periodo)}`),
  };
}

export type OrigemContaReceber = 'CARTAO' | 'PIX' | 'FIADO';
export type SituacaoContaReceber = 'ABERTA' | 'PARCIAL' | 'QUITADA';
export type MeioRecebimento = 'DINHEIRO' | 'PIX' | 'TRANSFERENCIA' | 'CARTAO_DEBITO' | 'CARTAO_CREDITO' | 'OUTRO';

/** Parcela da agenda de liquidação. O saldo é medido no líquido (bruto menos taxa). */
export interface ParcelaContaReceber {
  id: string;
  numero: number;
  vencimento: string;
  valorBruto: number;
  taxa: number;
  valor: number;
  valorRecebido: number;
  /** Parte do saldo baixada por devolução de venda (PDV-03); o saldo é valor - recebido - abatido. */
  valorAbatido?: number;
  saldo: number;
  situacao: SituacaoContaReceber;
  emAtraso: boolean;
  diasAtraso: number;
}

export interface BaixaContaReceber {
  id: string;
  parcelaId: string;
  tipo: 'RECEBIMENTO' | 'ESTORNO';
  valor: number;
  dataEfetiva: string;
  meio: MeioRecebimento;
  /** Comprovante sequencial por loja, do recebimento e do estorno. */
  numeroComprovante: number;
  referenciaExterna: string | null;
  /** Turno cujo numerário recebeu (ou devolveu) o dinheiro; só em dinheiro. */
  turnoId: string | null;
  caixaMovimentoId: string | null;
  conciliacaoTransacaoId: string | null;
  observacao: string | null;
  baixaOrigemId: string | null;
  operadorId: string;
  criadoEm: string;
}

export interface DivergenciaContaReceber {
  id: string;
  parcelaId: string;
  valorEsperado: number;
  valorRecebido: number;
  diferenca: number;
  motivo: string;
  conciliacaoTransacaoId: string | null;
  situacao: 'ABERTA' | 'RESOLVIDA';
  resolucao: string | null;
  resolvidaPor: string | null;
  resolvidaEm: string | null;
  registradaPor: string;
  criadoEm: string;
}

export interface ContaReceber {
  id: string;
  numero: number;
  origem: OrigemContaReceber;
  vendaId: string;
  vendaNumero: number;
  vendaPagamentoId: string | null;
  /** Fiado: o cliente devedor (cadastro em CLI-01). */
  clienteId: string | null;
  /** Cartão e Pix: o adquirente ou PSP que paga a loja. */
  intermediario: string | null;
  /** Fiado: 15 ou 30 dias. */
  prazoDias: number | null;
  descricao: string;
  valorBruto: number;
  taxaTotal: number;
  valorLiquido: number;
  valorRecebido: number;
  /** Total abatido do saldo por devoluções da venda (PDV-03). */
  valorAbatido?: number;
  saldo: number;
  situacao: SituacaoContaReceber;
  criadoPor: string;
  criadoEm: string;
  parcelas: ParcelaContaReceber[];
  baixas: BaixaContaReceber[];
  divergencias: DivergenciaContaReceber[];
}

export interface ResumoContaReceber {
  id: string;
  numero: number;
  origem: OrigemContaReceber;
  vendaId: string;
  clienteId: string | null;
  intermediario: string | null;
  descricao: string;
  valorBruto: number;
  taxaTotal: number;
  valorLiquido: number;
  valorRecebido: number;
  saldo: number;
  situacao: SituacaoContaReceber;
  proximoVencimento: string | null;
  parcelasEmAtraso: number;
  criadoEm: string;
}

export interface NovaParcelaContaReceber {
  vencimento: string;
  valorBruto: number;
  /** Padrão 0. Deve ser menor que o valor bruto. */
  taxa?: number;
}

/** Título de um pagamento de cartão ou Pix da venda. A soma do bruto deve ser igual ao pagamento. */
export interface NovoTituloDePagamento {
  pagamentoId: string;
  /** Gere uma vez por título e reutilize no reenvio. */
  chaveOperacao: string;
  intermediario: string;
  /** Venda à vista já liquidada: o título nasce quitado, sem saldo em aberto. */
  liquidado?: boolean;
  dataLiquidacao?: string;
  parcelas: NovaParcelaContaReceber[];
}

export interface NovoFiado {
  vendaId: string;
  clienteId: string;
  chaveOperacao: string;
  valor: number;
  /** 15 ou 30. Padrão: o prazo da política da loja. */
  prazoDias?: 15 | 30;
}

export interface NovoRecebimentoContaReceber {
  chaveOperacao: string;
  valor: number;
  /** Padrão: hoje. Em dinheiro, só hoje (o dinheiro entra no caixa na data da baixa). */
  dataRecebimento?: string;
  meio: MeioRecebimento;
  /** NSU, autorização ou txid: obrigatória em Pix e cartão; única por loja e meio. */
  referenciaExterna?: string;
  /** Obrigatório em dinheiro: o turno aberto do operador da sessão, onde o valor entra. */
  turnoId?: string;
  /** Transação já conciliada (FIN-02) que confirma este recebimento. */
  conciliacaoTransacaoId?: string;
  observacao?: string;
}

export interface ResultadoBaixaContaReceber {
  baixa: BaixaContaReceber;
  conta: ContaReceber;
  repetido: boolean;
}

export interface ResultadoDivergenciaContaReceber {
  divergencia: DivergenciaContaReceber;
  conta: ContaReceber;
  repetido: boolean;
}

export interface ComprovanteRecebimento {
  numero: number;
  tipo: 'RECEBIMENTO' | 'ESTORNO';
  baixaId: string;
  numeroTitulo: number;
  origem: OrigemContaReceber;
  vendaId: string;
  vendaNumero: number;
  clienteId: string | null;
  intermediario: string | null;
  numeroParcela: number;
  valor: number;
  meio: MeioRecebimento;
  referenciaExterna: string | null;
  dataEfetiva: string;
  operadorId: string;
  operadorNome: string | null;
  turnoId: string | null;
  observacao: string | null;
  saldoAtualDaParcela: number;
  saldoAtualDoTitulo: number;
  emitidoEm: string;
}

export interface FaixaAtrasoReceber {
  faixa: 'A_VENCER' | 'ATRASO_1_30' | 'ATRASO_31_60' | 'ATRASO_61_90' | 'ATRASO_ACIMA_90';
  descricao: string;
  parcelas: number;
  saldo: number;
}

export interface FaixasAtrasoReceber {
  hoje: string;
  faixas: FaixaAtrasoReceber[];
  saldoTotal: number;
  saldoVencido: number;
}

/** Saldo de fiado em aberto bloqueia nova venda a prazo ao cliente identificado. */
export interface SituacaoFiadoCliente {
  clienteId: string;
  saldoEmAberto: number;
  saldoVencido: number;
  titulosEmAberto: number;
  proximoVencimento: string | null;
  bloqueado: boolean;
}

export interface DiaProjecaoCaixa {
  data: string;
  entradaRealizada: number;
  entradaPrevista: number;
  saidaRealizada: number;
  saidaPrevista: number;
  saldoRealizado: number;
  saldoPrevisto: number;
  /** Taxa do extrato nos recebimentos conciliados do dia (líquido + taxa = bruto); 0 sem conciliação. */
  taxaRealizada: number;
  /** Taxa do saldo em aberto previsto no dia: a do extrato quando conciliado, senão a da agenda. */
  taxaPrevista: number;
}

export interface ProjecaoCaixa {
  de: string;
  ate: string;
  hoje: string;
  dias: DiaProjecaoCaixa[];
  totais: {
    entradaRealizada: number;
    entradaPrevista: number;
    saidaRealizada: number;
    saidaPrevista: number;
    saldoRealizado: number;
    saldoProjetado: number;
    recebiveisVencidosAntesDoPeriodo: number;
    obrigacoesVencidasAntesDoPeriodo: number;
    taxaRealizada: number;
    taxaPrevista: number;
  };
}

/**
 * Cliente HTTP de contas a receber e agenda de liquidação (FIN-03). Gerar título de cartão ou Pix e registrar
 * divergência exigem FINANCEIRO_GERENCIAR; o fiado, PDV_OPERAR ou FINANCEIRO_GERENCIAR; receber,
 * RECEBIVEL_RECEBER ou FINANCEIRO_GERENCIAR; estornar, ESTORNO_APROVAR. Erros: TITULO_JA_GERADO,
 * TOTAL_DIVERGENTE_DO_PAGAMENTO, PAGAMENTO_EM_DINHEIRO, FIADO_JA_GERADO, CLIENTE_BLOQUEADO_FIADO,
 * VALOR_ACIMA_DO_SALDO, TURNO_OBRIGATORIO, REFERENCIA_OBRIGATORIA, REFERENCIA_JA_UTILIZADA, BAIXA_JA_ESTORNADA,
 * TRANSACAO_NAO_CONCILIADA, CHAVE_OPERACAO_REUTILIZADA. Reenviar com a mesma `chaveOperacao` devolve o lançamento
 * original (repetido) sem duplicar título nem baixa.
 */
export function clienteContasReceber(
  lojaId: string,
  token: string,
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
) {
  const raiz = `${baseUrl}/api/v1/lojas/${encodeURIComponent(lojaId)}/financeiro`;
  const chamar = async <T>(caminho: string, metodo = 'GET', corpo?: unknown): Promise<T> =>
    lerJson<T>(
      await fetchImpl(`${raiz}${caminho}`, {
        method: metodo,
        headers: {
          Authorization: `Bearer ${token}`,
          ...(corpo === undefined ? {} : { 'Content-Type': 'application/json' }),
        },
        ...(corpo === undefined ? {} : { body: JSON.stringify(corpo) }),
      }),
    );
  const id = encodeURIComponent;
  const contas = '/contas-receber';
  const consulta = (params: Record<string, string | number | undefined>) => {
    const p = new URLSearchParams();
    for (const [k, v] of Object.entries(params)) if (v !== undefined && v !== '') p.set(k, String(v));
    const qs = p.toString();
    return qs ? `?${qs}` : '';
  };

  return {
    contas(
      filtro: {
        situacao?: SituacaoContaReceber;
        origem?: OrigemContaReceber;
        clienteId?: string;
        vendaId?: string;
        vencimentoDe?: string;
        vencimentoAte?: string;
        limite?: number;
        deslocamento?: number;
      } = {},
    ) {
      return chamar<ResumoContaReceber[]>(`${contas}${consulta(filtro)}`);
    },
    conta: (contaId: string) => chamar<ContaReceber>(`${contas}/${id(contaId)}`),
    comprovante: (contaId: string, baixaId: string) =>
      chamar<ComprovanteRecebimento>(`${contas}/${id(contaId)}/baixas/${id(baixaId)}/comprovante`),
    /** Um pagamento de cartão ou Pix gera um único título, com a agenda de parcelas. */
    gerarDePagamento: (titulo: NovoTituloDePagamento) => chamar<ContaReceber>(`${contas}/pagamentos`, 'POST', titulo),
    /** Um título de fiado por venda; cliente com saldo em aberto é bloqueado. */
    gerarFiado: (fiado: NovoFiado) => chamar<ContaReceber>(`${contas}/fiado`, 'POST', fiado),
    receber: (contaId: string, parcelaId: string, recebimento: NovoRecebimentoContaReceber) =>
      chamar<ResultadoBaixaContaReceber>(`${contas}/${id(contaId)}/parcelas/${id(parcelaId)}/baixas`, 'POST', recebimento),
    /** Em dinheiro, informe o turno aberto de onde o valor sai do caixa. */
    estornar: (contaId: string, baixaId: string, estorno: { chaveOperacao: string; motivo: string; turnoId?: string }) =>
      chamar<ResultadoBaixaContaReceber>(`${contas}/${id(contaId)}/baixas/${id(baixaId)}/estornos`, 'POST', estorno),
    registrarDivergencia: (
      contaId: string,
      parcelaId: string,
      divergencia: { chaveOperacao: string; valorRecebido: number; motivo: string; conciliacaoTransacaoId?: string },
    ) =>
      chamar<ResultadoDivergenciaContaReceber>(
        `${contas}/${id(contaId)}/parcelas/${id(parcelaId)}/divergencias`,
        'POST',
        divergencia,
      ),
    resolverDivergencia: (contaId: string, divergenciaId: string, resolucao: string) =>
      chamar<ResultadoDivergenciaContaReceber>(
        `${contas}/${id(contaId)}/divergencias/${id(divergenciaId)}/resolucao`,
        'POST',
        { resolucao },
      ),
    /** Saldo a receber por faixa de atraso. */
    faixasDeAtraso: (filtro: { origem?: OrigemContaReceber; clienteId?: string } = {}) =>
      chamar<FaixasAtrasoReceber>(`${contas}/faixas-atraso${consulta(filtro)}`),
    /** Saldo em aberto e bloqueio de fiado do cliente. */
    fiadoDoCliente: (clienteId: string) => chamar<SituacaoFiadoCliente>(`/fiado/clientes/${id(clienteId)}`),
    /** Entradas (títulos) contra saídas (contas a pagar), por dia. */
    projecaoCaixa: (periodo: { de?: string; ate?: string } = {}) =>
      chamar<ProjecaoCaixa>(`/projecao-caixa${consulta(periodo)}`),
  };
}

export type StatusTurnoCaixa = 'ABERTO' | 'FECHADO';
export type TipoMovimentoCaixa =
  | 'FUNDO_INICIAL'
  | 'SUPRIMENTO'
  | 'SANGRIA'
  | 'VENDA'
  | 'DEVOLUCAO'
  | 'RECEBIMENTO'
  | 'ESTORNO_RECEB';
export type StatusMovimentoCaixa = 'CONFIRMADO' | 'PENDENTE' | 'REJEITADO';

/** Turno de caixa. Saldo e totais consideram só movimentos confirmados. */
export interface TurnoCaixa {
  id: string;
  terminal: string;
  operadorId: string;
  status: StatusTurnoCaixa;
  fundoInicial: number;
  abertoEm: string;
  fechadoEm: string | null;
  saldo: number;
  totalSuprimentos: number;
  totalSangrias: number;
  sangriasPendentes: number;
}

/** Movimento de numerário. Sangria `PENDENTE` ainda não afetou o saldo; `autorizadorId` é quem decidiu. */
export interface MovimentoCaixa {
  id: string;
  turnoId: string;
  tipo: TipoMovimentoCaixa;
  status: StatusMovimentoCaixa;
  valor: number;
  motivo: string | null;
  operadorId: string;
  exigiuAutorizacao: boolean;
  autorizadorId: string | null;
  decididoEm: string | null;
  decisaoMotivo: string | null;
  saldoAntes: number | null;
  saldoDepois: number | null;
  criadoEm: string;
}

export interface NovaAberturaCaixa {
  /** Gere uma vez por abertura e reutilize no reenvio. */
  chaveOperacao: string;
  terminal: string;
  fundoInicial: number;
}

export interface NovoMovimentoCaixa {
  /** Gere uma vez por lançamento e reutilize no reenvio. */
  chaveOperacao: string;
  valor: number;
  motivo: string;
}

/** Composição do numerário esperado do turno; cartão e Pix são só para conferência (não entram no numerário). */
export interface ConciliacaoTurno {
  turnoId: string;
  status: StatusTurnoCaixa;
  fundoInicial: number;
  totalVendas: number;
  totalSuprimentos: number;
  totalSangrias: number;
  totalDevolucoes: number;
  /** Dinheiro recebido de contas a receber no turno, líquido de estornos (FIN-03). */
  totalRecebimentos: number;
  /** Fundo + vendas em dinheiro + suprimentos - sangrias - devoluções + recebimentos. */
  esperado: number;
  /** Sangria pendente impede o fechamento (SANGRIAS_PENDENTES). */
  sangriasPendentes: number;
  totalCartaoDebito: number;
  totalCartaoCredito: number;
  totalPix: number;
  /** Diferença (em módulo) aceita sem justificativa. */
  toleranciaDiferenca: number;
}

export interface FechamentoTurno {
  id: string;
  turnoId: string;
  operadorId: string;
  fundoInicial: number;
  totalVendas: number;
  totalSuprimentos: number;
  totalSangrias: number;
  totalDevolucoes: number;
  totalRecebimentos: number;
  esperado: number;
  contado: number;
  /** Contado - esperado: negativo é falta, positivo é sobra. */
  diferenca: number;
  justificativa: string | null;
  totalCartaoDebito: number;
  totalCartaoCredito: number;
  totalPix: number;
  fechadoEm: string;
}

export interface NovoFechamentoTurno {
  /** Gere uma vez por fechamento e reutilize no reenvio. */
  chaveOperacao: string;
  valorContado: number;
  /** Obrigatória quando a diferença excede a tolerância (JUSTIFICATIVA_OBRIGATORIA). */
  justificativa?: string;
}

/** Cliente HTTP do caixa. A API valida loja, permissão e regra de turno; os métodos só repassam o token da sessão. */
export function clienteCaixa(
  lojaId: string,
  token: string,
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
) {
  const raiz = `${baseUrl}/api/v1/lojas/${encodeURIComponent(lojaId)}/caixa`;
  const chamar = async <T>(caminho: string, metodo = 'GET', corpo?: unknown): Promise<T> =>
    lerJson<T>(
      await fetchImpl(`${raiz}${caminho}`, {
        method: metodo,
        headers: {
          Authorization: `Bearer ${token}`,
          ...(corpo === undefined ? {} : { 'Content-Type': 'application/json' }),
        },
        ...(corpo === undefined ? {} : { body: JSON.stringify(corpo) }),
      }),
    );
  const id = encodeURIComponent;
  const consulta = (p: URLSearchParams) => (p.size > 0 ? `?${p.toString()}` : '');

  return {
    /** Limite de sangria lançada sem autorização. */
    politica: () =>
      chamar<{ limiteSangriaSemAutorizacao: number; toleranciaDiferencaFechamento: number }>('/politica'),
    /** Numerário esperado do turno, sem fechar. */
    conciliacao: (turnoId: string) => chamar<ConciliacaoTurno>(`/turnos/${encodeURIComponent(turnoId)}/conciliacao`),
    /**
     * Fecha o turno do operador. Erros: JUSTIFICATIVA_OBRIGATORIA, SANGRIAS_PENDENTES, TURNO_FECHADO,
     * TURNO_DE_OUTRO_OPERADOR. Depois de fechado, novas vendas e movimentos são recusados (TURNO_FECHADO).
     */
    fecharTurno: (turnoId: string, fechamento: NovoFechamentoTurno) =>
      chamar<FechamentoTurno>(`/turnos/${encodeURIComponent(turnoId)}/fechar`, 'POST', fechamento),
    fechamento: (turnoId: string) => chamar<FechamentoTurno>(`/turnos/${encodeURIComponent(turnoId)}/fechamento`),
    /** Abre o turno do operador da sessão. Erros: TERMINAL_COM_TURNO_ABERTO, OPERADOR_COM_TURNO_ABERTO. */
    abrirTurno: (abertura: NovaAberturaCaixa) => chamar<TurnoCaixa>('/turnos', 'POST', abertura),
    turnos(filtro: { status?: StatusTurnoCaixa; terminal?: string; operadorId?: string } = {}) {
      const p = new URLSearchParams();
      if (filtro.status) p.set('status', filtro.status);
      if (filtro.terminal) p.set('terminal', filtro.terminal);
      if (filtro.operadorId) p.set('operadorId', filtro.operadorId);
      return chamar<TurnoCaixa[]>(`/turnos${consulta(p)}`);
    },
    turno: (turnoId: string) => chamar<TurnoCaixa>(`/turnos/${id(turnoId)}`),
    suprir: (turnoId: string, m: NovoMovimentoCaixa) =>
      chamar<MovimentoCaixa>(`/turnos/${id(turnoId)}/suprimentos`, 'POST', m),
    /** Até o limite, `CONFIRMADO`; acima dele, `PENDENTE` até um autorizador decidir. */
    sangrar: (turnoId: string, m: NovoMovimentoCaixa) =>
      chamar<MovimentoCaixa>(`/turnos/${id(turnoId)}/sangrias`, 'POST', m),
    movimentos(filtro: { turnoId?: string; status?: StatusMovimentoCaixa; tipo?: TipoMovimentoCaixa } = {}) {
      const p = new URLSearchParams();
      if (filtro.turnoId) p.set('turnoId', filtro.turnoId);
      if (filtro.status) p.set('status', filtro.status);
      if (filtro.tipo) p.set('tipo', filtro.tipo);
      return chamar<MovimentoCaixa[]>(`/movimentos${consulta(p)}`);
    },
    movimento: (movimentoId: string) => chamar<MovimentoCaixa>(`/movimentos/${id(movimentoId)}`),
    /** Exige CAIXA_AUTORIZAR. Lança o impacto no saldo do turno. */
    autorizarSangria: (movimentoId: string) =>
      chamar<MovimentoCaixa>(`/movimentos/${id(movimentoId)}/autorizar`, 'POST'),
    rejeitarSangria: (movimentoId: string, motivo: string) =>
      chamar<MovimentoCaixa>(`/movimentos/${id(movimentoId)}/rejeitar`, 'POST', { motivo }),
  };
}

export type MeioPagamento = 'DINHEIRO' | 'CARTAO_DEBITO' | 'CARTAO_CREDITO' | 'PIX';

export interface NovoItemVenda {
  produtoId: string;
  quantidade: number;
  /** Desconto do item em R$. Exige DESCONTO_APROVAR do operador ou `aprovacaoDesconto` na venda. */
  desconto?: number;
  /** Preço que o PDV exibiu; se o catálogo mudou, a API recusa com `PRECO_ALTERADO`. */
  precoEsperado?: number;
  /**
   * Desconto de promoção (R$) que o PDV aplicou ao item. Se a API calcular outro valor (promoção encerrada, nova ou
   * lista desatualizada), recusa com `PROMOCAO_ALTERADA` em vez de cobrar diferente do que o cliente viu.
   */
  descontoPromocionalEsperado?: number;
}

export interface NovoPagamentoVenda {
  meio: MeioPagamento;
  /** Em dinheiro, o que o cliente entregou (a API calcula o troco). Em cartão ou Pix, o valor já confirmado. */
  valor: number;
  /** Obrigatória em cartão e Pix (NSU, autorização, txid); única por loja e meio. Proibida em dinheiro. */
  referenciaExterna?: string;
}

/** Credenciais do gerente ou supervisor presente que aprova o desconto de um operador sem essa permissão. Não guarde. */
export interface AprovacaoDescontoVenda {
  email: string;
  senha: string;
}

export interface NovaVenda {
  /** Gere uma vez por venda e reutilize no reenvio, inclusive depois de timeout ou queda de rede. */
  chaveOperacao: string;
  turnoId: string;
  itens: NovoItemVenda[];
  /** Pode ficar vazio quando o `fiado` cobre todo o total. */
  pagamentos: NovoPagamentoVenda[];
  /**
   * Cliente cadastrado e ativo da loja (CLI-01). Com ele, qualquer saldo de fiado em aberto bloqueia a venda
   * (`CLIENTE_BLOQUEADO_FIADO`), seja qual for o meio de pagamento. Sem rede o PDV não envia este campo.
   */
  clienteId?: string;
  /** Parte do total a prazo (15 ou 30 dias; omitido usa o padrão da loja). Exige `clienteId`. */
  fiado?: { valor: number; prazoDias?: 15 | 30 };
  /** Obrigatória se houver desconto e o operador não puder aprová-lo; a API valida e audita o aprovador. */
  aprovacaoDesconto?: AprovacaoDescontoVenda;
  /**
   * Presente só na venda concluída sem rede (PDV-04): `realizadaEm` é o horário do terminal (ISO-8601), informativo.
   * A API reconfere política, terminal e meio de pagamento ao receber. Não existe contingência de fiado nem de
   * cliente identificado: essas vendas exigem o saldo confirmado online.
   */
  contingencia?: { realizadaEm: string };
}

export interface ItemVendaRegistrado {
  id: string;
  produtoId: string;
  sku: string;
  descricao: string;
  unidade: Unidade;
  quantidade: number;
  precoUnitario: number;
  /** Desconto total da linha: promocional mais manual. O preço de tabela segue em `precoUnitario`. */
  desconto: number;
  total: number;
  /** Parte do desconto vinda de promoções. Ausente em vendas guardadas antes da CAT-03. */
  descontoPromocional?: number;
  /** Regras aplicadas, na ordem, como estavam na hora da venda. */
  promocoes?: AplicacaoPromocaoRegistrada[];
}

export interface PagamentoVendaRegistrado {
  id: string;
  meio: MeioPagamento;
  valor: number;
  referenciaExterna: string | null;
}

/** Venda concluída: preços e descrições são os da hora da venda. `numero` identifica o comprovante da loja. */
export interface VendaRegistrada {
  id: string;
  numero: number;
  turnoId: string;
  operadorId: string;
  status: 'CONCLUIDA';
  subtotal: number;
  descontoTotal: number;
  /** Parte de `descontoTotal` vinda de promoções (não exige aprovação). */
  descontoPromocional?: number;
  /** Quem aprovou o desconto manual (o operador ou o gerente presente); nulo sem desconto manual. */
  descontoAprovadorId: string | null;
  total: number;
  totalPago: number;
  troco: number;
  criadoEm: string;
  /** `CONTINGENCIA` quando concluída sem rede e enviada depois; `realizadaEm` guarda o horário do terminal. */
  origem: 'ONLINE' | 'CONTINGENCIA';
  realizadaEm: string | null;
  itens: ItemVendaRegistrado[];
  pagamentos: PagamentoVendaRegistrado[];
  /** Cliente identificado na venda; nulo na venda avulsa. */
  clienteId: string | null;
  /** Parte do total deixada a prazo (título de fiado); 0 sem fiado. */
  fiado: number;
}

/** Cliente HTTP das vendas. A API valida loja, permissão, turno, preço e estoque; os métodos só repassam o token. */
export function clienteVendas(
  lojaId: string,
  token: string,
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
) {
  const raiz = `${baseUrl}/api/v1/lojas/${encodeURIComponent(lojaId)}/vendas`;
  const chamar = async <T>(caminho: string, metodo = 'GET', corpo?: unknown): Promise<T> =>
    lerJson<T>(
      await fetchImpl(`${raiz}${caminho}`, {
        method: metodo,
        headers: {
          Authorization: `Bearer ${token}`,
          ...(corpo === undefined ? {} : { 'Content-Type': 'application/json' }),
        },
        ...(corpo === undefined ? {} : { body: JSON.stringify(corpo) }),
      }),
    );

  return {
    /**
     * Finaliza a venda numa transação. Reenviar a mesma `chaveOperacao` com o mesmo conteúdo devolve a venda
     * original sem nova cobrança, baixa de estoque ou comprovante. Erros: ESTOQUE_INSUFICIENTE, PRECO_ALTERADO,
     * TURNO_FECHADO, REFERENCIA_PAGAMENTO_JA_REGISTRADA, CHAVE_OPERACAO_REUTILIZADA, CLIENTE_INVALIDO, CLIENTE_INATIVO,
     * CLIENTE_BLOQUEADO_FIADO, CLIENTE_OBRIGATORIO, CLIENTE_OBRIGATORIO_POR_VALOR, CONTINGENCIA_CLIENTE_NAO_PERMITIDO.
     */
    finalizar: (venda: NovaVenda) => chamar<VendaRegistrada>('', 'POST', venda),
    venda: (vendaId: string) => chamar<VendaRegistrada>(`/${encodeURIComponent(vendaId)}`),
    /** As 50 mais recentes; `numero` localiza a venda da loja pelo número do comprovante, mesmo antiga. */
    vendas(filtro: { turnoId?: string; referenciaPagamento?: string; numero?: number } = {}) {
      const p = new URLSearchParams();
      if (filtro.numero !== undefined) p.set('numero', String(filtro.numero));
      if (filtro.turnoId) p.set('turnoId', filtro.turnoId);
      if (filtro.referenciaPagamento) p.set('referenciaPagamento', filtro.referenciaPagamento);
      return chamar<VendaRegistrada[]>(p.size > 0 ? `?${p.toString()}` : '');
    },
    /** Após timeout de cartão ou Pix: a venda da transação, ou `null` se nada foi registrado (siga para a conciliação). */
    async localizarPorReferencia(referenciaPagamento: string) {
      const achadas = await this.vendas({ referenciaPagamento });
      return achadas[0] ?? null;
    },
  };
}

// ---------- Clientes e fiado (CLI-01) ----------

/**
 * Cliente da loja. Quem não tem CLIENTE_GERENCIAR recebe o documento mascarado (`documentoMascarado`) e nenhum
 * contato (`telefone` e `email` nulos).
 */
export interface Cliente {
  id: string;
  nome: string;
  documento: string;
  documentoMascarado: boolean;
  telefone: string | null;
  email: string | null;
  ativo: boolean;
  criadoEm: string;
  atualizadoEm: string | null;
}

export interface NovoCliente {
  nome: string;
  /** CPF ou CNPJ válido, com ou sem pontuação. */
  documento: string;
  telefone?: string;
  email?: string;
}

/** Campos ausentes ficam como estão. Trocar o documento ou inativar exige CLIENTE_GERENCIAR. */
export interface AlteracaoCliente {
  nome?: string;
  documento?: string;
  telefone?: string;
  email?: string;
  ativo?: boolean;
}

export interface VendaDoCliente {
  id: string;
  numero: number;
  criadoEm: string;
  total: number;
  status: string;
  fiado: number;
}

export interface TituloDoCliente {
  id: string;
  numero: number;
  vendaId: string;
  valor: number;
  saldo: number;
  vencimento: string;
  prazoDias: number | null;
  criadoEm: string;
}

export interface HistoricoCliente {
  clienteId: string;
  fiado: SituacaoFiadoCliente;
  vendas: VendaDoCliente[];
  titulos: TituloDoCliente[];
}

/**
 * Cliente HTTP do cadastro de clientes. Cadastrar e alterar contato: CLIENTE_CADASTRAR ou CLIENTE_GERENCIAR; buscar e
 * consultar também vale para quem opera o PDV; histórico: CLIENTE_GERENCIAR ou FINANCEIRO_CONSULTAR. Erros:
 * CLIENTE_DUPLICADO (informa o cadastro existente), DOCUMENTO_INVALIDO, NOME_INVALIDO, TELEFONE_INVALIDO,
 * EMAIL_INVALIDO, CLIENTE_NAO_ENCONTRADO, CLIENTE_COM_FIADO_ABERTO.
 */
export function clienteClientes(
  lojaId: string,
  token: string,
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
) {
  const raiz = `${baseUrl}/api/v1/lojas/${encodeURIComponent(lojaId)}/clientes`;
  const chamar = async <T>(caminho: string, metodo = 'GET', corpo?: unknown): Promise<T> =>
    lerJson<T>(
      await fetchImpl(`${raiz}${caminho}`, {
        method: metodo,
        headers: {
          Authorization: `Bearer ${token}`,
          ...(corpo === undefined ? {} : { 'Content-Type': 'application/json' }),
        },
        ...(corpo === undefined ? {} : { body: JSON.stringify(corpo) }),
      }),
    );
  const id = encodeURIComponent;

  return {
    cadastrar: (cliente: NovoCliente) => chamar<Cliente>('', 'POST', cliente),
    alterar: (clienteId: string, alteracao: AlteracaoCliente) => chamar<Cliente>(`/${id(clienteId)}`, 'PUT', alteracao),
    cliente: (clienteId: string) => chamar<Cliente>(`/${id(clienteId)}`),
    /** Busca parcial por nome, documento ou telefone; por padrão só clientes ativos. */
    buscar(q: string, opcoes: { incluirInativos?: boolean; limite?: number; deslocamento?: number } = {}) {
      const p = new URLSearchParams();
      if (q) p.set('q', q);
      if (opcoes.incluirInativos) p.set('incluirInativos', 'true');
      if (opcoes.limite) p.set('limite', String(opcoes.limite));
      if (opcoes.deslocamento) p.set('deslocamento', String(opcoes.deslocamento));
      return chamar<Cliente[]>(p.size > 0 ? `?${p.toString()}` : '');
    },
    /** Busca exata pelo CPF ou CNPJ; 404 CLIENTE_NAO_ENCONTRADO se não houver cadastro. */
    porDocumento: (documento: string) => chamar<Cliente>(`/documento/${id(documento)}`),
    /** Saldo em aberto e bloqueio: o PDV avisa antes de fechar a venda. A API revalida na finalização. */
    fiado: (clienteId: string) => chamar<SituacaoFiadoCliente>(`/${id(clienteId)}/fiado`),
    historico: (clienteId: string) => chamar<HistoricoCliente>(`/${id(clienteId)}/historico`),
  };
}

// ---------- Privacidade e segurança operacional (SEC-01) ----------

export type TipoSolicitacaoTitular = 'ACESSO' | 'CORRECAO' | 'ANONIMIZACAO';
export type StatusSolicitacaoTitular = 'ABERTA' | 'ATENDIDA' | 'NEGADA';

/** Pedido de um titular sobre os próprios dados, com o prazo de resposta da loja. */
export interface SolicitacaoTitular {
  id: string;
  clienteId: string;
  tipo: TipoSolicitacaoTitular;
  descricao: string | null;
  status: StatusSolicitacaoTitular;
  /** Data de calendário (AAAA-MM-DD). */
  prazoAte: string;
  abertaPor: string;
  abertaEm: string;
  resolvidaPor: string | null;
  resolvidaEm: string | null;
  resolucao: string | null;
}

/** O que a loja guarda sobre o cliente: cadastro sem máscara, vendas e títulos. Uso imediato; não guardar. */
export interface DadosDoTitular {
  geradoEm: string;
  clienteId: string;
  nome: string | null;
  documento: string | null;
  telefone: string | null;
  email: string | null;
  ativo: boolean;
  anonimizado: boolean;
  criadoEm: string;
  historico: HistoricoCliente;
}

export interface ResultadoDescarte {
  simulado: boolean;
  retencaoSessaoDias: number;
  sessoesVencidas: number;
  clienteSemMovimentoMeses: number;
  clientesElegiveis: number;
  anonimizouClientes: boolean;
  clientesAnonimizados: number;
  operadorRevogadoMeses: number;
  operadoresElegiveis: number;
  anonimizouOperadores: boolean;
  operadoresAnonimizados: number;
}

/** Prazos, encarregado e aviso de privacidade da loja. `versao` 0: ainda não configurada (padrões provisórios). */
export interface PoliticaPrivacidade {
  versao: number;
  prazoSolicitacaoDias: number;
  sessaoRetencaoDias: number;
  clienteSemMovimentoMeses: number;
  operadorRevogadoMeses: number;
  encarregadoNome: string | null;
  encarregadoContato: string | null;
  avisoPrivacidade: string | null;
  atualizadaEm: string | null;
}

export type NovaPoliticaPrivacidade = Omit<PoliticaPrivacidade, 'atualizadaEm'>;

/** Parte da política que quem cadastra clientes lê para informar o titular. */
export interface AvisoPrivacidade {
  versao: number;
  encarregadoNome: string | null;
  encarregadoContato: string | null;
  avisoPrivacidade: string | null;
}

/** Operador com acesso revogado na loja; `elegivel` = sem acesso ativo em nenhuma loja e ainda não anonimizado. */
export interface OperadorRevogado {
  id: string;
  nome: string;
  email: string;
  revogadoEm: string;
  anonimizado: boolean;
  elegivel: boolean;
  alemDoPrazo: boolean;
}

/** Diagnóstico para o suporte: contagens e retenção, sem nome, documento, contato nem identificador de pessoa. */
export interface DiagnosticoSuporte {
  geradoEm: string;
  versaoEsquema: string;
  usuariosAtivos: number;
  sessoesAtivas: number;
  clientes: number;
  clientesAnonimizados: number;
  solicitacoesAbertas: number;
  solicitacoesVencidas: number;
  auditoriaUltimas24h: Record<string, number>;
  retencaoSessaoDias: number;
  clienteSemMovimentoMeses: number;
  prazoSolicitacaoDias: number;
  politicaVersao: number;
}

/**
 * Cliente HTTP da privacidade. Registrar e listar: CLIENTE_GERENCIAR ou PRIVACIDADE_GERENCIAR; resolver, exportar e
 * descartar: PRIVACIDADE_GERENCIAR; suporte: PRIVACIDADE_GERENCIAR ou AUDITORIA_CONSULTAR. Erros: TIPO_INVALIDO,
 * DESCRICAO_INVALIDA, DECISAO_INVALIDA, RESOLUCAO_INVALIDA, CLIENTE_NAO_ENCONTRADO, SOLICITACAO_NAO_ENCONTRADA,
 * SOLICITACAO_JA_RESOLVIDA, CLIENTE_COM_FIADO_ABERTO, PRAZO_INVALIDO, TEXTO_INVALIDO, POLITICA_DESATUALIZADA,
 * MOTIVO_INVALIDO, OPERADOR_NAO_ENCONTRADO, OPERADOR_COM_ACESSO_ATIVO. Política, operadores e anonimização de operador:
 * PRIVACIDADE_GERENCIAR; o aviso também vale para CLIENTE_CADASTRAR.
 */
export function clientePrivacidade(
  lojaId: string,
  token: string,
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
) {
  const raiz = `${baseUrl}/api/v1/lojas/${encodeURIComponent(lojaId)}/privacidade`;
  const chamar = async <T>(caminho: string, metodo = 'GET', corpo?: unknown): Promise<T> =>
    lerJson<T>(
      await fetchImpl(`${raiz}${caminho}`, {
        method: metodo,
        headers: {
          Authorization: `Bearer ${token}`,
          ...(corpo === undefined ? {} : { 'Content-Type': 'application/json' }),
        },
        ...(corpo === undefined ? {} : { body: JSON.stringify(corpo) }),
      }),
    );
  const id = encodeURIComponent;

  return {
    solicitacoes: (status?: StatusSolicitacaoTitular) =>
      chamar<SolicitacaoTitular[]>(status ? `/solicitacoes?${new URLSearchParams({ status }).toString()}` : '/solicitacoes'),
    abrirSolicitacao: (pedido: { clienteId: string; tipo: TipoSolicitacaoTitular; descricao?: string }) =>
      chamar<SolicitacaoTitular>('/solicitacoes', 'POST', pedido),
    resolverSolicitacao: (solicitacaoId: string, decisao: 'ATENDIDA' | 'NEGADA', resolucao: string) =>
      chamar<SolicitacaoTitular>(`/solicitacoes/${id(solicitacaoId)}/resolver`, 'POST', { decisao, resolucao }),
    dadosDoTitular: (clienteId: string) => chamar<DadosDoTitular>(`/clientes/${id(clienteId)}/dados-titular`),
    /** Simula por padrão. `simular=false` apaga as sessões vencidas; `anonimizarClientes` também anonimiza os elegíveis. */
    descartar: (opcoes: { simular: boolean; anonimizarClientes?: boolean; anonimizarOperadores?: boolean }) =>
      chamar<ResultadoDescarte>(
        `/descarte?${new URLSearchParams({
          simular: String(opcoes.simular),
          anonimizarClientes: String(opcoes.anonimizarClientes ?? false),
          anonimizarOperadores: String(opcoes.anonimizarOperadores ?? false),
        }).toString()}`,
        'POST',
      ),
    politica: () => chamar<PoliticaPrivacidade>('/politica'),
    salvarPolitica: (politica: NovaPoliticaPrivacidade) => chamar<PoliticaPrivacidade>('/politica', 'PUT', politica),
    aviso: () => chamar<AvisoPrivacidade>('/aviso'),
    operadores: () => chamar<OperadorRevogado[]>('/operadores'),
    /** Anonimiza o cadastro de um operador com acesso revogado (204, sem corpo). */
    anonimizarOperador: async (usuarioId: string, motivo: string): Promise<void> => {
      const resposta = await fetchImpl(`${raiz}/operadores/${id(usuarioId)}/anonimizar`, {
        method: 'POST',
        headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
        body: JSON.stringify({ motivo }),
      });
      if (!resposta.ok) await lerJson<never>(resposta);
    },
    suporte: () => chamar<DiagnosticoSuporte>('/suporte'),
  };
}

// ---------- Contingência do caixa offline (PDV-04) ----------

/**
 * O que um terminal pode fazer sem rede, na política vigente da loja. Sem política gravada (`versao` 0) nada é
 * permitido. `fechamento` é sempre `MANTER_TURNO_ABERTO`: o fechamento provisório com pendências depende de decisão
 * da loja (#30, #34) e o PDV não deixa fechar o turno com venda de contingência por enviar.
 */
export interface SituacaoContingencia {
  versao: number;
  terminal: string;
  /** Venda avulsa permitida neste terminal (política ligada e terminal autorizado). */
  permitida: boolean;
  terminalPermitido: boolean;
  vendaAvulsa: boolean;
  /** Cartão e Pix só entram em contingência com a referência já confirmada na maquininha ou no PSP. */
  cartaoPix: boolean;
  fechamento: 'MANTER_TURNO_ABERTO';
}

export interface PoliticaContingencia {
  versao: number;
  vendaAvulsa: boolean;
  cartaoPix: boolean;
  terminais: string[];
  atualizadaEm: string | null;
}

export type NovaPoliticaContingencia = Omit<PoliticaContingencia, 'atualizadaEm'>;

/**
 * Cliente HTTP da contingência. Consultar a situação vale para quem opera PDV ou caixa; ler e gravar a política
 * exige LOJA_CONFIGURAR. Erros: VERSAO_DESATUALIZADA, TERMINAIS_OBRIGATORIOS, POLITICA_INCOERENTE, TERMINAL_INVALIDO.
 */
export function clienteContingencia(
  lojaId: string,
  token: string,
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
) {
  const raiz = `${baseUrl}/api/v1/lojas/${encodeURIComponent(lojaId)}/contingencia`;
  const chamar = async <T>(caminho: string, metodo = 'GET', corpo?: unknown): Promise<T> =>
    lerJson<T>(
      await fetchImpl(`${raiz}${caminho}`, {
        method: metodo,
        headers: {
          Authorization: `Bearer ${token}`,
          ...(corpo === undefined ? {} : { 'Content-Type': 'application/json' }),
        },
        ...(corpo === undefined ? {} : { body: JSON.stringify(corpo) }),
      }),
    );

  return {
    situacao: (terminal?: string) => chamar<SituacaoContingencia>(terminal ? `?terminal=${encodeURIComponent(terminal)}` : ''),
    politica: () => chamar<PoliticaContingencia>('/politica'),
    gravarPolitica: (politica: NovaPoliticaContingencia) => chamar<PoliticaContingencia>('/politica', 'PUT', politica),
  };
}

/** Destino físico do item devolvido: REVENDA volta ao saldo de estoque; DESCARTE (avaria, validade) não volta. */
export type DestinoDevolucao = 'REVENDA' | 'DESCARTE';

export interface NovoItemDevolucao {
  /** `id` do item da venda original (`ItemVendaRegistrado.id`). */
  vendaItemId: string;
  quantidade: number;
  destino: DestinoDevolucao;
}

/** Restituição por meio. Em cartão ou Pix, informe a referência do estorno já confirmado (única por loja e meio). */
export interface NovaRestituicao {
  meio: MeioPagamento;
  valor: number;
  referenciaExterna?: string;
}

export interface NovaDevolucao {
  /** Gere uma vez por operação e reutilize no reenvio, inclusive depois de timeout ou queda de rede. */
  chaveOperacao: string;
  /** Turno aberto do aprovador: a restituição em dinheiro sai do numerário dele. */
  turnoId: string;
  motivo: string;
  itens: NovoItemDevolucao[];
  /** Deve somar exatamente o valor devolvido (consulte `elegibilidadeDevolucao`). */
  restituicoes: NovaRestituicao[];
}

export interface NovoCancelamento {
  chaveOperacao: string;
  turnoId: string;
  motivo: string;
  /** Vale para todos os itens; padrão REVENDA. */
  destino?: DestinoDevolucao;
  restituicoes: NovaRestituicao[];
}

export interface ItemDevolvido {
  id: string;
  vendaItemId: string;
  produtoId: string;
  sku: string;
  descricao: string;
  quantidade: number;
  valor: number;
  destino: DestinoDevolucao;
  /** Preço de tabela, desconto promocional e regras da linha original: a devolução mantém o preço aplicado e sua origem. */
  precoUnitario?: number;
  descontoPromocional?: number;
  promocoes?: AplicacaoPromocaoRegistrada[];
}

export interface RestituicaoRegistrada {
  id: string;
  meio: MeioPagamento;
  valor: number;
  referenciaExterna: string | null;
}

/** Evento que referencia a venda original (imutável): cancelamento ou devolução parcial/total. */
export interface DevolucaoRegistrada {
  id: string;
  vendaId: string;
  /** Sequência por venda. */
  numero: number;
  tipo: 'CANCELAMENTO' | 'DEVOLUCAO';
  turnoId: string;
  operadorId: string;
  motivo: string;
  valorTotal: number;
  /**
   * Venda com fiado: parte do valor devolvido que baixou o saldo do título. O restante (valorTotal - valorAbatido) é
   * o excedente, restituído nas `restituicoes` conforme a política da loja.
   */
  valorAbatido?: number;
  criadoEm: string;
  itens: ItemDevolvido[];
  restituicoes: RestituicaoRegistrada[];
  abatimentos?: AbatimentoDevolucao[];
}

/** Parte do saldo de fiado abatida por uma devolução, por parcela do título. */
export interface AbatimentoDevolucao {
  contaId: string;
  parcelaId: string;
  valor: number;
}

export interface ElegibilidadeItem {
  vendaItemId: string;
  produtoId: string;
  sku: string;
  descricao: string;
  unidade: Unidade;
  quantidade: number;
  quantidadeDevolvida: number;
  quantidadeElegivel: number;
  total: number;
  valorDevolvido: number;
  valorElegivel: number;
  precoUnitario?: number;
  descontoPromocional?: number;
  promocoes?: AplicacaoPromocaoRegistrada[];
}

export interface ElegibilidadeMeio {
  meio: MeioPagamento;
  pago: number;
  restituido: number;
  elegivel: number;
}

export interface ElegibilidadeDevolucao {
  vendaId: string;
  numero: number;
  situacao: 'CONCLUIDA' | 'DEVOLVIDA_PARCIAL' | 'DEVOLVIDA' | 'CANCELADA';
  itens: ElegibilidadeItem[];
  meios: ElegibilidadeMeio[];
  /** Venda com fiado: saldo em aberto que uma devolução abate antes de haver excedente; nulo sem fiado. */
  saldoFiadoEmAberto?: number | null;
  /** Política aprovada pela loja para o excedente da devolução de fiado; nulo = ainda não aprovada. */
  politicaExcedenteFiado?: 'RESTITUIR' | null;
}

/**
 * Cliente HTTP de cancelamento e devolução. Registrar exige ESTORNO_APROVAR (Gerente e Administrador) e ser o
 * operador do turno informado. Reenviar a mesma `chaveOperacao` com o mesmo conteúdo devolve o evento original
 * sem repetir estoque, caixa ou restituição. Erros: DEVOLUCAO_ACIMA_DO_ELEGIVEL, RESTITUICAO_DIVERGENTE,
 * RESTITUICAO_ACIMA_DO_PAGO, SALDO_CAIXA_INSUFICIENTE, TURNO_FECHADO, VENDA_JA_TEM_DEVOLUCAO,
 * REFERENCIA_RESTITUICAO_JA_REGISTRADA, CHAVE_OPERACAO_REUTILIZADA.
 */
export function clienteDevolucoes(
  lojaId: string,
  token: string,
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
) {
  const raiz = (vendaId: string) =>
    `${baseUrl}/api/v1/lojas/${encodeURIComponent(lojaId)}/vendas/${encodeURIComponent(vendaId)}`;
  const chamar = async <T>(vendaId: string, caminho: string, metodo = 'GET', corpo?: unknown): Promise<T> =>
    lerJson<T>(
      await fetchImpl(`${raiz(vendaId)}${caminho}`, {
        method: metodo,
        headers: {
          Authorization: `Bearer ${token}`,
          ...(corpo === undefined ? {} : { 'Content-Type': 'application/json' }),
        },
        ...(corpo === undefined ? {} : { body: JSON.stringify(corpo) }),
      }),
    );

  return {
    devolver: (vendaId: string, devolucao: NovaDevolucao) =>
      chamar<DevolucaoRegistrada>(vendaId, '/devolucoes', 'POST', devolucao),
    cancelar: (vendaId: string, cancelamento: NovoCancelamento) =>
      chamar<DevolucaoRegistrada>(vendaId, '/cancelamento', 'POST', cancelamento),
    devolucoes: (vendaId: string) => chamar<DevolucaoRegistrada[]>(vendaId, '/devolucoes'),
    /** O que ainda pode ser devolvido por item e por meio, e a situação derivada da venda. */
    elegibilidadeDevolucao: (vendaId: string) =>
      chamar<ElegibilidadeDevolucao>(vendaId, '/elegibilidade-devolucao'),
  };
}

export interface PeriodoRelatorio {
  /** Datas inclusivas (AAAA-MM-DD) no fuso da loja. */
  de: string;
  ate: string;
  fuso: string;
}

export interface RelatorioVendas {
  periodo: PeriodoRelatorio;
  totais: {
    quantidadeVendas: number;
    bruto: number;
    descontos: number;
    vendido: number;
    quantidadeDevolucoes: number;
    devolvido: number;
    /** vendido - devolvido */
    liquido: number;
  };
  /** Dinheiro recebido já desconta o troco. Devolução e cancelamento entram pela data do evento. */
  porMeio: { meio: MeioPagamento; recebido: number; restituido: number; liquido: number }[];
  porDia: { dia: string; quantidadeVendas: number; vendido: number; devolvido: number; liquido: number }[];
  /** Ambas devem ser 0: o relatório fecha por dentro (vendido = soma dos meios; devolvido = soma das restituições). */
  conferencia: { diferencaMeios: number; diferencaRestituicoes: number };
}

export interface RelatorioEstoque {
  /** Posição atual (agora), não histórica. */
  posicaoEm: string;
  totais: { produtos: number; comSaldoNegativo: number; semSaldo: number; valorVenda: number };
  itens: {
    produtoId: string;
    sku: string;
    descricao: string;
    unidade: string;
    ativo: boolean;
    saldo: number;
    precoAtual: number;
    valorVenda: number;
  }[];
}

export interface RelatorioFechamentos {
  periodo: PeriodoRelatorio;
  totais: {
    quantidade: number;
    esperado: number;
    contado: number;
    diferenca: number;
    vendasDinheiro: number;
    cartaoDebito: number;
    cartaoCredito: number;
    pix: number;
    comDiferenca: number;
  };
  /** Turnos iniciados até o fim do período e ainda sem fechamento (ficam fora dos totais). */
  turnosAbertos: number;
  fechamentos: {
    fechamentoId: string;
    turnoId: string;
    terminal: string;
    operadorId: string;
    operador: string;
    abertoEm: string;
    fechadoEm: string;
    fundoInicial: number;
    vendasDinheiro: number;
    suprimentos: number;
    sangrias: number;
    devolucoes: number;
    /** Dinheiro recebido de contas a receber (fiado e outros títulos) no turno, líquido de estornos (FIN-03). */
    recebimentos: number;
    esperado: number;
    contado: number;
    diferenca: number;
    justificativa: string | null;
    cartaoDebito: number;
    cartaoCredito: number;
    pix: number;
  }[];
}

/**
 * Cliente dos relatórios de operação (exige RELATORIO_CONSULTAR). Os métodos `csv*` devolvem o arquivo como `Blob`
 * (UTF-8 com BOM, separador `;`, vírgula decimal); cada exportação fica na auditoria da loja.
 */
export function clienteRelatorios(
  lojaId: string,
  token: string,
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
) {
  const raiz = `${baseUrl}/api/v1/lojas/${encodeURIComponent(lojaId)}/relatorios`;
  const cabecalho = { Authorization: `Bearer ${token}` };
  const consulta = (p: Record<string, string | boolean | undefined>) => {
    const q = new URLSearchParams();
    for (const [k, v] of Object.entries(p)) if (v !== undefined && v !== '') q.set(k, String(v));
    return q.size > 0 ? `?${q.toString()}` : '';
  };
  const json = async <T>(caminho: string, p: Record<string, string | boolean | undefined> = {}) =>
    lerJson<T>(await fetchImpl(`${raiz}${caminho}${consulta(p)}`, { headers: cabecalho }));
  const csv = async (caminho: string, p: Record<string, string | boolean | undefined> = {}) => {
    const resposta = await fetchImpl(`${raiz}${caminho}${consulta(p)}`, { headers: cabecalho });
    if (!resposta.ok) await lerJson<never>(resposta);
    return resposta.blob();
  };

  return {
    /** Erros: PERIODO_INVALIDO, PERIODO_MUITO_LONGO (máximo de 366 dias). */
    vendas: (de: string, ate: string) => json<RelatorioVendas>('/vendas', { de, ate }),
    csvVendas: (de: string, ate: string, visao: 'DIA' | 'MEIO' = 'DIA') => csv('/vendas/csv', { de, ate, visao }),
    estoque: (filtro: { q?: string; incluirInativos?: boolean } = {}) => json<RelatorioEstoque>('/estoque', filtro),
    csvEstoque: (filtro: { q?: string; incluirInativos?: boolean } = {}) => csv('/estoque/csv', filtro),
    fechamentos: (de: string, ate: string) => json<RelatorioFechamentos>('/fechamentos', { de, ate }),
    csvFechamentos: (de: string, ate: string) => csv('/fechamentos/csv', { de, ate }),
  };
}

export type SituacaoFiscal =
  | 'PENDENTE'
  | 'ENVIANDO'
  | 'AUTORIZADO'
  | 'REJEITADO'
  | 'INCERTO'
  | 'CANCELANDO'
  | 'CANCELAMENTO_INCERTO'
  | 'CANCELADO';

export interface EventoFiscal {
  id: string;
  tipo: 'ENVIO' | 'CONSULTA' | 'CANCELAMENTO';
  resultado: string;
  detalhe: string | null;
  criadoEm: string;
}

export interface DocumentoFiscal {
  id: string;
  vendaId: string;
  correlacao: string;
  situacao: SituacaoFiscal;
  numeroFiscal: string | null;
  chaveAcesso: string | null;
  protocolo: string | null;
  motivo: string | null;
  tentativas: number;
  atualizadoEm: string;
  eventos: EventoFiscal[];
}

/**
 * Cliente HTTP do documento fiscal da venda. Há um documento por venda: emitir de novo nunca cria outro. Rejeição
 * volta `situacao: 'REJEITADO'` com `motivo`; retorno perdido volta `INCERTO` (HTTP 202) e a API consulta o emissor
 * antes de qualquer novo envio. Erros: FISCAL_NAO_CONFIGURADO, VENDA_CANCELADA, EMISSAO_EM_ANDAMENTO,
 * RETORNO_INCERTO, CANCELAMENTO_EXIGE_VENDA_CANCELADA, DOCUMENTO_NAO_AUTORIZADO, EMISSAO_INCERTA,
 * DOCUMENTO_FISCAL_NAO_ENCONTRADO. Emitir exige PDV_OPERAR; cancelar exige ESTORNO_APROVAR.
 */
export function clienteFiscal(
  lojaId: string,
  token: string,
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
) {
  const raiz = (vendaId: string) =>
    `${baseUrl}/api/v1/lojas/${encodeURIComponent(lojaId)}/vendas/${encodeURIComponent(vendaId)}/fiscal`;
  const chamar = async (vendaId: string, caminho = '', metodo = 'GET', corpo?: unknown): Promise<DocumentoFiscal> =>
    lerJson<DocumentoFiscal>(
      await fetchImpl(`${raiz(vendaId)}${caminho}`, {
        method: metodo,
        headers: {
          Authorization: `Bearer ${token}`,
          ...(corpo === undefined ? {} : { 'Content-Type': 'application/json' }),
        },
        ...(corpo === undefined ? {} : { body: JSON.stringify(corpo) }),
      }),
    );

  return {
    documento: (vendaId: string) => chamar(vendaId),
    emitir: (vendaId: string) => chamar(vendaId, '/emissao', 'POST'),
    /** Consulta o emissor e reconcilia um documento com retorno incerto, sem reenviar. */
    consultar: (vendaId: string) => chamar(vendaId, '/consulta', 'POST'),
    cancelar: (vendaId: string, motivo: string) => chamar(vendaId, '/cancelamento', 'POST', { motivo }),
  };
}

// ---------- Carga inicial de produtos e saldos (MIG-01) ----------

export type CampoPlanilhaCarga = 'sku' | 'descricao' | 'unidade' | 'preco' | 'saldo' | 'codigos';

/** Planilha CSV e, opcionalmente, o nome da coluna de cada campo (sem ele, o cabeçalho é reconhecido por sinônimos). */
export interface PlanilhaCarga {
  csv: string;
  mapeamento?: Partial<Record<CampoPlanilhaCarga, string>>;
}

export interface NovaCargaInicial extends PlanilhaCarga {
  /** Gerada uma vez por planilha e reutilizada no reenvio. */
  chaveCarga: string;
  arquivoNome?: string;
}

export interface ProblemaCarga {
  gravidade: 'ERRO' | 'AVISO';
  codigo: string;
  mensagem: string;
}

export interface LinhaAnaliseCarga {
  linha: number;
  sku: string;
  descricao: string;
  situacao: 'NOVO' | 'EXISTENTE' | 'ERRO';
  produtoId?: string | null;
  saldoAtual?: number | null;
  saldoPlanilha?: number | null;
  /** Inventário da planilha menos o saldo atual: o que a importação lançaria. */
  ajuste?: number | null;
  problemas: ProblemaCarga[];
}

export interface AnaliseCarga {
  totalLinhas: number;
  novos: number;
  existentes: number;
  comErro: number;
  comAviso: number;
  ajustes: number;
  saldoAtualTotal: number;
  saldoPlanilhaTotal: number;
  ajusteTotal: number;
  linhas: LinhaAnaliseCarga[];
}

export interface ItemCargaInicial {
  linha: number;
  sku: string;
  descricao: string;
  situacao: 'CRIADO' | 'EXISTENTE' | 'ERRO';
  produtoId?: string | null;
  saldoAnterior?: number | null;
  saldoPlanilha?: number | null;
  ajuste?: number | null;
  erroCodigo?: string | null;
  mensagem?: string | null;
}

export interface CargaInicial {
  id: string;
  chaveCarga: string;
  arquivoNome?: string | null;
  operadorId: string;
  totalLinhas: number;
  produtosCriados: number;
  produtosExistentes: number;
  linhasComErro: number;
  ajustesSaldo: number;
  criadoEm: string;
  /** Vazio na listagem; a consulta de uma carga traz o resultado de cada linha. */
  itens: ItemCargaInicial[];
}

/** Cliente HTTP da carga inicial. Exige catálogo e estoque; a API valida loja e permissão. */
export function clienteMigracao(
  lojaId: string,
  token: string,
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
) {
  const raiz = `${baseUrl}/api/v1/lojas/${encodeURIComponent(lojaId)}/migracao/cargas`;
  const chamar = async <T>(caminho: string, metodo = 'GET', corpo?: unknown): Promise<T> =>
    lerJson<T>(
      await fetchImpl(`${raiz}${caminho}`, {
        method: metodo,
        headers: {
          Authorization: `Bearer ${token}`,
          ...(corpo === undefined ? {} : { 'Content-Type': 'application/json' }),
        },
        ...(corpo === undefined ? {} : { body: JSON.stringify(corpo) }),
      }),
    );

  return {
    /** Não grava nada: mostra novos, existentes, erros, divergências e o ajuste de saldo de cada linha. */
    simular: (planilha: PlanilhaCarga) => chamar<AnaliseCarga>('/simulacao', 'POST', planilha),
    /** Reenviar com a mesma `chaveCarga` (ou a mesma planilha) devolve a carga original, sem somar saldo de novo. */
    importar: (carga: NovaCargaInicial) => chamar<CargaInicial>('', 'POST', carga),
    cargas: () => chamar<CargaInicial[]>(''),
    carga: (cargaId: string) => chamar<CargaInicial>(`/${encodeURIComponent(cargaId)}`),
  };
}

// ---------- Saldos financeiros de abertura (MIG-02) ----------

export type TipoSaldoAbertura = 'RECEBER_FIADO' | 'PAGAR' | 'CREDITO_FORNECEDOR';
/** IMPORTADO virou título; REGISTRADO é só histórico (quitado ou crédito); EXISTENTE já estava importado; SEGREGADO aguarda revisão. */
export type SituacaoSaldoAbertura = 'IMPORTADO' | 'REGISTRADO' | 'EXISTENTE' | 'SEGREGADO' | 'ERRO';

export interface PlanilhaSaldosAbertura {
  /** Último dia do sistema ou da caderneta anterior; não pode ser futura (aaaa-mm-dd). */
  dataCorte: string;
  csv: string;
  /** Campos: tipo, documento, pessoa, referencia, vencimento, original, baixado, saldo. */
  mapeamento?: Record<string, string>;
  /** Total do relatório de origem, para conferir contra a soma das linhas. */
  totalControleReceber?: number;
  totalControlePagar?: number;
  totalControleCredito?: number;
}

export interface NovaCargaSaldosAbertura extends PlanilhaSaldosAbertura {
  /** Gerada uma vez por planilha e reutilizada no reenvio. */
  chaveCarga: string;
  /** Sistema ou caderneta de onde vieram os dados (3 a 120 caracteres). */
  origemDados: string;
  arquivoNome?: string;
}

export interface ProblemaSaldoAbertura {
  gravidade: 'ERRO' | 'SEGREGAR' | 'AVISO';
  codigo: string;
  mensagem: string;
}

export interface LinhaSaldoAbertura {
  linha: number;
  tipo: TipoSaldoAbertura | null;
  pessoa: string;
  documento: string;
  referencia: string;
  vencimento: string | null;
  valorOriginal: number | null;
  valorBaixado: number | null;
  saldo: number | null;
  situacao: SituacaoSaldoAbertura;
  problemas: ProblemaSaldoAbertura[];
}

export interface TotalTipoSaldoAbertura {
  tipo: TipoSaldoAbertura;
  linhas: number;
  saldoOrigem: number;
  saldoImportado: number;
  saldoExistente: number;
  saldoRegistrado: number;
  saldoSegregado: number;
  controle: number | null;
  diferencaControle: number | null;
  /** Só depois da importação: o que de fato entrou nas contas. */
  saldoNoFinanceiro: number | null;
  diferencaFinanceiro: number | null;
}

export interface ConciliacaoSaldosAbertura {
  conciliado: boolean;
  totais: TotalTipoSaldoAbertura[];
  porPessoa: { tipo: TipoSaldoAbertura; pessoa: string; documento: string; linhas: number; saldoOrigem: number; saldoImportado: number; saldoSegregado: number }[];
  porVencimento: { tipo: TipoSaldoAbertura; vencimento: string | null; linhas: number; saldoOrigem: number; saldoImportado: number; saldoSegregado: number }[];
  /** Totais que não fecham. */
  divergencias: string[];
  /** Itens a resolver: segregados, erros e tipos sem total de controle. */
  pendencias: string[];
}

export interface AnaliseSaldosAbertura {
  dataCorte: string;
  totalLinhas: number;
  importaveis: number;
  registrados: number;
  existentes: number;
  segregados: number;
  comErro: number;
  linhas: LinhaSaldoAbertura[];
  conciliacao: ConciliacaoSaldosAbertura;
}

export interface ItemSaldoAbertura {
  id: string;
  linha: number;
  tipo: TipoSaldoAbertura | null;
  pessoaDocumento: string | null;
  pessoaNome: string | null;
  clienteId: string | null;
  fornecedorId: string | null;
  documentoRef: string | null;
  vencimento: string | null;
  valorOriginal: number | null;
  valorBaixado: number | null;
  saldo: number | null;
  situacao: SituacaoSaldoAbertura;
  codigo: string | null;
  mensagem: string | null;
  /** Conta a receber ou a pagar criada para o item importado. */
  contaId: string | null;
}

export interface CargaSaldosAbertura {
  id: string;
  chaveCarga: string;
  arquivoNome: string | null;
  origemDados: string;
  dataCorte: string;
  operadorId: string;
  totalLinhas: number;
  importados: number;
  registrados: number;
  existentes: number;
  segregados: number;
  linhasComErro: number;
  criadoEm: string;
  /** Vazio na listagem; a consulta de uma carga traz cada linha e a conciliação contra o financeiro. */
  itens: ItemSaldoAbertura[];
  conciliacao: ConciliacaoSaldosAbertura | null;
}

/**
 * Cliente HTTP da migração de saldos de abertura. Simular e importar exigem `FINANCEIRO_GERENCIAR`; consultar aceita
 * também `FINANCEIRO_CONSULTAR`. O título importado não é receita nem despesa do período.
 */
export function clienteSaldosAbertura(
  lojaId: string,
  token: string,
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
) {
  const raiz = `${baseUrl}/api/v1/lojas/${encodeURIComponent(lojaId)}/migracao/saldos-abertura`;
  const chamar = async <T>(caminho: string, metodo = 'GET', corpo?: unknown): Promise<T> =>
    lerJson<T>(
      await fetchImpl(`${raiz}${caminho}`, {
        method: metodo,
        headers: {
          Authorization: `Bearer ${token}`,
          ...(corpo === undefined ? {} : { 'Content-Type': 'application/json' }),
        },
        ...(corpo === undefined ? {} : { body: JSON.stringify(corpo) }),
      }),
    );

  return {
    /** Não grava nada: classifica cada linha e concilia o total por tipo, pessoa e vencimento. */
    simular: (planilha: PlanilhaSaldosAbertura) => chamar<AnaliseSaldosAbertura>('/simulacao', 'POST', planilha),
    /** Reenviar com a mesma `chaveCarga` (ou o mesmo conteúdo) devolve a carga original, sem criar título de novo. 422 se o total de controle não fecha. */
    importar: (carga: NovaCargaSaldosAbertura) => chamar<CargaSaldosAbertura>('', 'POST', carga),
    cargas: () => chamar<CargaSaldosAbertura[]>(''),
    carga: (cargaId: string) => chamar<CargaSaldosAbertura>(`/${encodeURIComponent(cargaId)}`),
    /** Linhas que ainda aguardam revisão (sem cliente ou fornecedor, valor divergente). */
    segregados: () => chamar<ItemSaldoAbertura[]>('/segregados'),
  };
}

// ---------- Configuração da loja (CFG-01) ----------

/** Alçadas e fiado da loja. Limites de estorno e ajuste nulos significam sem alçada superior. */
export interface PoliticaLoja {
  /** 0 enquanto a loja nunca gravou a política (valores padrão). Enviar a versão lida ao gravar. */
  versao: number;
  /** Desconto até este percentual do subtotal dispensa a aprovação do gerente. */
  descontoLimitePercentual: number;
  /** Sangria até este valor é lançada sem autorização. */
  sangriaLimite: number;
  /** Estorno acima do valor exige ALCADA_SUPERIOR. */
  estornoLimite: number | null;
  /** Ajuste de estoque acima do valor (variação x preço atual) exige ALCADA_SUPERIOR. */
  ajusteLimite: number | null;
  /** Prazo padrão do fiado. A referência do vencimento segue pendente de decisão da loja. */
  fiadoPrazoDias: 15 | 30;
  exigirTerminalCadastrado: boolean;
  atualizadaEm: string | null;
  atualizadaPor: string | null;
}

export type NovaPoliticaLoja = Omit<PoliticaLoja, 'atualizadaEm' | 'atualizadaPor'>;

/** Data sem expediente cadastrada pela loja (feriado municipal, recesso). */
export interface DiaSemExpedienteLoja {
  data: string;
  descricao: string;
}

/**
 * Dias sem expediente da loja além de domingos e feriados nacionais, que já valem sem cadastro. `diasSemana` usa o dia
 * ISO: 1 = segunda ... 6 = sábado. Vale para vencimentos futuros; títulos emitidos mantêm a data.
 */
export interface CalendarioExpedienteLoja {
  datas: DiaSemExpedienteLoja[];
  diasSemana: number[];
}

/** Valor a partir do qual a venda exige cliente identificado; nulo = identificação opcional fora do fiado. */
export interface PoliticaIdentificacaoLoja {
  valorMinimo: number | null;
}

export interface MeioPagamentoConfigurado {
  meio: MeioPagamento;
  ativo: boolean;
}

export interface TerminalLoja {
  id: string;
  codigo: string;
  nome: string;
  ativo: boolean;
  criadoEm: string;
}

export interface ConfiguracaoLoja {
  loja: { id: string; nome: string; fuso: string };
  politica: PoliticaLoja;
  meiosPagamento: MeioPagamentoConfigurado[];
  terminais: TerminalLoja[];
}

/**
 * Cliente HTTP da configuração da loja. Consultar vale para quem opera PDV, caixa ou estoque; alterar exige
 * LOJA_CONFIGURAR. Erros: VERSAO_DESATUALIZADA (recarregue), PRAZO_FIADO_INVALIDO, PERCENTUAL_INVALIDO,
 * VALOR_INVALIDO, ULTIMO_MEIO_ATIVO, TERMINAL_DUPLICADO. A API aplica as regras; a tela só as reflete.
 */
export function clienteConfiguracao(
  lojaId: string,
  token: string,
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
) {
  const raiz = `${baseUrl}/api/v1/lojas/${encodeURIComponent(lojaId)}/configuracao`;
  const chamar = async <T>(caminho: string, metodo = 'GET', corpo?: unknown): Promise<T> =>
    lerJson<T>(
      await fetchImpl(`${raiz}${caminho}`, {
        method: metodo,
        headers: {
          Authorization: `Bearer ${token}`,
          ...(corpo === undefined ? {} : { 'Content-Type': 'application/json' }),
        },
        ...(corpo === undefined ? {} : { body: JSON.stringify(corpo) }),
      }),
    );

  return {
    obter: () => chamar<ConfiguracaoLoja>(''),
    renomearLoja: (nome: string) => chamar<ConfiguracaoLoja['loja']>('/loja', 'PUT', { nome }),
    definirFuso: (fuso: string) => chamar<ConfiguracaoLoja['loja']>('/fuso', 'PUT', { fuso }),
    gravarPolitica: (politica: NovaPoliticaLoja) => chamar<PoliticaLoja>('/politica', 'PUT', politica),
    calendarioExpediente: () => chamar<CalendarioExpedienteLoja>('/calendario-expediente'),
    gravarCalendarioExpediente: (calendario: CalendarioExpedienteLoja) =>
      chamar<CalendarioExpedienteLoja>('/calendario-expediente', 'PUT', calendario),
    politicaIdentificacao: () => chamar<PoliticaIdentificacaoLoja>('/politica-identificacao'),
    gravarPoliticaIdentificacao: (valorMinimo: number | null) =>
      chamar<PoliticaIdentificacaoLoja>('/politica-identificacao', 'PUT', { valorMinimo }),
    definirMeioPagamento: (meio: MeioPagamento, ativo: boolean) =>
      chamar<MeioPagamentoConfigurado[]>(`/meios-pagamento/${encodeURIComponent(meio)}`, 'PUT', { ativo }),
    criarTerminal: (codigo: string, nome: string) => chamar<TerminalLoja>('/terminais', 'POST', { codigo, nome }),
    atualizarTerminal: (terminalId: string, nome: string, ativo: boolean) =>
      chamar<TerminalLoja>(`/terminais/${encodeURIComponent(terminalId)}`, 'PUT', { nome, ativo }),
  };
}

// ---------- Comprovante e periféricos do caixa (DESK-02) ----------

/** Linha do comprovante: valores em reais como a API devolveu na venda, sem recalcular nada. */
export interface ItemComprovante {
  descricao: string;
  unidade: Unidade;
  quantidade: number;
  precoUnitario: number;
  desconto: number;
  total: number;
}

export interface PagamentoComprovante {
  meio: MeioPagamento;
  valor: number;
  referenciaExterna: string | null;
}

/**
 * Dados do comprovante de uma venda concluída. Vêm sempre da venda registrada pela API (nunca do carrinho),
 * então a reimpressão sai idêntica à original e não gera nova cobrança, baixa de estoque ou movimento de caixa.
 */
export interface ComprovanteDados {
  loja: string;
  operador: string;
  terminal: string;
  /** Número da venda na loja (`VendaRegistrada.numero`). */
  numero: number;
  emitidoEm: string;
  itens: ItemComprovante[];
  subtotal: number;
  descontoTotal: number;
  total: number;
  totalPago: number;
  troco: number;
  pagamentos: PagamentoComprovante[];
  /** Parte do total deixada a prazo (fiado), com o nome do cliente; sem ela a venda foi toda paga. */
  fiado?: { valor: number; cliente: string };
}

/** Por que um periférico não atendeu: o PDV mostra a mensagem e mantém a venda registrada. */
export type CodigoFalhaPeriferico =
  | 'NAO_CONFIGURADO'
  | 'INDISPONIVEL'
  | 'TEMPO_ESGOTADO'
  | 'DADOS_INVALIDOS'
  | 'LEITURA_INVALIDA';

export type ResultadoPeriferico<T = undefined> =
  | ({ ok: true } & (T extends undefined ? object : { valor: T }))
  | { ok: false; codigo: CodigoFalhaPeriferico; mensagem: string };

export type SituacaoPeriferico = 'NAO_CONFIGURADO' | 'CONFIGURADO';

/** Situação dos periféricos configurados neste terminal (só no Desktop). `CONFIGURADO` não prova que respondem. */
export interface StatusPerifericos {
  impressora: SituacaoPeriferico;
  gaveta: SituacaoPeriferico;
  balanca: SituacaoPeriferico;
  /** Largura do cupom em colunas (impressoras de 58 mm usam 32; de 80 mm, 42 ou 48). */
  colunas: number;
}

// ---------- Conciliação de cartão e Pix (FIN-02) ----------

export type MeioConciliacao = 'CARTAO_DEBITO' | 'CARTAO_CREDITO' | 'PIX';
export type StatusConciliacao = 'CONCILIADA' | 'PENDENTE' | 'RESOLVIDA';
export type DivergenciaConciliacao = 'SEM_REGISTRO' | 'VALOR_DIFERENTE';
export type AcaoResolucao = 'ACEITAR_DIVERGENCIA' | 'ESTORNADA_EXTERNAMENTE';

export interface ArquivoConciliacao {
  id: string;
  adquirente: string;
  nomeArquivo: string | null;
  linhas: number;
  conciliadas: number;
  pendentes: number;
  /** Transações do arquivo que já existiam (arquivos que se sobrepõem): nada foi duplicado. */
  ignoradas: number;
  /** Referências já importadas com valor bruto diferente; a existente foi mantida. */
  referenciasConflitantes: string[];
  /** `true` quando o mesmo conteúdo já tinha sido importado: nada novo foi gravado. */
  repetido: boolean;
}

export interface TransacaoConciliacao {
  id: string;
  arquivoId: string;
  linha: number;
  tipo: 'VENDA' | 'ESTORNO';
  meio: MeioConciliacao;
  referenciaExterna: string;
  dataTransacao: string;
  dataCredito: string | null;
  valorBruto: number;
  taxa: number;
  valorLiquido: number;
  status: StatusConciliacao;
  divergencia: DivergenciaConciliacao | null;
  /** Valor do pagamento ou da restituição encontrado no PDV, quando há. */
  valorSistema: number | null;
  vendaId: string | null;
  resolucaoAcao: AcaoResolucao | null;
  resolucaoMotivo: string | null;
}

export interface ResumoConciliacao {
  de: string | null;
  ate: string | null;
  bruto: number;
  taxas: number;
  estornos: number;
  /** Vendas líquidas menos estornos líquidos, por data da transação. */
  recebimentoLiquido: number;
  conciliadas: number;
  pendentes: number;
  resolvidas: number;
  porMeio: { meio: MeioConciliacao; bruto: number; taxas: number; liquido: number }[];
  /** Pagamentos de cartão ou Pix do PDV sem transação no extrato importado. */
  pagamentosSemRetorno: {
    vendaId: string;
    numeroVenda: number;
    meio: MeioConciliacao;
    referenciaExterna: string;
    valor: number;
  }[];
  /** Tentativas da maquininha (PDV-05) ainda sem desfecho: o terminal pode ter cobrado sem venda registrada. */
  tentativasCartaoPendentes: {
    id: string;
    terminal: string;
    meio: MeioPagamento;
    valor: number;
    status: 'INICIADA' | 'PENDENTE';
    motivo: string | null;
    criadaEm: string;
  }[];
}

/**
 * Cliente HTTP da conciliação. Importar, reprocessar e resolver exigem CONCILIACAO_GERENCIAR; consultar aceita
 * também RELATORIO_CONSULTAR. A conciliação só lê o PDV: nunca cobra, baixa estoque nem cria venda.
 */
export function clienteConciliacao(
  lojaId: string,
  token: string,
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
) {
  const raiz = `${baseUrl}/api/v1/lojas/${encodeURIComponent(lojaId)}/conciliacao`;
  const chamar = async <T>(caminho: string, metodo = 'GET', corpo?: unknown): Promise<T> =>
    lerJson<T>(
      await fetchImpl(`${raiz}${caminho}`, {
        method: metodo,
        headers: {
          Authorization: `Bearer ${token}`,
          ...(corpo === undefined ? {} : { 'Content-Type': 'application/json' }),
        },
        ...(corpo === undefined ? {} : { body: JSON.stringify(corpo) }),
      }),
    );
  const periodo = (de?: string, ate?: string) => {
    const p = new URLSearchParams();
    if (de) p.set('de', de);
    if (ate) p.set('ate', ate);
    return p;
  };

  return {
    /**
     * Importa o extrato (CSV `tipo;meio;referencia;data;data_credito;bruto;taxa;liquido`). Importar o mesmo conteúdo
     * de novo devolve o arquivo original com `repetido: true`. Erros: ARQUIVO_INVALIDO, CABECALHO_INVALIDO.
     */
    importar: (adquirente: string, csv: string, nomeArquivo?: string) =>
      chamar<ArquivoConciliacao>('/arquivos', 'POST', { adquirente, csv, ...(nomeArquivo ? { nomeArquivo } : {}) }),
    arquivo: (arquivoId: string) => chamar<ArquivoConciliacao>(`/arquivos/${encodeURIComponent(arquivoId)}`),
    transacoes(filtro: { status?: StatusConciliacao; meio?: MeioConciliacao; de?: string; ate?: string; vendaId?: string; limite?: number; deslocamento?: number } = {}) {
      const p = periodo(filtro.de, filtro.ate);
      if (filtro.limite !== undefined) p.set('limite', String(filtro.limite));
      if (filtro.deslocamento) p.set('deslocamento', String(filtro.deslocamento));
      if (filtro.status) p.set('status', filtro.status);
      if (filtro.meio) p.set('meio', filtro.meio);
      if (filtro.vendaId) p.set('vendaId', filtro.vendaId);
      return chamar<TransacaoConciliacao[]>(`/transacoes${p.size > 0 ? `?${p.toString()}` : ''}`);
    },
    transacao: (transacaoId: string) => chamar<TransacaoConciliacao>(`/transacoes/${encodeURIComponent(transacaoId)}`),
    resumo(de?: string, ate?: string) {
      const p = periodo(de, ate);
      return chamar<ResumoConciliacao>(`/resumo${p.size > 0 ? `?${p.toString()}` : ''}`);
    },
    /** Reavalia as pendências contra o PDV atual (idempotente). */
    reprocessar: () =>
      chamar<{ avaliadas: number; conciliadas: number; pendentes: number }>('/reprocessamento', 'POST'),
    /** Encerra uma pendência com motivo. Erros: TRANSACAO_NAO_PENDENTE, ACAO_INCOMPATIVEL. */
    resolver: (transacaoId: string, acao: AcaoResolucao, motivo: string) =>
      chamar<TransacaoConciliacao>(`/transacoes/${encodeURIComponent(transacaoId)}/resolucao`, 'POST', { acao, motivo }),
  };
}

// ---------- Fechamento financeiro e margem gerencial (FIN-04) ----------

export type CriterioCusto = 'CUSTO_MEDIO' | 'ULTIMA_COMPRA';
export type ClasseDespesa = 'OPERACIONAL' | 'ADMINISTRATIVA' | 'FINANCEIRA' | 'TRIBUTARIA' | 'OUTRA';
export type ClasseAjuste =
  | 'RECEITA'
  | 'CUSTO_MERCADORIA'
  | 'TAXA'
  | 'PERDA'
  | 'DESPESA_OPERACIONAL'
  | 'DESPESA_ADMINISTRATIVA'
  | 'DESPESA_FINANCEIRA'
  | 'DESPESA_TRIBUTARIA'
  | 'DESPESA_OUTRA';
export type SituacaoFechamento = 'FECHADO' | 'REABERTO';

export interface PoliticaCusto {
  /** Nulo até o responsável da loja decidir: sem critério a margem não é calculada e o fechamento é recusado. */
  criterioCusto: CriterioCusto | null;
  atualizadoPor: string | null;
  atualizadoEm: string | null;
}

export interface ClasseDeCategoria {
  categoria: string;
  classe: ClasseDespesa;
  atualizadoPor: string;
  atualizadoEm: string;
}

export interface ValorApurado {
  chave: string;
  descricao: string;
  valor: number;
}

/** Competência: custo, lucro e resultado são nulos enquanto o critério de custo não estiver definido. */
export interface CompetenciaApurada {
  vendas: number;
  devolucoes: number;
  ajustesReceita: number;
  receitaLiquida: number;
  custoMercadoria: number | null;
  lucroBruto: number | null;
  margemBrutaPercentual: number | null;
  taxas: number;
  perdas: ValorApurado[];
  totalPerdas: number | null;
  contribuicao: number | null;
  contribuicaoPercentual: number | null;
  despesas: ValorApurado[];
  totalDespesas: number;
  resultado: number | null;
}

export interface CaixaApurado {
  vendasDinheiro: number;
  devolucoesDinheiro: number;
  recebimentos: number;
  estornosRecebimentos: number;
  pagamentos: number;
  estornosPagamentos: number;
  entradas: number;
  saidas: number;
  saldoMovimento: number;
}

/** `diferenca = esperado - apurado`; qualquer diferença só fecha com `aceitarDivergencias` e justificativa. */
export interface ConferenciaFechamento {
  codigo: string;
  descricao: string;
  esperado: number;
  apurado: number;
  diferenca: number;
}

/** Impedimento que justificativa nenhuma supera (despesa sem classe, turno aberto, período em curso). */
export interface PendenciaFechamento {
  codigo:
    | 'DESPESAS_NAO_CLASSIFICADAS'
    | 'TURNO_ABERTO_NO_PERIODO'
    | 'PERIODO_NAO_ENCERRADO';
  mensagem: string;
}

export interface MargemProduto {
  produtoId: string;
  sku: string;
  descricao: string;
  quantidade: number;
  receita: number;
  custo: number;
  lucro: number;
  margemPercentual: number | null;
}

export interface AjusteFechamento {
  id: string;
  fechamentoId: string;
  classe: ClasseAjuste;
  valor: number;
  descricao: string;
  justificativa: string;
  dataLancamento: string;
  operadorId: string;
  criadoEm: string;
}

export interface ApuracaoFinanceira {
  de: string;
  ate: string;
  criterioCusto: CriterioCusto | null;
  custoCompleto: boolean;
  competencia: CompetenciaApurada;
  caixa: CaixaApurado;
  conferencias: ConferenciaFechamento[];
  pendencias: PendenciaFechamento[];
  produtos: MargemProduto[];
  ajustes: { id: string; fechamentoId: string; classe: ClasseAjuste; valor: number; descricao: string; dataLancamento: string }[];
  semDivergencias: boolean;
  aptoParaFechar: boolean;
}

export interface ResumoFechamento {
  id: string;
  numero: number;
  de: string;
  ate: string;
  status: SituacaoFechamento;
  criterioCusto: CriterioCusto;
  divergenciasAceitas: boolean;
  receitaLiquida: number;
  custoMercadoria: number;
  lucroBruto: number;
  resultado: number;
  fechadoEm: string;
  reabertoEm: string | null;
}

/** A fotografia (`apuracao`) é imutável: ajustes lançados depois aparecem em `ajustes`, não nela. */
export interface FechamentoFinanceiro extends Omit<ResumoFechamento, 'reabertoEm'> {
  justificativa: string;
  fechadoPor: string;
  reabertoPor: string | null;
  reabertoEm: string | null;
  reaberturaJustificativa: string | null;
  apuracao: ApuracaoFinanceira;
  ajustes: AjusteFechamento[];
}

export interface NovoFechamento {
  de: string;
  ate: string;
  chaveOperacao: string;
  /** De 10 a 300 caracteres. */
  justificativa: string;
  aceitarDivergencias?: boolean;
}

export interface NovoAjusteFechamento {
  chaveOperacao: string;
  classe: ClasseAjuste;
  /** Diferente de zero, até 2 casas. Em RECEITA aumenta a receita; nas demais classes, o custo ou a despesa. */
  valor: number;
  descricao: string;
  justificativa: string;
}

/**
 * Cliente HTTP do fechamento financeiro e da margem gerencial. Fechar, ajustar e definir o critério de custo exigem
 * FECHAMENTO_FINANCEIRO; reabrir, FECHAMENTO_REABRIR; classificar despesas, FINANCEIRO_GERENCIAR; consultar,
 * FINANCEIRO_CONSULTAR, RELATORIO_CONSULTAR ou FECHAMENTO_FINANCEIRO. Erros: PERIODO_FECHADO (lançamento direto em
 * período fechado, em `clienteFinanceiro`/`clienteContasReceber`), FECHAMENTO_COM_PENDENCIAS,
 * FECHAMENTO_COM_DIVERGENCIAS, PERIODO_JA_FECHADO, JUSTIFICATIVA_OBRIGATORIA, CHAVE_OPERACAO_REUTILIZADA,
 * FECHAMENTO_NAO_VIGENTE, REABRIR_MAIS_RECENTE_PRIMEIRO.
 */
export function clienteFechamento(
  lojaId: string,
  token: string,
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
) {
  const raiz = `${baseUrl}/api/v1/lojas/${encodeURIComponent(lojaId)}/financeiro`;
  const chamar = async <T>(caminho: string, metodo = 'GET', corpo?: unknown): Promise<T> =>
    lerJson<T>(
      await fetchImpl(`${raiz}${caminho}`, {
        method: metodo,
        headers: {
          Authorization: `Bearer ${token}`,
          ...(corpo === undefined ? {} : { 'Content-Type': 'application/json' }),
        },
        ...(corpo === undefined ? {} : { body: JSON.stringify(corpo) }),
      }),
    );
  const id = encodeURIComponent;

  return {
    politicaCusto: () => chamar<PoliticaCusto>('/politica-custo'),
    definirCriterioCusto: (criterioCusto: CriterioCusto) =>
      chamar<PoliticaCusto>('/politica-custo', 'PUT', { criterioCusto }),
    classesDeDespesa: () => chamar<ClasseDeCategoria[]>('/classificacao-despesas'),
    /** Categoria vazia vale para a despesa sem categoria. */
    classificarDespesa: (categoria: string, classe: ClasseDespesa) =>
      chamar<ClasseDeCategoria>('/classificacao-despesas', 'PUT', { categoria, classe }),
    /** Apura sem fechar (máximo de 366 dias): competência, caixa, conferências e pendências. */
    apurar: (de: string, ate: string) =>
      chamar<ApuracaoFinanceira>(`/apuracao?${new URLSearchParams({ de, ate }).toString()}`),
    fechar: (fechamento: NovoFechamento) => chamar<FechamentoFinanceiro>('/fechamentos', 'POST', fechamento),
    fechamentos: (filtro: { limite?: number; deslocamento?: number } = {}) => {
      const p = new URLSearchParams();
      if (filtro.limite !== undefined) p.set('limite', String(filtro.limite));
      if (filtro.deslocamento !== undefined) p.set('deslocamento', String(filtro.deslocamento));
      const qs = p.toString();
      return chamar<ResumoFechamento[]>(`/fechamentos${qs ? `?${qs}` : ''}`);
    },
    fechamento: (fechamentoId: string) => chamar<FechamentoFinanceiro>(`/fechamentos/${id(fechamentoId)}`),
    /** Só o fechamento mais recente reabre. */
    reabrir: (fechamentoId: string, reabertura: { chaveOperacao: string; justificativa: string }) =>
      chamar<FechamentoFinanceiro>(`/fechamentos/${id(fechamentoId)}/reabertura`, 'POST', reabertura),
    ajustar: (fechamentoId: string, ajuste: NovoAjusteFechamento) =>
      chamar<{ ajuste: AjusteFechamento; repetido: boolean }>(`/fechamentos/${id(fechamentoId)}/ajustes`, 'POST', ajuste),
  };
}

// ---------- Tema da loja (UX-02) ----------

/**
 * Cliente do dashboard gerencial (REL-02; exige RELATORIO_CONSULTAR na loja da sessão). `de` e `ate` são datas
 * inclusivas (AAAA-MM-DD) no fuso da loja; período inválido responde PERIODO_INVALIDO e outra loja, ACESSO_NEGADO.
 */
export function clienteDashboard(lojaId: string, token: string, baseUrl = '', fetchImpl: typeof fetch = fetch) {
  const raiz = `${baseUrl}/api/v1/lojas/${encodeURIComponent(lojaId)}/dashboard`;
  return {
    consultar: async (de: string, ate: string): Promise<DashboardGerencial> =>
      lerJson<DashboardGerencial>(await fetchImpl(`${raiz}?${new URLSearchParams({ de, ate }).toString()}`, { headers: { Authorization: `Bearer ${token}` } })),
  };
}

export * from './tema';
export * from './dashboard';
export * from './logo';
import type { DashboardGerencial } from './dashboard';
import type { Tema as TemaDaLoja } from './tema';
import type { Logo as LogoDaLoja, LogoTipo } from './logo';

/** Cliente HTTP do tema. Qualquer usuário da loja consulta; gravar exige LOJA_CONFIGURAR (a API decide). */
export function clienteTema(lojaId: string, token: string, baseUrl = '', fetchImpl: typeof fetch = fetch) {
  const raiz = `${baseUrl}/api/v1/lojas/${encodeURIComponent(lojaId)}/tema`;
  const cabecalho = { Authorization: `Bearer ${token}` };
  return {
    async obter(): Promise<TemaDaLoja> {
      return lerJson<TemaDaLoja>(await fetchImpl(raiz, { headers: cabecalho }));
    },
    /** `versao` é a que o cliente leu; versão velha dá ErroApi 409 VERSAO_DESATUALIZADA. Restaurar o padrão grava a cor padrão. */
    async salvar(versao: number, corPrimaria: string): Promise<TemaDaLoja> {
      return lerJson<TemaDaLoja>(
        await fetchImpl(raiz, {
          method: 'PUT',
          headers: { ...cabecalho, 'Content-Type': 'application/json' },
          body: JSON.stringify({ versao, corPrimaria }),
        }),
      );
    },
  };
}

/** Cliente HTTP do logotipo da loja. Qualquer usuário da loja consulta; gravar e restaurar exigem LOJA_CONFIGURAR (a API decide). */
export function clienteLogo(lojaId: string, token: string, baseUrl = '', fetchImpl: typeof fetch = fetch) {
  const raiz = `${baseUrl}/api/v1/lojas/${encodeURIComponent(lojaId)}/logo`;
  const cabecalho = { Authorization: `Bearer ${token}` };
  return {
    async obter(): Promise<LogoDaLoja> {
      return lerJson<LogoDaLoja>(await fetchImpl(raiz, { headers: cabecalho }));
    },
    /** `versao` é a que o cliente leu (409 VERSAO_DESATUALIZADA se velha); `dados` é o arquivo em base64. */
    async salvar(versao: number, tipo: LogoTipo, dados: string): Promise<LogoDaLoja> {
      return lerJson<LogoDaLoja>(
        await fetchImpl(raiz, {
          method: 'PUT',
          headers: { ...cabecalho, 'Content-Type': 'application/json' },
          body: JSON.stringify({ versao, tipo, dados }),
        }),
      );
    },
    /** Volta à marca padrão da loja. */
    async restaurarPadrao(versao: number): Promise<LogoDaLoja> {
      return lerJson<LogoDaLoja>(await fetchImpl(`${raiz}?versao=${encodeURIComponent(String(versao))}`, { method: 'DELETE', headers: cabecalho }));
    },
  };
}

/** Situação da tentativa de cobrança no terminal. INICIADA e PENDENTE estão em aberto e bloqueiam nova cobrança no terminal. */
export type SituacaoCartao = 'INICIADA' | 'PENDENTE' | 'APROVADA' | 'RECUSADA' | 'CANCELADA' | 'ESTORNADA';

/** Tentativa de cobrança no terminal. Nunca traz PAN, CVV ou segredo: só bandeira e os quatro últimos dígitos. */
export interface TransacaoCartao {
  id: string;
  turnoId: string;
  terminal: string;
  operadorId: string;
  chaveOperacao: string;
  provedor: string;
  meio: 'CARTAO_DEBITO' | 'CARTAO_CREDITO';
  valor: number;
  parcelas: number;
  status: SituacaoCartao;
  /** NSU ou autorização do provedor: vai em `referenciaExterna` do pagamento da venda. */
  referenciaProvedor: string | null;
  bandeira: string | null;
  ultimosDigitos: string | null;
  motivo: string | null;
  resolucaoManual: boolean;
  valorEstornado: number;
  vendaId: string | null;
  criadaEm: string;
  atualizadaEm: string;
}

export interface EventoCartao {
  id: string;
  tipo: 'INICIO' | 'RETORNO' | 'CONSULTA' | 'CANCELAMENTO' | 'ESTORNO' | 'RESOLUCAO_MANUAL' | 'VINCULO_VENDA';
  status: SituacaoCartao;
  valor: number | null;
  chaveOperacao: string | null;
  operadorId: string | null;
  referencia: string | null;
  detalhe: string | null;
  criadoEm: string;
}

export interface NovaCobrancaCartao {
  /** Gerada uma vez por tentativa e reutilizada no reenvio: reenviar nunca cobra de novo. */
  chaveOperacao: string;
  turnoId: string;
  meio: 'CARTAO_DEBITO' | 'CARTAO_CREDITO';
  valor: number;
  /** Só crédito; limitado pela configuração da loja (1 até o parcelamento do piloto ser aprovado). */
  parcelas?: number;
}

/**
 * Cliente HTTP da maquininha de cartão (PDV-05). A API grava a tentativa antes de falar com o terminal e valida loja,
 * permissão e turno; os métodos só repassam o token. Fluxo do PDV: `cobrar` → com `APROVADA`, finalizar a venda em
 * `clienteVendas` com `referenciaExterna = referenciaProvedor` e o mesmo valor; com `PENDENTE` (sem retorno), `consultar`
 * antes de qualquer nova cobrança. Erros: MAQUININHA_NAO_CONFIGURADA, TRANSACAO_CARTAO_PENDENTE,
 * CHAVE_OPERACAO_REUTILIZADA, PARCELAS_INVALIDAS, VALOR_INVALIDO, MAQUININHA_INDISPONIVEL (503, nada muda).
 */
export function clienteMaquininha(
  lojaId: string,
  token: string,
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
) {
  const raiz = `${baseUrl}/api/v1/lojas/${encodeURIComponent(lojaId)}/maquininha/transacoes`;
  const chamar = async <T>(caminho: string, metodo = 'GET', corpo?: unknown): Promise<T> =>
    lerJson<T>(
      await fetchImpl(`${raiz}${caminho}`, {
        method: metodo,
        headers: {
          Authorization: `Bearer ${token}`,
          ...(corpo === undefined ? {} : { 'Content-Type': 'application/json' }),
        },
        ...(corpo === undefined ? {} : { body: JSON.stringify(corpo) }),
      }),
    );
  const id = (transacaoId: string) => encodeURIComponent(transacaoId);

  return {
    /** Envia o valor exato ao terminal (PDV_OPERAR, operador do turno aberto). Reenviar a mesma chave devolve a original. */
    cobrar: (cobranca: NovaCobrancaCartao) => chamar<TransacaoCartao>('', 'POST', cobranca),
    /** Pendências para a conciliação: `apenasEmAberto` traz INICIADA e PENDENTE. */
    transacoes(filtro: { turnoId?: string; situacao?: SituacaoCartao; apenasEmAberto?: boolean } = {}) {
      const p = new URLSearchParams();
      if (filtro.turnoId) p.set('turnoId', filtro.turnoId);
      if (filtro.situacao) p.set('situacao', filtro.situacao);
      if (filtro.apenasEmAberto) p.set('apenasEmAberto', 'true');
      return chamar<TransacaoCartao[]>(p.size > 0 ? `?${p.toString()}` : '');
    },
    transacao: (transacaoId: string) =>
      chamar<{ transacao: TransacaoCartao; eventos: EventoCartao[] }>(`/${id(transacaoId)}`),
    /** Consulta o terminal pela tentativa original, sem cobrar. Use após timeout, queda ou reinício. */
    consultar: (transacaoId: string) => chamar<TransacaoCartao>(`/${id(transacaoId)}/consulta`, 'POST'),
    /** Cancela a tentativa em aberto; desfazer aprovação sem venda exige também ESTORNO_APROVAR. */
    cancelar: (transacaoId: string, motivo: string) =>
      chamar<TransacaoCartao>(`/${id(transacaoId)}/cancelamento`, 'POST', { motivo }),
    /** Estorno total ou parcial de aprovação já ligada a venda (ESTORNO_APROVAR). `referenciaEstorno` vai na restituição da devolução. */
    estornar: (transacaoId: string, estorno: { chaveOperacao: string; valor?: number; motivo: string }) =>
      chamar<{ transacao: TransacaoCartao; referenciaEstorno: string; repetido: boolean }>(
        `/${id(transacaoId)}/estorno`,
        'POST',
        estorno,
      ),
    /** Registro manual autorizado (CAIXA_AUTORIZAR) para queda de internet ou falha do terminal (#30). */
    resolverManualmente: (
      transacaoId: string,
      resolucao: { acao: 'COBRADA' | 'NAO_COBRADA'; referencia?: string; motivo: string },
    ) => chamar<TransacaoCartao>(`/${id(transacaoId)}/resolucao-manual`, 'POST', resolucao),
  };
}
