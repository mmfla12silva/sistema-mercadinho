import { describe, expect, it } from 'vitest';
import { carrinhoVazio } from './carrinho';
import { comprovanteDaVenda, pedeGaveta } from './comprovante';
import { centavosParaCampo, lerValorEmCentavos } from './dinheiro';
import { montarVenda, novaChaveOperacao, validarPagamento } from './venda';
import type { VendaRegistrada } from '@mercadinho/contracts';

describe('valores digitados', () => {
  it('lê reais com vírgula ou ponto e recusa lixo', () => {
    expect(lerValorEmCentavos('50')).toBe(5000);
    expect(lerValorEmCentavos('10,5')).toBe(1050);
    expect(lerValorEmCentavos('10.05')).toBe(1005);
    for (const ruim of ['', '0', '0,00', '-1', 'abc', '1,234', '1.000,00']) expect(lerValorEmCentavos(ruim)).toBeNull();
    expect(centavosParaCampo(2490)).toBe('24,90');
  });
});

describe('validarPagamento', () => {
  it('dinheiro: recusa valor menor que o total e calcula o troco para exibição', () => {
    expect(validarPagamento(2490, 'DINHEIRO', { recebido: '20', referencia: '' })).toMatchObject({ ok: false });
    expect(validarPagamento(2490, 'DINHEIRO', { recebido: '', referencia: '' })).toMatchObject({ ok: false });
    expect(validarPagamento(2490, 'DINHEIRO', { recebido: '50', referencia: '' })).toEqual({
      ok: true,
      pagamento: { meio: 'DINHEIRO', valor: 50 },
      trocoCentavos: 2510,
    });
  });
  it('cartão e Pix exigem referência e usam o valor exato; dinheiro não leva referência', () => {
    expect(validarPagamento(2490, 'PIX', { recebido: '', referencia: ' ab ' })).toMatchObject({ ok: false });
    expect(validarPagamento(2490, 'CARTAO_DEBITO', { recebido: '', referencia: ' NSU123456 ' })).toEqual({
      ok: true,
      pagamento: { meio: 'CARTAO_DEBITO', valor: 24.9, referenciaExterna: 'NSU123456' },
      trocoCentavos: 0,
    });
    const d = validarPagamento(100, 'DINHEIRO', { recebido: '1', referencia: 'x' });
    expect(d.ok && 'referenciaExterna' in d.pagamento).toBe(false);
  });
  it('total zero não vende', () => expect(validarPagamento(0, 'DINHEIRO', { recebido: '1', referencia: '' })).toMatchObject({ ok: false }));
});

describe('montarVenda', () => {
  it('leva a chave, o turno, quantidades em unidades e o preço exibido', () => {
    const carrinho = {
      itens: [
        { produtoId: 'p1', sku: 'A', descricao: 'Arroz', unidade: 'UN' as const, precoCentavos: 2490, quantidadeMilesimos: 2000 },
        { produtoId: 'p3', sku: 'Q', descricao: 'Queijo', unidade: 'KG' as const, precoCentavos: 3999, quantidadeMilesimos: 350 },
      ],
    };
    const v = montarVenda(carrinho, 't1', { meio: 'PIX', valor: 1, referenciaExterna: 'tx1' }, 'chave-1');
    expect(v).toEqual({
      chaveOperacao: 'chave-1',
      turnoId: 't1',
      itens: [
        { produtoId: 'p1', quantidade: 2, precoEsperado: 24.9 },
        { produtoId: 'p3', quantidade: 0.35, precoEsperado: 39.99 },
      ],
      pagamentos: [{ meio: 'PIX', valor: 1, referenciaExterna: 'tx1' }],
    });
    expect(montarVenda(carrinhoVazio, 't', { meio: 'DINHEIRO', valor: 1 }, 'c').itens).toEqual([]);
  });
  it('chaves são únicas', () => expect(new Set(Array.from({ length: 50 }, novaChaveOperacao)).size).toBe(50));
});

const venda: VendaRegistrada = {
  id: 'v1', numero: 7, turnoId: 't1', operadorId: 'u1', status: 'CONCLUIDA', subtotal: 50, descontoTotal: 0, descontoAprovadorId: null,
  total: 50, totalPago: 60, troco: 10, criadoEm: '2026-12-12T15:00:00Z', origem: 'ONLINE', realizadaEm: null, clienteId: null, fiado: 0,
  itens: [{ id: 'i1', produtoId: 'p1', sku: 'A', descricao: 'Arroz', unidade: 'UN', quantidade: 2, precoUnitario: 25, desconto: 0, total: 50 }],
  pagamentos: [{ id: 'g1', meio: 'DINHEIRO', valor: 60, referenciaExterna: null }],
};

describe('comprovanteDaVenda', () => {
  it('copia os números da venda registrada, sem recalcular', () => {
    const c = comprovanteDaVenda(venda, { loja: 'L', operador: 'Ana', terminal: 'CAIXA-01' });
    expect(c).toMatchObject({ numero: 7, total: 50, totalPago: 60, troco: 10, terminal: 'CAIXA-01' });
    expect(c.itens[0]).toEqual({ descricao: 'Arroz', unidade: 'UN', quantidade: 2, precoUnitario: 25, desconto: 0, total: 50 });
    expect(comprovanteDaVenda(venda, { loja: 'L', operador: 'Ana', terminal: 'T' })).toEqual(comprovanteDaVenda(venda, { loja: 'L', operador: 'Ana', terminal: 'T' }));
  });
  it('pede gaveta só com dinheiro', () => {
    expect(pedeGaveta(venda)).toBe(true);
    expect(pedeGaveta({ pagamentos: [{ id: 'g', meio: 'PIX', valor: 1, referenciaExterna: 'x' }] })).toBe(false);
  });
});
