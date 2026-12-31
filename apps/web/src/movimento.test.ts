// @vitest-environment node
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';

const css = readFileSync(join(__dirname, 'styles.css'), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');

/** Regras do arquivo, cada uma com o @media que a envolve. */
const fonte = () => {
  const saida: { media: string; seletor: string; corpo: string }[] = [];
  const pilha: string[] = [];
  let inicio = 0;
  for (let i = 0; i < css.length; i++) {
    if (css[i] === '{') {
      pilha.push(css.slice(inicio, i).trim());
      inicio = i + 1;
    } else if (css[i] === '}') {
      const seletor = pilha.pop() ?? '';
      if (!seletor.startsWith('@')) saida.push({ media: pilha.filter((p) => p.startsWith('@media')).join(' '), seletor, corpo: css.slice(inicio, i) });
      inicio = i + 1;
    }
  }
  return saida;
};

// o cartão em si (com o modificador de perfil), não os elementos dentro dele
const cartoes = /\.(gestao__cartao(--perfil)?|pdv__produto)(?![-_\w])/;

describe('movimento nos cartões (MERC-REV-026)', () => {
  const lista = fonte();

  it('passar o mouse não desloca o cartão', () => {
    expect(lista.filter((r) => cartoes.test(r.seletor) && r.seletor.includes(':hover') && /transform|translate/.test(r.corpo))).toEqual([]);
  });

  it('o realce de hover só vale onde há mouse, para não ficar preso depois do toque', () => {
    // devolver o fundo original do cartão não é realce
    const hover = lista.filter((r) => cartoes.test(r.seletor) && r.seletor.includes(':hover') && !/^\s*background: var\(--superficie\);\s*$/.test(r.corpo));
    expect(hover.length).toBeGreaterThan(0);
    for (const r of hover) expect(r.media, r.seletor).toContain('(hover: hover)');
  });

  it('cartões clicáveis respondem ao pressionar, sem movimento para quem pede menos movimento', () => {
    const pressao = lista.filter((r) => cartoes.test(r.seletor) && r.seletor.includes(':active'));
    for (const alvo of ['button.gestao__cartao', '.gestao__cartao--perfil', '.pdv__produto']) {
      const normal = pressao.filter((r) => r.seletor.includes(alvo) && !r.media);
      expect(normal.some((r) => r.corpo.includes('scale(0.97)') && r.corpo.includes('border-color')), alvo).toBe(true);
      expect(pressao.some((r) => r.seletor.includes(alvo) && r.media.includes('reduce') && r.corpo.includes('transform: none')), alvo).toBe(true);
    }
  });
});
