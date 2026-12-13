import type { ComprovanteDados, VendaRegistrada } from '@mercadinho/contracts';

/**
 * Comprovante da venda como a API a registrou. A reimpressão parte da mesma venda: nenhum valor é recalculado
 * aqui, e imprimir não chama nenhuma operação de venda, pagamento, estoque ou caixa.
 */
export function comprovanteDaVenda(
  venda: VendaRegistrada,
  contexto: { loja: string; operador: string; terminal: string; cliente?: string },
): ComprovanteDados {
  return {
    loja: contexto.loja,
    operador: contexto.operador,
    terminal: contexto.terminal,
    numero: venda.numero,
    emitidoEm: venda.criadoEm,
    itens: venda.itens.map((i) => ({
      descricao: i.descricao,
      unidade: i.unidade,
      quantidade: i.quantidade,
      precoUnitario: i.precoUnitario,
      desconto: i.desconto,
      total: i.total,
    })),
    subtotal: venda.subtotal,
    descontoTotal: venda.descontoTotal,
    total: venda.total,
    totalPago: venda.totalPago,
    troco: venda.troco,
    pagamentos: venda.pagamentos.map((p) => ({ meio: p.meio, valor: p.valor, referenciaExterna: p.referenciaExterna })),
    ...(venda.fiado > 0 ? { fiado: { valor: venda.fiado, cliente: contexto.cliente ?? 'Cliente identificado' } } : {}),
  };
}

/** A gaveta só abre na primeira impressão de venda com dinheiro. */
export function pedeGaveta(venda: Pick<VendaRegistrada, 'pagamentos'>): boolean {
  return venda.pagamentos.some((p) => p.meio === 'DINHEIRO');
}
