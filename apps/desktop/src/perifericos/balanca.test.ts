import { describe, expect, it } from 'vitest';
import { interpretarPeso, lerPesoDaBalanca, type AbrirSerial } from './balanca';

const quadro = (corpo: string) => Uint8Array.from(Buffer.from(`\x02${corpo}\x03`, 'latin1'));

describe('interpretarPeso', () => {
  it('toledo-prix: gramas em 5 dígitos', () => {
    expect(interpretarPeso('toledo-prix', quadro('01250'))).toBe(1.25);
    expect(interpretarPeso('toledo-prix', quadro('00350'))).toBe(0.35);
  });
  it('toledo-prix: instável, negativo e lixo viram leitura inválida com mensagem útil', () => {
    expect(() => interpretarPeso('toledo-prix', quadro('IIIII'))).toThrow(/instável/);
    expect(() => interpretarPeso('toledo-prix', quadro('NNNNN'))).toThrow(/negativo|capacidade/);
    expect(() => interpretarPeso('toledo-prix', quadro('12a45'))).toThrow(/formato desconhecido/);
    expect(() => interpretarPeso('toledo-prix', Uint8Array.from([0x02, 0x30]))).toThrow(/incompleta/);
  });
  it('texto: kg por padrão, g e vírgula decimal', () => {
    expect(interpretarPeso('texto', Buffer.from('  1,250 kg\r\n'))).toBe(1.25);
    expect(interpretarPeso('texto', Buffer.from('250 g\r\n'))).toBe(0.25);
    expect(interpretarPeso('texto', Buffer.from('0.500\r\n'))).toBe(0.5);
    expect(() => interpretarPeso('texto', Buffer.from('erro\r\n'))).toThrow();
  });
});

describe('lerPesoDaBalanca', () => {
  const cfg = { porta: 'COM4', baud: 9600, protocolo: 'toledo-prix' as const };
  it('pede o peso com ENQ e fecha a porta', async () => {
    let pedido: Uint8Array | null = null;
    let fechada = false;
    const abrir: AbrirSerial = async () => ({
      perguntar: async (p) => {
        pedido = p;
        return quadro('00750');
      },
      fechar: async () => {
        fechada = true;
      },
    });
    expect(await lerPesoDaBalanca(cfg, abrir)).toBe(0.75);
    expect(Array.from(pedido!)).toEqual([0x05]);
    expect(fechada).toBe(true);
  });
  it('porta ausente vira falha INDISPONIVEL e a porta é fechada mesmo com erro', async () => {
    const abrir: AbrirSerial = async () => {
      throw Object.assign(new Error('x'), { code: 'ENOENT' });
    };
    await expect(lerPesoDaBalanca(cfg, abrir)).rejects.toMatchObject({ codigo: 'INDISPONIVEL' });
    let fechada = false;
    const falha: AbrirSerial = async () => ({
      perguntar: async () => quadro('IIIII'),
      fechar: async () => {
        fechada = true;
      },
    });
    await expect(lerPesoDaBalanca(cfg, falha)).rejects.toMatchObject({ codigo: 'LEITURA_INVALIDA' });
    expect(fechada).toBe(true);
  });
});
