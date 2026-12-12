import type { Produto, Unidade } from '@mercadinho/contracts';
import { MILESIMOS, QUANTIDADE_MAXIMA_MILESIMOS, paraCentavos, totalLinha, unidadeInteira } from './dinheiro';

/** Linha do carrinho. O preço é o vigente quando o item entrou; a venda (PDV-02) o preservará. */
export interface ItemCarrinho {
  produtoId: string;
  sku: string;
  descricao: string;
  unidade: Unidade;
  precoCentavos: number;
  quantidadeMilesimos: number;
}

export interface Carrinho {
  itens: ItemCarrinho[];
}

export type AcaoCarrinho =
  | { tipo: 'adicionar'; produto: Produto; quantidadeMilesimos: number }
  | { tipo: 'definirQuantidade'; produtoId: string; quantidadeMilesimos: number }
  | { tipo: 'remover'; produtoId: string }
  | { tipo: 'limpar' };

export const carrinhoVazio: Carrinho = { itens: [] };

/** Passo dos atalhos de + e −: 1 unidade contável ou 0,1 nas demais. */
export function passoQuantidade(unidade: Unidade): number {
  return unidadeInteira(unidade) ? MILESIMOS : 100;
}

export function reduzirCarrinho(carrinho: Carrinho, acao: AcaoCarrinho): Carrinho {
  switch (acao.tipo) {
    case 'adicionar': {
      const { produto, quantidadeMilesimos } = acao;
      const existente = carrinho.itens.find((i) => i.produtoId === produto.id);
      if (existente) {
        const soma = Math.min(existente.quantidadeMilesimos + quantidadeMilesimos, QUANTIDADE_MAXIMA_MILESIMOS);
        return {
          itens: carrinho.itens.map((i) => (i === existente ? { ...i, quantidadeMilesimos: soma } : i)),
        };
      }
      const novo: ItemCarrinho = {
        produtoId: produto.id,
        sku: produto.sku,
        descricao: produto.descricao,
        unidade: produto.unidade,
        precoCentavos: paraCentavos(produto.preco),
        quantidadeMilesimos: Math.min(quantidadeMilesimos, QUANTIDADE_MAXIMA_MILESIMOS),
      };
      return { itens: [...carrinho.itens, novo] };
    }
    case 'definirQuantidade':
      if (acao.quantidadeMilesimos <= 0 || acao.quantidadeMilesimos > QUANTIDADE_MAXIMA_MILESIMOS) return carrinho;
      return {
        itens: carrinho.itens.map((i) =>
          i.produtoId === acao.produtoId ? { ...i, quantidadeMilesimos: acao.quantidadeMilesimos } : i,
        ),
      };
    case 'remover':
      return { itens: carrinho.itens.filter((i) => i.produtoId !== acao.produtoId) };
    case 'limpar':
      return carrinhoVazio;
  }
}

export function totalItem(item: ItemCarrinho): number {
  return totalLinha(item.precoCentavos, item.quantidadeMilesimos);
}

/** Soma dos totais de linha, em centavos. */
export function totalCarrinho(carrinho: Carrinho): number {
  return carrinho.itens.reduce((soma, i) => soma + totalItem(i), 0);
}

/** Quantidade de linhas e de itens (soma das quantidades de unidades contáveis; pesáveis contam 1 por linha). */
export function resumoCarrinho(carrinho: Carrinho): { linhas: number; volumes: number } {
  return {
    linhas: carrinho.itens.length,
    volumes: carrinho.itens.reduce(
      (s, i) => s + (unidadeInteira(i.unidade) ? i.quantidadeMilesimos / MILESIMOS : 1),
      0,
    ),
  };
}

/**
 * Entrada do campo de busca/leitor: "codigo", ou "3*codigo" para informar a quantidade antes da leitura.
 */
export function separarEntrada(texto: string): { quantidade: string | null; busca: string } {
  const m = /^\s*(\d+(?:[.,]\d+)?)\s*\*\s*(\S.*)$/.exec(texto);
  const quantidade = m?.[1];
  const busca = m?.[2];
  return quantidade !== undefined && busca !== undefined
    ? { quantidade, busca: busca.trim() }
    : { quantidade: null, busca: texto.trim() };
}

/** Texto só de dígitos com 8 ou mais posições parece código de barras: não deve virar busca aproximada. */
export function pareceCodigoDeBarras(busca: string): boolean {
  return /^\d{8,}$/.test(busca);
}
