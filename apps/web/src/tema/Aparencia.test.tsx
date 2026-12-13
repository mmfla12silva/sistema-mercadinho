import { ErroApi } from '@mercadinho/contracts';
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { useState } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Aparencia } from './Aparencia';
import { aplicarCorPrimaria } from './tema';
import type { TemaVigente } from './useTema';

afterEach(() => {
  cleanup();
  document.documentElement.removeAttribute('style');
});

const primaria = () => document.documentElement.style.getPropertyValue('--cor-primaria');

/** Liga a tela ao documento como o hook useTema faz: prévia (se houver) ou o tema vigente pintam a interface. */
function Tela({ salvar, recarregar = async () => undefined, podeEditar = true, online = true }: {
  salvar: (cor: string) => Promise<TemaVigente>;
  recarregar?: () => Promise<void>;
  podeEditar?: boolean;
  online?: boolean;
}) {
  const [vigente, setVigente] = useState<TemaVigente>({ versao: 1, corPrimaria: '#0F766E', origem: 'api' });
  const [previa, setPrevia] = useState<string | null>(null);
  aplicarCorPrimaria(previa ?? vigente.corPrimaria);
  return (
    <Aparencia
      vigente={vigente}
      previa={previa}
      definirPrevia={setPrevia}
      salvar={async (c) => {
        const novo = await salvar(c);
        setVigente(novo);
        setPrevia(null);
        return novo;
      }}
      recarregar={recarregar}
      podeEditar={podeEditar}
      online={online}
    />
  );
}

const campo = () => screen.getByLabelText('Cor primária (#RRGGBB)') as HTMLInputElement;
const digitar = (v: string) => fireEvent.change(campo(), { target: { value: v } });

describe('Configurações · Aparência', () => {
  it('mostra a prévia imediata na interface e só grava ao confirmar', async () => {
    const salvar = vi.fn(async (cor: string): Promise<TemaVigente> => ({ versao: 2, corPrimaria: cor, origem: 'api' }));
    render(<Tela salvar={salvar} />);
    digitar('#1D4ED8');
    expect(primaria()).toBe('#1D4ED8'); // prévia aplicada sem gravar
    expect(salvar).not.toHaveBeenCalled();
    expect(screen.getByText(/Contraste .*:1 com branco/)).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Confirmar e gravar' }));
    await waitFor(() => expect(salvar).toHaveBeenCalledWith('#1D4ED8'));
    expect(await screen.findByText(/Tema gravado \(versão 2\)/)).toBeTruthy();
    expect(primaria()).toBe('#1D4ED8');
  });

  it('cancelar descarta a prévia e volta ao tema salvo', () => {
    render(<Tela salvar={vi.fn()} />);
    digitar('#7C2D12');
    expect(primaria()).toBe('#7C2D12');
    fireEvent.click(screen.getByRole('button', { name: 'Cancelar' }));
    expect(primaria()).toBe('#0F766E');
    expect(campo().value).toBe('#0F766E');
  });

  it('restaurar padrão mostra o padrão em prévia e exige confirmar para gravar', async () => {
    const salvar = vi.fn(async (cor: string): Promise<TemaVigente> => ({ versao: 3, corPrimaria: cor, origem: 'api' }));
    render(<Tela salvar={salvar} />);
    digitar('#1D4ED8');
    fireEvent.click(screen.getByRole('button', { name: 'Restaurar padrão' }));
    expect(campo().value).toBe('#0F766E');
    expect(primaria()).toBe('#0F766E');
    expect(salvar).not.toHaveBeenCalled();
  });

  it('cor sem contraste é recusada com o motivo, não vai para a prévia e não habilita gravar', () => {
    render(<Tela salvar={vi.fn()} />);
    digitar('#FACC15');
    expect(screen.getByRole('alert').textContent).toMatch(/Cor clara demais.*4,5:1/);
    expect(primaria()).toBe('#0F766E');
    expect((screen.getByRole('button', { name: 'Confirmar e gravar' }) as HTMLButtonElement).disabled).toBe(true);
    digitar('azul');
    expect(screen.getByRole('alert').textContent).toMatch(/#RRGGBB/);
  });

  it('conflito de versão recarrega a versão atual e avisa, sem perder a tela', async () => {
    const recarregar = vi.fn(async () => undefined);
    const salvar = vi.fn(async () => {
      throw new ErroApi(409, 'VERSAO_DESATUALIZADA', 'velha');
    });
    render(<Tela salvar={salvar} recarregar={recarregar} />);
    digitar('#1D4ED8');
    fireEvent.click(screen.getByRole('button', { name: 'Confirmar e gravar' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/Outra pessoa alterou o tema/);
    expect(recarregar).toHaveBeenCalled();
  });

  it('mostra o erro da API e usa ícone e texto, não só cor', async () => {
    const salvar = vi.fn(async () => {
      throw new ErroApi(403, 'ACESSO_NEGADO', 'Você não tem permissão para esta operação.');
    });
    render(<Tela salvar={salvar} />);
    digitar('#1D4ED8');
    fireEvent.click(screen.getByRole('button', { name: 'Confirmar e gravar' }));
    const erro = await screen.findByRole('alert');
    expect(erro.textContent).toContain('✖');
    expect(erro.textContent).toContain('Você não tem permissão');
  });

  it('sem conexão ou sem permissão a gravação fica bloqueada com a explicação', () => {
    const { unmount } = render(<Tela salvar={vi.fn()} online={false} />);
    digitar('#1D4ED8');
    expect(screen.getByText(/exige conexão com a API/)).toBeTruthy();
    expect((screen.getByRole('button', { name: 'Confirmar e gravar' }) as HTMLButtonElement).disabled).toBe(true);
    unmount();
    render(<Tela salvar={vi.fn()} podeEditar={false} />);
    expect(campo().disabled).toBe(true);
    expect(screen.getByText(/não pode alterar a aparência/)).toBeTruthy();
  });

  it('a prévia exibe os estados semânticos com ícone e rótulo', () => {
    render(<Tela salvar={vi.fn()} />);
    const lista = screen.getByLabelText('Estados que não mudam com o tema');
    for (const rotulo of ['Erro', 'Sucesso', 'Alerta', 'Sincronizando', 'Sem conexão']) expect(lista.textContent).toContain(rotulo);
    act(() => undefined);
  });
});
