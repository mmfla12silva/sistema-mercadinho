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
  | 'RELATORIO_CONSULTAR';

/** Corpo padrão de erro da API. */
export interface ErroResposta {
  codigo: string;
  mensagem: string;
}

/** Erro HTTP da API com o código estável (CREDENCIAIS_INVALIDAS, ACESSO_NEGADO, NAO_AUTENTICADO...). */
export class ErroApi extends Error {
  constructor(
    readonly status: number,
    readonly codigo: string,
    mensagem: string,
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
  loja: { id: string; nome: string };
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
    throw new ErroApi(resposta.status, erro.codigo ?? 'ERRO', erro.mensagem ?? `API respondeu ${resposta.status}`);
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

/** Atalho para a interface: a permissão só habilita o controle; a API decide de fato. */
export function temPermissao(sessao: Pick<SessaoResposta, 'permissoes'>, permissao: Permissao): boolean {
  return sessao.permissoes.includes(permissao);
}
