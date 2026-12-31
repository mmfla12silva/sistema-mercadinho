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
