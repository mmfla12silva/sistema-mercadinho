import type { MeioPagamento, NovaVenda, NovoPagamentoVenda } from '@mercadinho/contracts';
import { totalCarrinho, type Carrinho } from './carrinho';
import type { CarrinhoPrecificado } from './precificacao';
import { MILESIMOS, lerValorEmCentavos } from './dinheiro';

/** Chave de idempotência: gerada uma vez por tentativa de venda e reutilizada em todo reenvio dela. */
export function novaChaveOperacao(): string {
  return globalThis.crypto?.randomUUID?.() ?? `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 12)}`;
}

export type ResultadoPagamento = { ok: true; pagamento: NovoPagamentoVenda; trocoCentavos: number } | { ok: false; erro: string };

/**
 * Valida o que o operador digitou para o meio escolhido, sem decidir nada pela API:
 * dinheiro recebido não pode ser menor que o total (a API calcula o troco), e cartão ou Pix só valem com a
 * referência da operação já confirmada (NSU, autorização ou txid), no valor exato da venda.
 */
export function validarPagamento(
  totalCentavos: number,
  meio: MeioPagamento,
  entrada: { recebido: string; referencia: string },
): ResultadoPagamento {
  if (totalCentavos <= 0) return { ok: false, erro: 'O total da venda deve ser maior que zero.' };
  if (meio === 'DINHEIRO') {
    const recebido = lerValorEmCentavos(entrada.recebido);
    if (recebido === null) return { ok: false, erro: 'Informe o valor recebido em dinheiro (ex.: 50,00).' };
    if (recebido < totalCentavos) return { ok: false, erro: 'O valor recebido é menor que o total da venda.' };
    return { ok: true, pagamento: { meio, valor: recebido / 100 }, trocoCentavos: recebido - totalCentavos };
  }
  const referencia = entrada.referencia.trim();
  if (referencia.length < 3 || referencia.length > 80) {
    return { ok: false, erro: 'Informe a referência da operação confirmada (NSU, autorização ou Pix), de 3 a 80 caracteres.' };
  }
  return { ok: true, pagamento: { meio, valor: totalCentavos / 100, referenciaExterna: referencia }, trocoCentavos: 0 };
}

/**
 * Corpo da venda a partir do carrinho: preço exibido vai em `precoEsperado` para a API recusar preço defasado.
 * `pagamento` é nulo na venda toda a prazo; `cliente` identifica o cliente cadastrado (e o fiado, quando houver).
 * Com `precificado` (o PDV conhece as promoções), cada item leva o desconto promocional exibido em
 * `descontoPromocionalEsperado`: se a API calcular outro valor, recusa com PROMOCAO_ALTERADA em vez de cobrar diferente.
 */
export function montarVenda(
  carrinho: Carrinho,
  turnoId: string,
  pagamento: NovoPagamentoVenda | null,
  chaveOperacao: string,
  cliente?: { clienteId: string; fiado?: { valor: number; prazoDias: 15 | 30 } },
  precificado?: CarrinhoPrecificado,
): NovaVenda {
  return {
    chaveOperacao,
    turnoId,
    itens: carrinho.itens.map((i) => {
      const linha = precificado?.linhas.find((l) => l.item.produtoId === i.produtoId);
      return {
        produtoId: i.produtoId,
        quantidade: i.quantidadeMilesimos / MILESIMOS,
        precoEsperado: i.precoCentavos / 100,
        ...(linha ? { descontoPromocionalEsperado: linha.descontoPromocionalCentavos / 100 } : {}),
      };
    }),
    pagamentos: pagamento ? [pagamento] : [],
    ...(cliente ? { clienteId: cliente.clienteId } : {}),
    ...(cliente?.fiado ? { fiado: cliente.fiado } : {}),
  };
}

export const totalDaVenda = totalCarrinho;
