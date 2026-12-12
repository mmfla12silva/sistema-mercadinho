import { act, cleanup, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { useConexao } from './conexao';

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

function Mostra({ sondar }: { sondar: () => Promise<unknown> }) {
  const { online } = useConexao(sondar);
  return <p>{online ? 'online' : 'offline'}</p>;
}

describe('useConexao', () => {
  it('cai ao perder a rede e só volta quando a API responde', async () => {
    const sondar = vi.fn(async () => ({}));
    render(<Mostra sondar={sondar} />);
    expect(screen.getByText('online')).toBeTruthy();

    act(() => {
      window.dispatchEvent(new Event('offline'));
    });
    expect(screen.getByText('offline')).toBeTruthy();

    sondar.mockRejectedValueOnce(new TypeError('Failed to fetch'));
    act(() => {
      window.dispatchEvent(new Event('online'));
    });
    await waitFor(() => expect(sondar).toHaveBeenCalledTimes(1));
    expect(screen.getByText('offline')).toBeTruthy(); // Wi-Fi sem internet: a API não respondeu

    act(() => {
      window.dispatchEvent(new Event('online'));
    });
    await waitFor(() => expect(screen.getByText('online')).toBeTruthy());
  });

  it('com o navegador sem rede não sonda a API', async () => {
    vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(false);
    const sondar = vi.fn(async () => ({}));
    render(<Mostra sondar={sondar} />);
    expect(screen.getByText('offline')).toBeTruthy();
    act(() => {
      window.dispatchEvent(new Event('online'));
    });
    await waitFor(() => expect(screen.getByText('offline')).toBeTruthy());
    expect(sondar).not.toHaveBeenCalled();
  });
});
