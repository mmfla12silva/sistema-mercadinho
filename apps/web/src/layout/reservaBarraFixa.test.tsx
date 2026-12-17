import { act, cleanup, render } from '@testing-library/react';
import { useState } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { useReservaBarraFixa } from './reservaBarraFixa';

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

function Tela({ posicao }: { posicao: 'fixed' | 'static' }) {
  const [barra, setBarra] = useState<HTMLElement | null>(null);
  useReservaBarraFixa(barra, '.raiz', '--barra-h');
  return (
    <div className="raiz" data-testid="raiz">
      <footer ref={setBarra} style={{ position: posicao }} />
    </div>
  );
}

const alturaDaBarra = (px: number) =>
  vi.spyOn(HTMLElement.prototype, 'offsetHeight', 'get').mockReturnValue(px);

describe('useReservaBarraFixa', () => {
  it('grava a altura da barra fixa na raiz e a remove ao desmontar', () => {
    alturaDaBarra(191);
    const { getByTestId, unmount } = render(<Tela posicao="fixed" />);
    const raiz = getByTestId('raiz');
    expect(raiz.style.getPropertyValue('--barra-h')).toBe('191px');
    unmount();
    expect(raiz.style.getPropertyValue('--barra-h')).toBe('');
  });

  it('barra que não é fixa (duas colunas) não reserva espaço', () => {
    alturaDaBarra(191);
    const { getByTestId } = render(<Tela posicao="static" />);
    expect(getByTestId('raiz').style.getPropertyValue('--barra-h')).toBe('0px');
  });

  it('acompanha a mudança de altura (a barra quebra em mais linhas) e a rotação da tela', () => {
    let aoMudar: () => void = () => undefined;
    vi.stubGlobal('ResizeObserver', class { constructor(f: () => void) { aoMudar = f; } observe() {} disconnect() {} });
    const altura = alturaDaBarra(100);
    const { getByTestId } = render(<Tela posicao="fixed" />);
    const raiz = getByTestId('raiz');
    expect(raiz.style.getPropertyValue('--barra-h')).toBe('100px');
    altura.mockReturnValue(190);
    act(() => aoMudar());
    expect(raiz.style.getPropertyValue('--barra-h')).toBe('190px');
    altura.mockReturnValue(120);
    act(() => { window.dispatchEvent(new Event('resize')); });
    expect(raiz.style.getPropertyValue('--barra-h')).toBe('120px');
  });
});
