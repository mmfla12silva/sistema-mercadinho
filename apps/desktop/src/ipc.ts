/** Canais IPC permitidos. Qualquer outro canal não existe no preload. */
export const CANAIS = { consultarSaude: 'mercadinho:saude:consultar' } as const;

/** Só aceita URLs http(s) de API; evita que variável de ambiente aponte para file:, data: etc. */
export function resolverApiUrl(valor: string | undefined): string {
  const padrao = 'http://localhost:8080';
  if (!valor) return padrao;
  try {
    const url = new URL(valor);
    if (url.protocol !== 'http:' && url.protocol !== 'https:') return padrao;
    return url.origin;
  } catch {
    return padrao;
  }
}
