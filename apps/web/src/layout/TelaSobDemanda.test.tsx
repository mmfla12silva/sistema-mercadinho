// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { sobDemanda, TelaSobDemanda } from './TelaSobDemanda';

afterEach(cleanup);

const Ola = ({ nome }: { nome: string }) => <p>Olá, {nome}</p>;

describe('tela sob demanda', () => {
  it('avisa que está abrindo e depois mostra a tela', async () => {
    const Tela = sobDemanda(async () => ({ Ola }), 'Ola');
    render(
      <TelaSobDemanda>
        <Tela nome="loja" />
      </TelaSobDemanda>,
    );
    expect(screen.getByRole('status').textContent).toContain('Abrindo');
    expect(await screen.findByText('Olá, loja')).toBeTruthy();
  });

  it('quando o arquivo da tela não chega, explica e oferece recarregar, sem derrubar o resto', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => undefined);
    const recarregar = vi.fn();
    const Tela = sobDemanda(async (): Promise<{ Ola: typeof Ola }> => Promise.reject(new TypeError('Failed to fetch')), 'Ola');
    render(
      <>
        <p>menu</p>
        <TelaSobDemanda recarregar={recarregar}>
          <Tela nome="loja" />
        </TelaSobDemanda>
      </>,
    );
    expect((await screen.findByRole('alert')).textContent).toContain('Não foi possível abrir esta tela');
    expect(screen.getByText('menu')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Recarregar' }));
    expect(recarregar).toHaveBeenCalled();
    vi.restoreAllMocks();
  });
});
