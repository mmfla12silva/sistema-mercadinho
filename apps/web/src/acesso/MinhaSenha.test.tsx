import { ErroApi } from '@mercadinho/contracts';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { MinhaSenha } from './MinhaSenha';

afterEach(cleanup);

function preencher(atual: string, nova: string, confirmacao: string) {
  fireEvent.change(screen.getByLabelText('Senha atual'), { target: { value: atual } });
  fireEvent.change(screen.getByLabelText(/^Nova senha/), { target: { value: nova } });
  fireEvent.change(screen.getByLabelText('Confirme a nova senha'), { target: { value: confirmacao } });
  fireEvent.click(screen.getByRole('button', { name: 'Trocar senha' }));
}

describe('MinhaSenha', () => {
  it('troca a senha, avisa e limpa os campos', async () => {
    const trocar = vi.fn(async () => {});
    render(<MinhaSenha trocar={trocar} online />);
    preencher('senha-atual-123', 'senha-nova-4567', 'senha-nova-4567');
    await waitFor(() => expect(screen.getByRole('status').textContent).toContain('Senha alterada'));
    expect(trocar).toHaveBeenCalledWith({ senhaAtual: 'senha-atual-123', novaSenha: 'senha-nova-4567' });
    expect((screen.getByLabelText('Senha atual') as HTMLInputElement).value).toBe('');
  });

  it('não envia senha curta nem confirmação diferente', () => {
    const trocar = vi.fn(async () => {});
    render(<MinhaSenha trocar={trocar} online />);
    preencher('senha-atual-123', 'curta', 'curta');
    expect(screen.getByRole('alert').textContent).toContain('10 a 72');
    preencher('senha-atual-123', 'senha-nova-4567', 'senha-nova-0000');
    expect(screen.getByRole('alert').textContent).toContain('não confere');
    expect(trocar).not.toHaveBeenCalled();
  });

  it('mostra a recusa da API', async () => {
    render(<MinhaSenha trocar={async () => { throw new ErroApi(400, 'SENHA_ATUAL_INCORRETA', 'Senha atual incorreta.'); }} online />);
    preencher('errada-000000', 'senha-nova-4567', 'senha-nova-4567');
    await waitFor(() => expect(screen.getByRole('alert').textContent).toContain('Senha atual incorreta.'));
  });

  it('sem conexão não permite enviar', () => {
    render(<MinhaSenha trocar={async () => {}} online={false} />);
    expect((screen.getByRole('button', { name: 'Trocar senha' }) as HTMLButtonElement).disabled).toBe(true);
  });
});
