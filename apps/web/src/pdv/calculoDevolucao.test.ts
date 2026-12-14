import type { ElegibilidadeDevolucao, ElegibilidadeItem } from '@mercadinho/contracts';
import { describe, expect, it } from 'vitest';
import { previaDevolucao, sugerirRestituicao, valorDevolucaoItem } from './calculoDevolucao';

const item = (o: Partial<ElegibilidadeItem> = {}): ElegibilidadeItem =>
  ({ vendaItemId: 'i1', quantidade: 3, quantidadeDevolvida: 0, quantidadeElegivel: 3, total: 10, valorDevolvido: 0, valorElegivel: 10, unidade: 'UN', ...o }) as ElegibilidadeItem;
const elegib = (o: Partial<ElegibilidadeDevolucao> = {}): ElegibilidadeDevolucao =>
  ({ vendaId: 'v1', numero: 1, situacao: 'CONCLUIDA', itens: [item()], meios: [], ...o }) as ElegibilidadeDevolucao;

describe('valorDevolucaoItem', () => {
  it('é proporcional ao total e a última unidade leva o resto do arredondamento', () => {
    expect(valorDevolucaoItem(item(), 1000)).toBe(333);
    const depoisDeUma = item({ quantidadeDevolvida: 1, quantidadeElegivel: 2, valorDevolvido: 3.33, valorElegivel: 6.67 });
    expect(valorDevolucaoItem(depoisDeUma, 1000)).toBe(334); // 667 - 333
    expect(valorDevolucaoItem(depoisDeUma, 2000)).toBe(667);
    expect(valorDevolucaoItem(item(), 3000)).toBe(1000);
  });
  it('arredonda meio centavo para cima', () => {
    expect(valorDevolucaoItem(item({ quantidade: 2, total: 0.05 }), 1000)).toBe(3);
  });
});

describe('previaDevolucao', () => {
  it('sem fiado, tudo é restituído', () => {
    const p = previaDevolucao(elegib(), new Map([['i1', 3000]]));
    expect(p).toMatchObject({ valorTotal: 1000, abatimento: 0, aRestituir: 1000, semPoliticaDoExcedente: false });
  });
  it('fiado de R$ 100 com R$ 40 pagos: devolver R$ 80 abate R$ 60 e deixa R$ 20 de excedente sem política', () => {
    const e = elegib({ itens: [item({ quantidade: 10, quantidadeElegivel: 10, total: 100, valorElegivel: 100 })], saldoFiadoEmAberto: 60, politicaExcedenteFiado: null });
    const p = previaDevolucao(e, new Map([['i1', 8000]]));
    expect(p).toMatchObject({ valorTotal: 8000, abatimento: 6000, aRestituir: 2000, semPoliticaDoExcedente: true });
  });
  it('com política, o excedente é liberado; devolução até o saldo não tem excedente', () => {
    const base = { itens: [item({ quantidade: 10, quantidadeElegivel: 10, total: 100, valorElegivel: 100 })], saldoFiadoEmAberto: 60 };
    expect(previaDevolucao(elegib({ ...base, politicaExcedenteFiado: 'RESTITUIR' }), new Map([['i1', 8000]])).semPoliticaDoExcedente).toBe(false);
    expect(previaDevolucao(elegib({ ...base, politicaExcedenteFiado: null }), new Map([['i1', 6000]]))).toMatchObject({ aRestituir: 0, semPoliticaDoExcedente: false });
  });
});

describe('sugerirRestituicao', () => {
  it('começa pelo dinheiro e completa nos outros meios sem passar do elegível', () => {
    const e = elegib({ meios: [{ meio: 'DINHEIRO', pago: 5, restituido: 0, elegivel: 5 }, { meio: 'PIX', pago: 20, restituido: 0, elegivel: 20 }] });
    expect([...sugerirRestituicao(e, 1200)]).toEqual([['DINHEIRO', 500], ['PIX', 700]]);
    expect([...sugerirRestituicao(e, 300)]).toEqual([['DINHEIRO', 300]]);
  });
});
