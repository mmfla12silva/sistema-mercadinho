import type { ComprovanteDados, MeioPagamento, Unidade } from '@mercadinho/contracts';

const MEIOS: ReadonlySet<string> = new Set<MeioPagamento>(['DINHEIRO', 'CARTAO_DEBITO', 'CARTAO_CREDITO', 'PIX']);
const UNIDADES: ReadonlySet<string> = new Set<Unidade>(['UN', 'KG', 'G', 'L', 'ML', 'CX', 'PCT']);
const MAX_ITENS = 300;
const MAX_TEXTO = 120;

const registro = (v: unknown): Record<string, unknown> | null =>
  typeof v === 'object' && v !== null && !Array.isArray(v) ? (v as Record<string, unknown>) : null;

function texto(v: unknown, obrigatorio = true): string | null {
  if (typeof v !== 'string') return null;
  if (obrigatorio && v.trim() === '') return null;
  return v.length <= MAX_TEXTO ? v : null;
}

function numero(v: unknown, minimo = 0): number | null {
  return typeof v === 'number' && Number.isFinite(v) && v >= minimo && v < 1e9 ? v : null;
}

/**
 * Valida o que o renderer mandou imprimir antes de montar qualquer byte: formato, limites e listas fechadas.
 * Não confia no renderer para nada que vire comando da impressora; o texto ainda é higienizado em `escpos.ts`.
 */
export function validarComprovante(valor: unknown): ComprovanteDados | null {
  const r = registro(valor);
  if (!r) return null;
  const loja = texto(r.loja);
  const operador = texto(r.operador);
  const terminal = texto(r.terminal);
  const numeroVenda = numero(r.numero, 1);
  const emitidoEm = texto(r.emitidoEm);
  if (!loja || !operador || !terminal || numeroVenda === null || !emitidoEm || Number.isNaN(Date.parse(emitidoEm))) return null;
  if (!Number.isInteger(numeroVenda)) return null;

  if (!Array.isArray(r.itens) || r.itens.length === 0 || r.itens.length > MAX_ITENS) return null;
  const itens: ComprovanteDados['itens'] = [];
  for (const bruto of r.itens) {
    const i = registro(bruto);
    if (!i) return null;
    const descricao = texto(i.descricao);
    const quantidade = numero(i.quantidade);
    const precoUnitario = numero(i.precoUnitario);
    const desconto = numero(i.desconto);
    const total = numero(i.total);
    if (!descricao || typeof i.unidade !== 'string' || !UNIDADES.has(i.unidade)) return null;
    if (quantidade === null || quantidade <= 0 || precoUnitario === null || desconto === null || total === null) return null;
    itens.push({ descricao, unidade: i.unidade as Unidade, quantidade, precoUnitario, desconto, total });
  }

  // Venda toda a prazo (fiado) não tem pagamentos; sem fiado, ao menos um.
  const fiadoBruto = registro(r.fiado);
  const fiado = fiadoBruto && numero(fiadoBruto.valor, 0.01) !== null && texto(fiadoBruto.cliente)
    ? { valor: numero(fiadoBruto.valor, 0.01) as number, cliente: texto(fiadoBruto.cliente) as string }
    : undefined;
  if (r.fiado != null && !fiado) return null;
  if (!Array.isArray(r.pagamentos) || (r.pagamentos.length === 0 && !fiado) || r.pagamentos.length > 10) return null;
  const pagamentos: ComprovanteDados['pagamentos'] = [];
  for (const bruto of r.pagamentos) {
    const p = registro(bruto);
    if (!p || typeof p.meio !== 'string' || !MEIOS.has(p.meio)) return null;
    const valorPago = numero(p.valor);
    const referencia = p.referenciaExterna === null || p.referenciaExterna === undefined ? null : texto(p.referenciaExterna);
    if (valorPago === null || (p.referenciaExterna != null && referencia === null)) return null;
    pagamentos.push({ meio: p.meio as MeioPagamento, valor: valorPago, referenciaExterna: referencia });
  }

  const subtotal = numero(r.subtotal);
  const descontoTotal = numero(r.descontoTotal);
  const total = numero(r.total);
  const totalPago = numero(r.totalPago);
  const troco = numero(r.troco);
  if (subtotal === null || descontoTotal === null || total === null || totalPago === null || troco === null) return null;

  return { loja, operador, terminal, numero: numeroVenda, emitidoEm, itens, subtotal, descontoTotal, total, totalPago, troco, pagamentos, ...(fiado ? { fiado } : {}) };
}
