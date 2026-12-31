/**
 * "Hoje" da loja. O dia de vendas, vencimentos e validade é contado no fuso da loja (o mesmo que a API usa), mesmo
 * que o aparelho esteja em outro. Sessão antiga, sem fuso, cai no fuso do aparelho.
 */
let fuso: string | undefined;

export function definirFusoDaLoja(novo: string | undefined): void {
  fuso = novo;
}

export const hojeNaLoja = (agora = new Date()): string =>
  agora.toLocaleDateString('sv-SE', fuso ? { timeZone: fuso } : undefined);

/** Do primeiro dia do mês até hoje, no calendário da loja. */
export function mesCorrenteNaLoja(agora = new Date()): { de: string; ate: string } {
  const ate = hojeNaLoja(agora);
  return { de: `${ate.slice(0, 8)}01`, ate };
}

export const fusoDaLoja = (): string | undefined => fuso;

/** Instante ISO como o valor de um `datetime-local` (AAAA-MM-DDTHH:mm) na hora da loja. */
export const paraCampoNaLoja = (iso: string): string =>
  new Date(iso).toLocaleString('sv-SE', { ...(fuso ? { timeZone: fuso } : {}), dateStyle: 'short', timeStyle: 'short' }).replace(' ', 'T');

/** O contrário: o que foi digitado num `datetime-local` é hora da loja, não do aparelho. */
export function deCampoNaLoja(campo: string): Date {
  if (!fuso) return new Date(campo);
  const alvo = Date.parse(`${campo}Z`);
  // diferença entre o relógio da loja e o UTC naquele instante; a segunda volta acerta a virada de horário de verão
  const desvio = (t: number) => Date.parse(`${paraCampoNaLoja(new Date(t).toISOString())}Z`) - t;
  return new Date(alvo - desvio(alvo - desvio(alvo)));
}

/** Data e hora curtas, na hora da loja. */
export const dataHoraNaLoja = (iso: string): string =>
  new Date(iso).toLocaleString('pt-BR', { dateStyle: 'short', timeStyle: 'short', ...(fuso ? { timeZone: fuso } : {}) });
