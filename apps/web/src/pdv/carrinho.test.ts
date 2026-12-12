import type { Produto } from '@mercadinho/contracts';
import { describe, expect, it } from 'vitest';
import { carrinhoVazio, pareceCodigoDeBarras, reduzirCarrinho, separarEntrada, totalCarrinho } from './carrinho';
import { lerQuantidade, totalLinha } from './dinheiro';

const arroz: Produto = { id: 'p1', sku: 'ARROZ', descricao: 'Arroz 5kg', unidade: 'UN', preco: 24.9, ativo: true, codigos: [] };
const queijo: Produto = { id: 'p2', sku: 'QUEIJO', descricao: 'Queijo', unidade: 'KG', preco: 39.99, ativo: true, codigos: [] };

describe('quantidades e valores', () => {
  it('lê quantidades válidas e recusa as inválidas', () => {
    expect(lerQuantidade('2', 'UN')).toBe(2000);
    expect(lerQuantidade('0,250', 'KG')).toBe(250);
    expect(lerQuantidade('1.5', 'KG')).toBe(1500);
    expect(lerQuantidade('1,5', 'UN')).toBeNull();
    expect(lerQuantidade('0', 'UN')).toBeNull();
    expect(lerQuantidade('-1', 'UN')).toBeNull();
    expect(lerQuantidade('0,0001', 'KG')).toBeNull();
    expect(lerQuantidade('abc', 'UN')).toBeNull();
    expect(lerQuantidade('100000', 'UN')).toBeNull();
  });

  it('calcula a linha em centavos sem erro de ponto flutuante', () => {
    expect(totalLinha(2490, 3000)).toBe(7470);
    expect(totalLinha(3999, 350)).toBe(1400); // 13,9965 → 14,00
    expect(totalLinha(10, 1500)).toBe(15);
    expect(totalLinha(1, 500)).toBe(1); // meio centavo para cima
  });
});

describe('carrinho', () => {
  it('soma itens, junta o mesmo produto e recalcula o total', () => {
    let c = reduzirCarrinho(carrinhoVazio, { tipo: 'adicionar', produto: arroz, quantidadeMilesimos: 1000 });
    c = reduzirCarrinho(c, { tipo: 'adicionar', produto: arroz, quantidadeMilesimos: 2000 });
    c = reduzirCarrinho(c, { tipo: 'adicionar', produto: queijo, quantidadeMilesimos: 350 });
    expect(c.itens).toHaveLength(2);
    expect(c.itens[0]?.quantidadeMilesimos).toBe(3000);
    expect(totalCarrinho(c)).toBe(7470 + 1400);
  });

  it('edita quantidade, remove e limpa; quantidade inválida não altera', () => {
    let c = reduzirCarrinho(carrinhoVazio, { tipo: 'adicionar', produto: arroz, quantidadeMilesimos: 1000 });
    c = reduzirCarrinho(c, { tipo: 'definirQuantidade', produtoId: 'p1', quantidadeMilesimos: 4000 });
    expect(totalCarrinho(c)).toBe(9960);
    expect(reduzirCarrinho(c, { tipo: 'definirQuantidade', produtoId: 'p1', quantidadeMilesimos: 0 })).toBe(c);
    expect(reduzirCarrinho(c, { tipo: 'remover', produtoId: 'p1' }).itens).toHaveLength(0);
    expect(reduzirCarrinho(c, { tipo: 'limpar' })).toBe(carrinhoVazio);
  });

  it('separa a quantidade do código e reconhece código de barras', () => {
    expect(separarEntrada('3*7891234567895')).toEqual({ quantidade: '3', busca: '7891234567895' });
    expect(separarEntrada('0,5 * queijo')).toEqual({ quantidade: '0,5', busca: 'queijo' });
    expect(separarEntrada(' arroz ')).toEqual({ quantidade: null, busca: 'arroz' });
    expect(pareceCodigoDeBarras('7891234567895')).toBe(true);
    expect(pareceCodigoDeBarras('arroz')).toBe(false);
  });
});
