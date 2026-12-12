import type { ComprovanteDados } from '@mercadinho/contracts';
import { validarComprovante } from './perifericos/comprovante';

/**
 * Canais IPC permitidos. Qualquer outro canal não existe no preload.
 * Só há operações nomeadas: saúde da API, guarda da sessão do operador e periféricos do caixa
 * (sem leitura de arquivos, sem shell, sem bytes crus para a impressora).
 */
export const CANAIS = {
  consultarSaude: 'mercadinho:saude:consultar',
  sessaoLer: 'mercadinho:sessao:ler',
  sessaoGuardar: 'mercadinho:sessao:guardar',
  sessaoLimpar: 'mercadinho:sessao:limpar',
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

export interface SessaoGuardada {
  token: string;
  expiraEm: string;
}

/** Valida o que veio do renderer antes de gravar: formato do token opaco da API e data de expiração. */
export function validarSessaoGuardada(valor: unknown): SessaoGuardada | null {
  if (typeof valor !== 'object' || valor === null) return null;
  const { token, expiraEm } = valor as Record<string, unknown>;
  if (typeof token !== 'string' || !/^[A-Za-z0-9_-]{16,256}$/.test(token)) return null;
  if (typeof expiraEm !== 'string' || Number.isNaN(Date.parse(expiraEm))) return null;
  return { token, expiraEm };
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
