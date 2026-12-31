import { cleanup, render } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import app from '../App.tsx?raw';
import { Icone } from './Icones';

afterEach(cleanup);

// MERC-REV-010: o menu misturava emojis com ícones de linha, e Compras/Recebimento e Balança/Ajustes eram iguais.
describe('Ícones do menu', () => {
  const ids = [...app.matchAll(/\{ id: '(\w+)', rotulo:/g)].map((m) => m[1]!);

  it('todo item do menu tem um ícone de linha próprio', () => {
    expect(ids.length).toBeGreaterThan(20);
    const desenhos = ids.map((id) => {
      const { container, unmount } = render(<Icone id={id} />);
      const svg = container.querySelector('svg')?.innerHTML ?? '';
      unmount();
      return [id, svg] as const;
    });
    expect(desenhos.filter(([, svg]) => !svg).map(([id]) => id)).toEqual([]);
    expect(new Set(desenhos.map(([, svg]) => svg)).size).toBe(ids.length);
  });
});
