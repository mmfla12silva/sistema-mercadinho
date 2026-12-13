import type { Promocao } from '@mercadinho/contracts';
import { describe, expect, it } from 'vitest';
import type { Carrinho } from './carrinho';
import { indexarPromocoes, precificarCarrinho } from './precificacao';
import { montarVenda } from './venda';

const INICIO = '2026-12-14T08:00:00.000Z';
const FIM = '2026-12-21T08:00:00.000Z';
const dentro = new Date('2026-12-15T12:00:00.000Z');

const promocao = (id: string, nome: string, produtoIds: string[], extra: Partial<Promocao> = {}): Promocao => ({
  id, nome, tipo: 'PERCENTUAL', valor: 10, quantidadeMinima: 1, prioridade: 1, acumulavel: false, inicio: INICIO, fim: FIM,
  situacao: 'VIGENTE', produtoIds, criadaPor: 'u1', criadaEm: '2026-12-04T08:00:00.000Z', ...extra,
});

const carrinho: Carrinho = {
  itens: [
    { produtoId: 'arroz', sku: 'ARROZ', descricao: 'Arroz', unidade: 'UN', precoCentavos: 1000, quantidadeMilesimos: 3000 },
    { produtoId: 'queijo', sku: 'QUEIJO', descricao: 'Queijo', unidade: 'KG', precoCentavos: 4000, quantidadeMilesimos: 500 },
  ],
};

describe('precificarCarrinho', () => {
  it('aplica só as promoções do produto vigentes no instante e soma os totais', () => {
    const indice = indexarPromocoes([promocao('a', 'Arroz 10%', ['arroz']), promocao('q', 'Queijo futuro', ['queijo'], { inicio: '2026-12-20T00:00:00.000Z' })]);
    const r = precificarCarrinho(carrinho, indice, dentro);
    expect(r.linhas.map((l) => [l.item.produtoId, l.brutoCentavos, l.descontoPromocionalCentavos, l.totalCentavos])).toEqual([
      ['arroz', 3000, 300, 2700],
      ['queijo', 2000, 0, 2000],
    ]);
    expect([r.subtotalCentavos, r.descontoPromocionalCentavos, r.totalCentavos]).toEqual([5000, 300, 4700]);
    expect(r.linhas[0]?.aplicadas.map((a) => a.nome)).toEqual(['Arroz 10%']);
  });

  it('sem lista de promoções o preço é o de tabela', () => {
    const r = precificarCarrinho(carrinho, undefined, dentro);
    expect([r.descontoPromocionalCentavos, r.totalCentavos]).toEqual([0, 5000]);
  });

  it('promoção expirada ou ainda não iniciada não vale; prioridade decide entre as vigentes', () => {
    const indice = indexarPromocoes([
      promocao('exp', 'Expirada', ['arroz'], { valor: 50, fim: '2026-12-15T00:00:00.000Z' }),
      promocao('fraca', 'Prio 2 - 20%', ['arroz'], { valor: 20, prioridade: 2 }),
      promocao('forte', 'Prio 1 - 5%', ['arroz'], { valor: 5, prioridade: 1 }),
    ]);
    const r = precificarCarrinho(carrinho, indice, dentro);
    expect(r.linhas[0]?.aplicadas.map((a) => a.nome)).toEqual(['Prio 1 - 5%']);
    expect(r.linhas[0]?.descontoPromocionalCentavos).toBe(150);
  });
});

describe('montarVenda com promoções', () => {
  it('envia o desconto promocional exibido como esperado em cada item, junto do preço de tabela', () => {
    const indice = indexarPromocoes([promocao('a', 'Arroz 10%', ['arroz'])]);
    const venda = montarVenda(carrinho, 't1', { meio: 'DINHEIRO', valor: 50 }, 'chave-1', undefined, precificarCarrinho(carrinho, indice, dentro));
    expect(venda.itens).toEqual([
      { produtoId: 'arroz', quantidade: 3, precoEsperado: 10, descontoPromocionalEsperado: 3 },
      { produtoId: 'queijo', quantidade: 0.5, precoEsperado: 40, descontoPromocionalEsperado: 0 },
    ]);
  });

  it('sem lista carregada não envia expectativa de promoção (a API aplica as vigentes)', () => {
    const venda = montarVenda(carrinho, 't1', { meio: 'DINHEIRO', valor: 50 }, 'chave-1');
    expect(venda.itens.every((i) => !('descontoPromocionalEsperado' in i))).toBe(true);
  });
});
