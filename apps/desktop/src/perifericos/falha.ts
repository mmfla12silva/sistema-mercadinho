import type { CodigoFalhaPeriferico } from '@mercadinho/contracts';

export class FalhaPeriferico extends Error {
  constructor(
    readonly codigo: CodigoFalhaPeriferico,
    mensagem: string,
  ) {
    super(mensagem);
    this.name = 'FalhaPeriferico';
  }
}

/** Códigos de erro do Node/sockets que significam "o equipamento não está ao alcance". */
const INDISPONIVEIS = new Set(['ENOENT', 'ECONNREFUSED', 'EHOSTUNREACH', 'ENETUNREACH', 'EACCES', 'EBUSY', 'EPERM', 'ENOTFOUND', 'EPIPE', 'ECONNRESET', 'ENXIO', 'EIO']);

export function normalizarFalha(e: unknown, nome: string): FalhaPeriferico {
  if (e instanceof FalhaPeriferico) return e;
  const codigo = typeof e === 'object' && e !== null && 'code' in e ? String((e as { code: unknown }).code) : '';
  if (codigo === 'ETIMEDOUT') return new FalhaPeriferico('TEMPO_ESGOTADO', `${nome} não respondeu a tempo.`);
  if (INDISPONIVEIS.has(codigo)) {
    return new FalhaPeriferico('INDISPONIVEL', `${nome} indisponível (${codigo}). Confira cabo, energia e papel.`);
  }
  return new FalhaPeriferico('INDISPONIVEL', `${nome} falhou. Confira a conexão.`);
}

/** Cancela a espera se o equipamento não responder: nenhuma venda fica presa a um periférico travado. */
export function comLimite<T>(promessa: Promise<T>, limiteMs: number, nome: string): Promise<T> {
  let relogio: ReturnType<typeof setTimeout> | undefined;
  const tempo = new Promise<never>((_, rejeitar) => {
    relogio = setTimeout(() => rejeitar(new FalhaPeriferico('TEMPO_ESGOTADO', `${nome} não respondeu a tempo.`)), limiteMs);
  });
  return Promise.race([promessa, tempo]).finally(() => clearTimeout(relogio));
}
