import type { Unidade } from '@mercadinho/contracts';

const INTEIRAS: Unidade[] = ['UN', 'CX', 'PCT'];

export type ResultadoQuantidade = { ok: true; valor: number } | { ok: false; erro: string };

/** Interpreta a quantidade digitada (aceita vírgula). Inteira para UN, CX e PCT; até 3 casas nas demais. */
export function interpretarQuantidade(texto: string, unidade: Unidade, opcoes: { permitirZero?: boolean } = {}): ResultadoQuantidade {
  const t = texto.trim().replace(',', '.');
  if (!/^\d+(\.\d+)?$/.test(t)) return { ok: false, erro: 'Informe um número válido.' };
  const casas = t.includes('.') ? (t.split('.')[1] ?? '').length : 0;
  if (INTEIRAS.includes(unidade)) {
    if (casas > 0) return { ok: false, erro: `A unidade ${unidade} só aceita quantidade inteira.` };
  } else if (casas > 3) {
    return { ok: false, erro: 'Use no máximo 3 casas decimais.' };
  }
  const valor = Number(t);
  if (valor === 0 && !opcoes.permitirZero) return { ok: false, erro: 'A quantidade deve ser maior que zero.' };
  return { ok: true, valor };
}
