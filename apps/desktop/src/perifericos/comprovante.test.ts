import { describe, expect, it } from 'vitest';
import { validarComprovante } from './comprovante';
import { COMPROVANTE_EXEMPLO } from './exemplo';

const clone = () => JSON.parse(JSON.stringify(COMPROVANTE_EXEMPLO)) as Record<string, unknown>;

describe('validarComprovante', () => {
  it('aceita uma venda bem formada', () => {
    expect(validarComprovante(COMPROVANTE_EXEMPLO)).toEqual(COMPROVANTE_EXEMPLO);
  });
  it('recusa lixo, campos faltando e tipos errados', () => {
    for (const ruim of [null, 'x', 42, [], {}]) expect(validarComprovante(ruim)).toBeNull();
    for (const campo of ['loja', 'operador', 'terminal', 'numero', 'emitidoEm', 'itens', 'pagamentos', 'total', 'troco']) {
      const c = clone();
      delete c[campo];
      expect(validarComprovante(c), campo).toBeNull();
    }
    expect(validarComprovante({ ...clone(), numero: 1.5 })).toBeNull();
    expect(validarComprovante({ ...clone(), total: Number.NaN })).toBeNull();
    expect(validarComprovante({ ...clone(), total: -1 })).toBeNull();
    expect(validarComprovante({ ...clone(), emitidoEm: 'ontem' })).toBeNull();
  });
  it('recusa meio de pagamento, unidade, lista vazia e excesso de itens', () => {
    const c = clone();
    expect(validarComprovante({ ...c, pagamentos: [{ meio: 'BITCOIN', valor: 1, referenciaExterna: null }] })).toBeNull();
    expect(validarComprovante({ ...c, itens: [] })).toBeNull();
    const item = (COMPROVANTE_EXEMPLO.itens[0]);
    expect(validarComprovante({ ...c, itens: [{ ...item, unidade: 'TON' }] })).toBeNull();
    expect(validarComprovante({ ...c, itens: Array.from({ length: 301 }, () => item) })).toBeNull();
    expect(validarComprovante({ ...c, loja: 'x'.repeat(121) })).toBeNull();
  });
});
