import { avaliarPromocoes, type Promocao, type PromocaoAplicadaCalculo, type RegraPromocao } from '@mercadinho/contracts';
import type { Carrinho, ItemCarrinho } from './carrinho';

/** Promoções agrupadas por produto, prontas para precificar o carrinho. */
export type IndicePromocoes = ReadonlyMap<string, readonly RegraPromocao[]>;

export interface LinhaPrecificada {
  item: ItemCarrinho;
  /** Preço de tabela x quantidade, em centavos. */
  brutoCentavos: number;
  descontoPromocionalCentavos: number;
  totalCentavos: number;
  aplicadas: PromocaoAplicadaCalculo[];
}

export interface CarrinhoPrecificado {
  linhas: LinhaPrecificada[];
  subtotalCentavos: number;
  descontoPromocionalCentavos: number;
  totalCentavos: number;
}

export function indexarPromocoes(promocoes: readonly Promocao[]): IndicePromocoes {
  const indice = new Map<string, RegraPromocao[]>();
  for (const p of promocoes) {
    for (const produtoId of p.produtoIds) {
      const lista = indice.get(produtoId) ?? [];
      lista.push(p);
      indice.set(produtoId, lista);
    }
  }
  return indice;
}

/**
 * Preço da venda como a API o calculará: preço de tabela menos as promoções vigentes no instante. A API é quem
 * decide e reconfere na finalização; este cálculo só mostra ao operador o mesmo valor (e o envia como esperado).
 */
export function precificarCarrinho(carrinho: Carrinho, indice: IndicePromocoes | undefined, instante: Date): CarrinhoPrecificado {
  const linhas = carrinho.itens.map<LinhaPrecificada>((item) => {
    const r = avaliarPromocoes(item.precoCentavos, item.quantidadeMilesimos, indice?.get(item.produtoId) ?? [], instante);
    return {
      item,
      brutoCentavos: r.brutoCentavos,
      descontoPromocionalCentavos: r.descontoCentavos,
      totalCentavos: r.totalCentavos,
      aplicadas: r.aplicadas,
    };
  });
  const soma = (f: (l: LinhaPrecificada) => number) => linhas.reduce((s, l) => s + f(l), 0);
  return {
    linhas,
    subtotalCentavos: soma((l) => l.brutoCentavos),
    descontoPromocionalCentavos: soma((l) => l.descontoPromocionalCentavos),
    totalCentavos: soma((l) => l.totalCentavos),
  };
}
