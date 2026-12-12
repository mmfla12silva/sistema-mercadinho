import path from 'node:path';

/** Arquivo da interface empacotada para o caminho pedido; null se sair da pasta (path traversal). */
export function arquivoDaInterface(raiz: string, pathname: string): string | null {
  let relativo: string;
  try {
    relativo = decodeURIComponent(pathname);
  } catch {
    return null;
  }
  if (relativo.includes('\0') || relativo.includes('\\')) return null;
  if (relativo === '/' || relativo === '') relativo = '/index.html';
  const base = path.resolve(raiz);
  const alvo = path.resolve(base, `.${relativo}`);
  return alvo === base || alvo.startsWith(base + path.sep) ? alvo : null;
}
