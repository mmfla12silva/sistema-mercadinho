import { describe, expect, it } from 'vitest';
import { validarPedidoImpressao } from './ipc';
import { COMPROVANTE_EXEMPLO } from './perifericos/exemplo';

describe('validarPedidoImpressao', () => {
  it('aceita comprovante com os dois sinalizadores', () => {
    expect(validarPedidoImpressao({ comprovante: COMPROVANTE_EXEMPLO, reimpressao: false, abrirGaveta: true })?.comprovante.numero).toBe(128);
  });
  it('recusa sinalizador ausente, bytes crus e comprovante inválido', () => {
    expect(validarPedidoImpressao({ comprovante: COMPROVANTE_EXEMPLO, reimpressao: false })).toBeNull();
    expect(validarPedidoImpressao({ bytes: [27, 112, 0, 50, 250], reimpressao: false, abrirGaveta: true })).toBeNull();
    expect(validarPedidoImpressao({ comprovante: { ...COMPROVANTE_EXEMPLO, itens: [] }, reimpressao: false, abrirGaveta: false })).toBeNull();
    expect(validarPedidoImpressao(null)).toBeNull();
  });
});
