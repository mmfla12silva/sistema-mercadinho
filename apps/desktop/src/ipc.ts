import type { ComprovanteDados } from '@mercadinho/contracts';
import { validarComprovante } from './perifericos/comprovante';

/**
 * Canais IPC permitidos. Qualquer outro canal não existe no preload.
 * Só há operações nomeadas: saúde da API, guarda da sessão do operador, perfil em uso (para o menu) e periféricos do caixa
 * (sem leitura de arquivos, sem shell, sem bytes crus para a impressora).
 */
export const CANAIS = {
  consultarSaude: 'mercadinho:saude:consultar',
  sessaoLer: 'mercadinho:sessao:ler',
  sessaoGuardar: 'mercadinho:sessao:guardar',
  sessaoLimpar: 'mercadinho:sessao:limpar',
  informarPerfil: 'mercadinho:sessao:informar-perfil',
  perifericosStatus: 'mercadinho:perifericos:status',
  imprimirComprovante: 'mercadinho:perifericos:imprimir-comprovante',
  imprimirTeste: 'mercadinho:perifericos:imprimir-teste',
  abrirGaveta: 'mercadinho:perifericos:abrir-gaveta',
  lerPeso: 'mercadinho:perifericos:ler-peso',
} as const;

/** A interface empacotada é servida por este esquema; o renderer nunca roda em file: nem em http:. */
export const ESQUEMA = 'mercadinho-app';
export const HOST_INTERFACE = 'interface';
export const ORIGEM_INTERFACE = `${ESQUEMA}://${HOST_INTERFACE}`;

/** Política de conteúdo da interface: só recursos próprios; chamadas à API passam pelo mesmo esquema. */
export const CSP = [
  "default-src 'self'",
  "script-src 'self'",
  "style-src 'self' 'unsafe-inline'",
  "img-src 'self' data: blob:",
  "connect-src 'self'",
  "object-src 'none'",
  "base-uri 'none'",
  "form-action 'none'",
  "frame-ancestors 'none'",
].join('; ');

const API_PADRAO = 'http://localhost:8080';

/** Só aceita URLs http(s) de API; evita que variável de ambiente ou configuração aponte para file:, data: etc. */
export function resolverApiUrl(valor: string | undefined): string {
  if (!valor) return API_PADRAO;
  try {
    const url = new URL(valor);
    if (url.protocol !== 'http:' && url.protocol !== 'https:') return API_PADRAO;
    return url.origin;
  } catch {
    return API_PADRAO;
  }
}

/** Escolhe a API: variável de ambiente, depois `apiUrl` do config.json do terminal, depois o padrão local. */
export function escolherApiUrl(ambiente: string | undefined, config: unknown): string {
  if (ambiente) return resolverApiUrl(ambiente);
  if (typeof config === 'object' && config !== null && 'apiUrl' in config) {
    const valor = (config as { apiUrl: unknown }).apiUrl;
    if (typeof valor === 'string') return resolverApiUrl(valor);
  }
  return API_PADRAO;
}

/** No Node, `URL.origin` de esquema não padrão é "null": compara esquema e host. */
function daInterface(url: URL): boolean {
  return url.protocol === `${ESQUEMA}:` && url.host === HOST_INTERFACE;
}

/** Só a própria interface empacotada pode chamar os canais IPC. */
export function origemConfiavel(urlDoFrame: string | undefined): boolean {
  if (!urlDoFrame) return false;
  try {
    return daInterface(new URL(urlDoFrame));
  } catch {
    return false;
  }
}

/**
 * Traduz uma chamada `mercadinho-app://interface/api/...` para a API configurada.
 * Só caminhos `/api/` são encaminhados; o destino é sempre a origem da API, nunca outra.
 */
export function urlDaApi(urlRequisicao: string, apiUrl: string): string | null {
  let url: URL;
  try {
    url = new URL(urlRequisicao);
  } catch {
    return null;
  }
  if (!daInterface(url)) return null;
  if (!url.pathname.startsWith('/api/')) return null;
  return `${apiUrl}${url.pathname}${url.search}`;
}

/** Cabeçalhos que não devem seguir para a API: a origem da interface não é uma origem web. */
export const CABECALHOS_NAO_ENCAMINHADOS = ['origin', 'referer', 'host', 'connection', 'content-length'] as const;

/**
 * Instantâneo da última resposta de `GET /auth/sessao` aceita pela API (operador, loja, perfil e permissões).
 * Permite reabrir o terminal sem rede com o mesmo escopo de dados locais; a API volta a decidir tudo na
 * reconexão e em cada operação protegida.
 */
export interface SessaoVerificada {
  usuario: { id: string; nome: string; email: string };
  loja: { id: string; nome: string };
  perfil: { id: string; nome: string };
  permissoes: string[];
}

export interface SessaoGuardada {
  token: string;
  expiraEm: string;
  /** Ausente em sessões guardadas antes do DESK-03: sem rede, essas não reabrem. */
  sessao?: SessaoVerificada;
}

const MAX_PERMISSOES = 200;

function texto(valor: unknown, max = 200): string | null {
  return typeof valor === 'string' && valor.length > 0 && valor.length <= max ? valor : null;
}

function campos(origem: unknown, nomes: string[]): Record<string, string> | null {
  if (typeof origem !== 'object' || origem === null) return null;
  const saida: Record<string, string> = {};
  for (const nome of nomes) {
    const t = texto((origem as Record<string, unknown>)[nome]);
    if (t === null) return null;
    saida[nome] = t;
  }
  return saida;
}

/** Copia só os campos esperados; qualquer desvio descarta o instantâneo (a sessão em si continua válida). */
export function validarSessaoVerificada(valor: unknown): SessaoVerificada | null {
  if (typeof valor !== 'object' || valor === null) return null;
  const v = valor as Record<string, unknown>;
  const usuario = campos(v.usuario, ['id', 'nome', 'email']);
  const loja = campos(v.loja, ['id', 'nome']);
  const perfil = campos(v.perfil, ['id', 'nome']);
  if (!usuario || !loja || !perfil) return null;
  if (!Array.isArray(v.permissoes) || v.permissoes.length > MAX_PERMISSOES) return null;
  const permissoes = v.permissoes.map((p) => texto(p, 64));
  if (permissoes.some((p) => p === null)) return null;
  return {
    usuario: usuario as SessaoVerificada['usuario'],
    loja: loja as SessaoVerificada['loja'],
    perfil: perfil as SessaoVerificada['perfil'],
    permissoes: permissoes as string[],
  };
}

/** Valida o que veio do renderer antes de gravar: token opaco da API, validade e instantâneo da sessão. */
export function validarSessaoGuardada(valor: unknown): SessaoGuardada | null {
  if (typeof valor !== 'object' || valor === null) return null;
  const { token, expiraEm, sessao } = valor as Record<string, unknown>;
  if (typeof token !== 'string' || !/^[A-Za-z0-9_-]{16,256}$/.test(token)) return null;
  if (typeof expiraEm !== 'string' || Number.isNaN(Date.parse(expiraEm))) return null;
  const verificada = sessao === undefined ? null : validarSessaoVerificada(sessao);
  return verificada ? { token, expiraEm, sessao: verificada } : { token, expiraEm };
}

export function sessaoExpirada(sessao: SessaoGuardada, agora: Date = new Date()): boolean {
  return Date.parse(sessao.expiraEm) <= agora.getTime();
}

export interface PedidoImpressao {
  comprovante: ComprovanteDados;
  /** Segunda via da mesma venda (sem gaveta). */
  reimpressao: boolean;
  /** Venda em dinheiro: pulso da gaveta junto com o cupom. */
  abrirGaveta: boolean;
}

/** Valida o pedido de impressão do renderer: dados do comprovante e dois sinalizadores booleanos. */
export function validarPedidoImpressao(valor: unknown): PedidoImpressao | null {
  if (typeof valor !== 'object' || valor === null) return null;
  const { comprovante, reimpressao, abrirGaveta } = valor as Record<string, unknown>;
  if (typeof reimpressao !== 'boolean' || typeof abrirGaveta !== 'boolean') return null;
  const dados = validarComprovante(comprovante);
  return dados ? { comprovante: dados, reimpressao, abrirGaveta } : null;
}
