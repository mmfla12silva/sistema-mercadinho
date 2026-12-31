import { afterEach, describe, expect, it } from 'vitest';
import { definirFusoDaLoja, hojeNaLoja, mesCorrenteNaLoja } from './hoje';

describe('hoje na loja', () => {
  afterEach(() => definirFusoDaLoja(undefined));

  it('usa o fuso da loja, e não o do aparelho, para dizer que dia é hoje', () => {
    const agora = new Date('2026-04-01T03:30:00Z');
    definirFusoDaLoja('America/Cuiaba');
    expect(hojeNaLoja(agora)).toBe('2026-03-31');
    definirFusoDaLoja('America/Sao_Paulo');
    expect(hojeNaLoja(agora)).toBe('2026-04-01');
  });

  it('o período padrão é o mês do dia da loja', () => {
    definirFusoDaLoja('America/Cuiaba');
    expect(mesCorrenteNaLoja(new Date('2026-04-01T03:30:00Z'))).toEqual({ de: '2026-03-01', ate: '2026-03-31' });
  });
});
