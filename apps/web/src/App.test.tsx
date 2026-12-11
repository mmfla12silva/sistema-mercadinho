import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { App } from './App';

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe('App', () => {
  it('mostra API e banco disponíveis', async () => {
    vi.stubGlobal('fetch', async () => new Response(JSON.stringify({ status: 'UP', banco: 'UP' })));
    render(<App />);
    expect(await screen.findByText(/API: UP · Banco: UP/)).toBeTruthy();
  });

  it('mostra erro quando a API cai', async () => {
    vi.stubGlobal('fetch', async () => {
      throw new Error('rede');
    });
    render(<App />);
    expect(await screen.findByText(/API indisponível: rede/)).toBeTruthy();
  });
});
