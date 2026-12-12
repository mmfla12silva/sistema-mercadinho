import { describe, expect, it } from 'vitest';
import { COMPROVANTE_EXEMPLO } from './exemplo';
import { PULSO_GAVETA, codificar, linhasDoComprovante, moeda, montarComprovante, montarPaginaDeTeste, quantidade } from './escpos';

const contem = (bytes: Uint8Array, trecho: number[]): boolean => {
  for (let i = 0; i + trecho.length <= bytes.length; i++) if (trecho.every((b, j) => bytes[i + j] === b)) return true;
  return false;
};

describe('formatação', () => {
  it('moeda em pt-BR com arredondamento de centavos', () => {
    expect(moeda(0)).toBe('0,00');
    expect(moeda(1234.5)).toBe('1.234,50');
    expect(moeda(0.1 + 0.2)).toBe('0,30');
    expect(moeda(-3.05)).toBe('-3,05');
  });
  it('quantidade sem zeros à direita', () => {
    expect(quantidade(2)).toBe('2');
    expect(quantidade(0.35)).toBe('0,35');
    expect(quantidade(1.25)).toBe('1,25');
  });
});

describe('codificar', () => {
  it('mapeia acentos para CP860 e o resto fora da tabela vira ?', () => {
    expect(codificar('Ação')).toEqual([0x41, 0x87, 0x84, 0x6f]);
    expect(codificar('€')).toEqual([0x3f]);
  });
  it('descarta caracteres de controle: texto da tela não vira comando da impressora', () => {
    const malicioso = 'A\x1bp\x00\x32\xfaB\n\x1d\x56';
    const bytes = codificar(malicioso);
    expect(bytes.every((b) => b >= 0x20)).toBe(true);
    expect(contem(Uint8Array.from(bytes), [0x1b, 0x70])).toBe(false);
  });
});

describe('comprovante', () => {
  const linhas = linhasDoComprovante(COMPROVANTE_EXEMPLO, 42);
  it('respeita a largura e traz os valores da venda registrada', () => {
    expect(linhas.every((l) => l.length <= 42)).toBe(true);
    const texto = linhas.join('\n');
    expect(texto).toContain('Venda 128');
    expect(texto).toMatch(/TOTAL\s+62,80/);
    expect(texto).toMatch(/Dinheiro\s+70,00/);
    expect(texto).toMatch(/Troco\s+7,20/);
    expect(texto).toMatch(/0,35 KG x 39,99\s+14,00/);
    expect(texto).toContain('Comprovante sem valor fiscal');
  });
  it('reimpressão é marcada e reproduz os mesmos números', () => {
    const segunda = linhasDoComprovante(COMPROVANTE_EXEMPLO, 42, true);
    expect(segunda.join('\n')).toContain('REIMPRESSÃO');
    expect(segunda.filter((l) => /TOTAL|Troco|Dinheiro/.test(l))).toEqual(linhas.filter((l) => /TOTAL|Troco|Dinheiro/.test(l)));
  });
  it('gaveta só abre quando pedido; a reimpressão do chamador nunca a pede', () => {
    const com = montarComprovante(COMPROVANTE_EXEMPLO, { colunas: 42, abrirGaveta: true });
    const sem = montarComprovante(COMPROVANTE_EXEMPLO, { colunas: 42 });
    expect(contem(com, PULSO_GAVETA)).toBe(true);
    expect(contem(sem, PULSO_GAVETA)).toBe(false);
    expect(Array.from(com.slice(0, 5))).toEqual([0x1b, 0x40, 0x1b, 0x74, 0x03]);
    expect(contem(com, [0x1d, 0x56])).toBe(true); // corte
  });
  it('página de teste imprime sem pulso de gaveta', () => {
    expect(contem(montarPaginaDeTeste(42), PULSO_GAVETA)).toBe(false);
  });
});
