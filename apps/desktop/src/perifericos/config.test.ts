import { describe, expect, it } from 'vitest';
import { CONFIG_VAZIA, lerConfigPerifericos } from './config';

describe('lerConfigPerifericos', () => {
  it('sem configuração, nada fica configurado', () => {
    for (const v of [undefined, null, {}, { perifericos: 'x' }]) expect(lerConfigPerifericos(v)).toEqual(CONFIG_VAZIA);
  });
  it('lê impressora de rede, gaveta pela impressora e balança', () => {
    const c = lerConfigPerifericos({
      perifericos: {
        colunas: 42,
        impressora: { tipo: 'rede', host: '192.168.0.50' },
        gaveta: { viaImpressora: true },
        balanca: { porta: 'com4', baud: 4800, protocolo: 'texto' },
      },
    });
    expect(c).toEqual({
      colunas: 42,
      paginaCodigo: 3,
      impressora: { tipo: 'rede', host: '192.168.0.50', porta: 9100 },
      gaveta: true,
      balanca: { porta: 'COM4', baud: 4800, protocolo: 'texto' },
    });
  });
  it('aceita COM e compartilhamento, recusa caminhos arbitrários do disco', () => {
    const imp = (caminho: string) => lerConfigPerifericos({ perifericos: { impressora: { tipo: 'caminho', caminho } } }).impressora;
    expect(imp('COM3')).toEqual({ tipo: 'caminho', caminho: 'COM3' });
    expect(imp('\\\\localhost\\TERMICA')).toEqual({ tipo: 'caminho', caminho: '\\\\localhost\\TERMICA' });
    for (const ruim of ['C:\\Windows\\system.ini', '..\\..\\x', '/etc/passwd', 'COM3\\..\\x', '\\\\.\\PhysicalDrive0']) expect(imp(ruim)).toBeNull();
  });
  it('gaveta exige impressora; valores inválidos caem no padrão', () => {
    expect(lerConfigPerifericos({ perifericos: { gaveta: { viaImpressora: true } } }).gaveta).toBe(false);
    const c = lerConfigPerifericos({ perifericos: { colunas: 500, impressora: { tipo: 'rede', host: 'a b', porta: 70000 }, balanca: { porta: '/dev/ttyS0' } } });
    expect(c.colunas).toBe(48);
    expect(c.impressora).toBeNull();
    expect(c.balanca).toBeNull();
  });
});
