import { afterEach, describe, expect, it } from 'vitest';
import { dataHoraNaLoja, deCampoNaLoja, definirFusoDaLoja, hojeNaLoja, mesCorrenteNaLoja, paraCampoNaLoja } from './hoje';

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

describe('data e hora no fuso da loja', () => {
  afterEach(() => definirFusoDaLoja(undefined));

  // Cuiabá é UTC−4; o resultado não pode depender do fuso de quem roda o teste.
  it('o campo mostra a hora da loja', () => {
    definirFusoDaLoja('America/Cuiaba');
    expect(paraCampoNaLoja('2027-01-01T03:59:00Z')).toBe('2026-12-31T23:59');
    expect(paraCampoNaLoja('2027-01-01T04:00:00Z')).toBe('2027-01-01T00:00');
  });

  it('o que se digita é lido como hora da loja', () => {
    definirFusoDaLoja('America/Cuiaba');
    expect(deCampoNaLoja('2026-12-31T23:59').toISOString()).toBe('2027-01-01T03:59:00.000Z');
    definirFusoDaLoja('America/Noronha');
    expect(deCampoNaLoja('2026-12-31T23:59').toISOString()).toBe('2027-01-01T01:59:00.000Z');
  });

  it('acerta os dois lados de uma virada de horário de verão', () => {
    definirFusoDaLoja('America/New_York');
    expect(deCampoNaLoja('2027-03-14T01:30').toISOString()).toBe('2027-03-14T06:30:00.000Z');
    expect(deCampoNaLoja('2027-03-14T03:30').toISOString()).toBe('2027-03-14T07:30:00.000Z');
  });

  it('a data exibida é a da loja', () => {
    definirFusoDaLoja('America/Cuiaba');
    expect(dataHoraNaLoja('2027-01-01T03:59:00Z')).toMatch(/31\/12\/(20)?26,? 23:59/);
  });

  it('sessão antiga, sem fuso, continua no fuso do aparelho', () => {
    const d = new Date(2027, 0, 1, 10, 30);
    expect(paraCampoNaLoja(d.toISOString())).toBe('2027-01-01T10:30');
    expect(deCampoNaLoja('2027-01-01T10:30').getTime()).toBe(d.getTime());
  });
});
