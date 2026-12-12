/**
 * Configuração dos periféricos do terminal, no `config.json` da pasta de dados do aplicativo (chave `perifericos`).
 * Só formatos conhecidos são aceitos: o destino da impressora nunca é um caminho arbitrário do disco.
 */
export type DestinoImpressora =
  | { tipo: 'rede'; host: string; porta: number }
  | { tipo: 'caminho'; caminho: string };

export type ProtocoloBalanca = 'toledo-prix' | 'texto';

export interface ConfigPerifericos {
  colunas: number;
  paginaCodigo: number;
  impressora: DestinoImpressora | null;
  /** A gaveta é aberta pelo pulso da impressora (conector RJ11/RJ12); exige impressora configurada. */
  gaveta: boolean;
  balanca: { porta: string; baud: number; protocolo: ProtocoloBalanca } | null;
}

export const CONFIG_VAZIA: ConfigPerifericos = { colunas: 48, paginaCodigo: 3, impressora: null, gaveta: false, balanca: null };

const HOST = /^[A-Za-z0-9]([A-Za-z0-9.-]{0,251}[A-Za-z0-9])?$/;
/** COMn, LPTn ou compartilhamento Windows \\servidor\nome. */
const CAMINHO = /^(?:(?:COM|LPT)\d{1,3}|\\\\[A-Za-z0-9][A-Za-z0-9._-]{0,62}\\[A-Za-z0-9][A-Za-z0-9 ._-]{0,79})$/i;
const PORTA_SERIAL = /^COM\d{1,3}$/i;
const BAUDS: ReadonlySet<number> = new Set([1200, 2400, 4800, 9600, 19200, 38400, 57600, 115200]);

const registro = (v: unknown): Record<string, unknown> | null =>
  typeof v === 'object' && v !== null && !Array.isArray(v) ? (v as Record<string, unknown>) : null;

function lerImpressora(v: unknown): DestinoImpressora | null {
  const r = registro(v);
  if (!r) return null;
  if (r.tipo === 'rede' && typeof r.host === 'string' && HOST.test(r.host)) {
    const porta = r.porta === undefined ? 9100 : r.porta;
    if (typeof porta === 'number' && Number.isInteger(porta) && porta >= 1 && porta <= 65535) {
      return { tipo: 'rede', host: r.host, porta };
    }
  }
  if (r.tipo === 'caminho' && typeof r.caminho === 'string' && CAMINHO.test(r.caminho)) {
    return { tipo: 'caminho', caminho: r.caminho };
  }
  return null;
}

/** Lê `perifericos` do config.json; o que estiver inválido fica "não configurado" em vez de derrubar o aplicativo. */
export function lerConfigPerifericos(config: unknown): ConfigPerifericos {
  const raiz = registro(config);
  const p = raiz ? registro(raiz.perifericos) : null;
  if (!p) return CONFIG_VAZIA;

  const colunas = typeof p.colunas === 'number' && Number.isInteger(p.colunas) && p.colunas >= 24 && p.colunas <= 64 ? p.colunas : CONFIG_VAZIA.colunas;
  const paginaCodigo =
    typeof p.paginaCodigo === 'number' && Number.isInteger(p.paginaCodigo) && p.paginaCodigo >= 0 && p.paginaCodigo <= 255
      ? p.paginaCodigo
      : CONFIG_VAZIA.paginaCodigo;
  const impressora = lerImpressora(p.impressora);
  const gavetaCfg = registro(p.gaveta);
  const gaveta = impressora !== null && gavetaCfg?.viaImpressora === true;

  let balanca: ConfigPerifericos['balanca'] = null;
  const b = registro(p.balanca);
  if (b && typeof b.porta === 'string' && PORTA_SERIAL.test(b.porta)) {
    const baud = typeof b.baud === 'number' && BAUDS.has(b.baud) ? b.baud : 9600;
    const protocolo: ProtocoloBalanca = b.protocolo === 'texto' ? 'texto' : 'toledo-prix';
    balanca = { porta: b.porta.toUpperCase(), baud, protocolo };
  }
  return { colunas, paginaCodigo, impressora, gaveta, balanca };
}
