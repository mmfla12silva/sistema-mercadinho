import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { useState } from 'react';
import { afterEach, describe, expect, it } from 'vitest';
import { Janela } from './Janela';

afterEach(cleanup);

function Tela() {
  const [aberta, setAberta] = useState(false);
  return (
    <div>
      <nav data-testid="menu">
        <button type="button">Contagem</button>
      </nav>
      <main>
        <button type="button" onClick={() => setAberta(true)}>
          Abrir
        </button>
        {aberta && (
          <Janela titulo="Item" aoFechar={() => setAberta(false)}>
            <input aria-label="Nome" />
            <button type="button" disabled>
              Indisponível
            </button>
            <button type="button">Salvar</button>
          </Janela>
        )}
      </main>
    </div>
  );
}

const botao = (name: string | RegExp) => screen.getByRole('button', { name });
function abrir() {
  render(<Tela />);
  botao('Abrir').focus();
  fireEvent.click(botao('Abrir'));
}

// MERC-REV-004: o Tab saía da janela e chegava ao menu, e Enter trocava de tela.
describe('Janela: foco preso', () => {
  it('deixa o resto da tela inerte enquanto está aberta e devolve o foco ao fechar', () => {
    abrir();
    expect(screen.getByTestId('menu').hasAttribute('inert')).toBe(true);
    expect(botao('Abrir').hasAttribute('inert')).toBe(true);
    expect(screen.getByRole('dialog').closest('[inert]')).toBeNull();
    fireEvent.keyDown(screen.getByRole('dialog'), { key: 'Escape' });
    expect(document.querySelector('[inert]')).toBeNull();
    expect(document.activeElement).toBe(botao('Abrir'));
  });

  it('Tab no último volta ao primeiro, e Shift+Tab no primeiro vai ao último', () => {
    abrir();
    botao('Salvar').focus();
    fireEvent.keyDown(botao('Salvar'), { key: 'Tab' });
    expect(document.activeElement).toBe(botao(/Fechar/));
    fireEvent.keyDown(botao(/Fechar/), { key: 'Tab', shiftKey: true });
    expect(document.activeElement).toBe(botao('Salvar'));
  });

  it('Shift+Tab logo ao abrir vai ao último', () => {
    abrir();
    fireEvent.keyDown(screen.getByRole('dialog'), { key: 'Tab', shiftKey: true });
    expect(document.activeElement).toBe(botao('Salvar'));
  });
});
