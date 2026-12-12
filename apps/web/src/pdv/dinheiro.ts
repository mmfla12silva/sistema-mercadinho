import type { Unidade } from '@mercadinho/contracts';

/**
 * Aritmética decimal do PDV sem ponto flutuante: valores em centavos e quantidades em milésimos,
 * ambos inteiros. A regra de arredondamento para pesáveis ainda será validada com a loja (CAT-02, #27);
 * por ora a linha arredonda meio centavo para cima.
 */
export const MILESIMOS = 1000;
export const QUANTIDADE_MAXIMA_MILESIMOS = 99_999 * MILESIMOS;

const UNIDADES_INTEIRAS: ReadonlySet<Unidade> = new Set<Unidade>(['UN', 'CX', 'PCT']);

export function unidadeInteira(unidade: Unidade): boolean {
  return UNIDADES_INTEIRAS.has(unidade);
}

/** Preço da API (reais com 2 casas) para centavos inteiros. */
export function paraCentavos(reais: number): number {
  return Math.round(reais * 100);
}

const formatadorMoeda = new Intl.NumberFormat('pt-BR', { style: 'currency', currency: 'BRL' });

export function formatarMoeda(centavos: number): string {
  return formatadorMoeda.format(centavos / 100);
}

/** Quantidade para exibição: inteira para unidades contáveis, até 3 casas para as demais. */
export function formatarQuantidade(milesimos: number, unidade: Unidade): string {
  return new Intl.NumberFormat('pt-BR', {
    minimumFractionDigits: 0,
    maximumFractionDigits: unidadeInteira(unidade) ? 0 : 3,
  }).format(milesimos / MILESIMOS);
}

/** Total da linha: preço unitário (centavos) × quantidade (milésimos), meio centavo para cima. */
export function totalLinha(precoCentavos: number, quantidadeMilesimos: number): number {
  return Math.floor((precoCentavos * quantidadeMilesimos + MILESIMOS / 2) / MILESIMOS);
}

/**
 * Lê a quantidade digitada ("2", "0,5", "1.250"). Devolve milésimos ou `null` quando inválida:
 * zero ou negativa, mais de 3 casas, fracionada em unidade contável ou acima do limite.
 */
export function lerQuantidade(texto: string, unidade: Unidade): number | null {
  const m = /^(\d{1,5})(?:[.,](\d{1,3}))?$/.exec(texto.trim());
  if (!m) return null;
  const decimais = m[2] ?? '';
  const milesimos = Number(m[1]) * MILESIMOS + Number(decimais.padEnd(3, '0'));
  if (milesimos <= 0 || milesimos > QUANTIDADE_MAXIMA_MILESIMOS) return null;
  if (unidadeInteira(unidade) && milesimos % MILESIMOS !== 0) return null;
  return milesimos;
}

/** Lê um valor em reais digitado ("10", "10,5", "10.50") e devolve centavos, ou `null` se inválido ou zero. */
export function lerValorEmCentavos(texto: string): number | null {
  const m = /^(\d{1,7})(?:[.,](\d{1,2}))?$/.exec(texto.trim());
  if (!m) return null;
  const centavos = Number(m[1]) * 100 + Number((m[2] ?? '').padEnd(2, '0'));
  return centavos > 0 ? centavos : null;
}

/** Centavos para o campo de digitação ("24,90"), sem símbolo de moeda. */
export function centavosParaCampo(centavos: number): string {
  return (centavos / 100).toFixed(2).replace('.', ',');
}
