import type { ComprovanteDados } from '@mercadinho/contracts';

/** Venda sintética usada nos testes (nenhum dado real). */
export const COMPROVANTE_EXEMPLO: ComprovanteDados = {
  loja: 'Mercadinho Piloto',
  operador: 'Ana Operadora',
  terminal: 'CAIXA-01',
  numero: 128,
  emitidoEm: '2026-12-12T15:30:00Z',
  itens: [
    { descricao: 'Arroz 5kg', unidade: 'UN', quantidade: 2, precoUnitario: 24.9, desconto: 0, total: 49.8 },
    { descricao: 'Queijo prato', unidade: 'KG', quantidade: 0.35, precoUnitario: 39.99, desconto: 1, total: 13 },
  ],
  subtotal: 63.8,
  descontoTotal: 1,
  total: 62.8,
  totalPago: 70,
  troco: 7.2,
  pagamentos: [{ meio: 'DINHEIRO', valor: 70, referenciaExterna: null }],
};
