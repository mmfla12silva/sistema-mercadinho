import { describe, expect, it } from 'vitest';
import desktop from '../../desktop/src/ipc.ts?raw';
import conf from '../nginx.conf?raw';

// MERC-REV-012: a Web em nginx não enviava cabeçalhos de segurança.
describe('nginx da Web', () => {
  const cabecalho = (nome: string) => conf.match(new RegExp(`add_header ${nome} "([^"]+)" always;`))?.[1];

  it('envia a mesma política de conteúdo da interface do Desktop', () => {
    const doDesktop = [...desktop.slice(desktop.indexOf('export const CSP'), desktop.indexOf("].join('; ')")).matchAll(/"([^"]+)"/g)].map((m) => m[1]);
    expect(doDesktop.length).toBeGreaterThan(5);
    expect(cabecalho('Content-Security-Policy')).toBe(doDesktop.join('; '));
  });

  it('impede adivinhar o tipo, emoldurar a página e vazar o endereço', () => {
    expect(cabecalho('X-Content-Type-Options')).toBe('nosniff');
    expect(cabecalho('X-Frame-Options')).toBe('DENY');
    expect(cabecalho('Referrer-Policy')).toBe('no-referrer');
  });

  it('nenhum location declara add_header, que apagaria os cabeçalhos herdados', () => {
    const blocos = conf.match(/location [^\n]*\{[^{}]*\}/g) ?? [];
    expect(blocos.length).toBeGreaterThan(3);
    expect(blocos.filter((b) => b.includes('add_header'))).toEqual([]);
  });
});
