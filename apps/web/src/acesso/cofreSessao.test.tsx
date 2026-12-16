import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { App } from '../App';
import { cofreDeSessao } from './cofreSessao';

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  window.sessionStorage.clear();
});

const guardada = { token: 'abcDEF123_-abcDEF123_-abcDEF123_-abcDEF123_-', expiraEm: '2099-01-01T00:00:00Z' };
const sessaoApi = {
  usuario: { id: 'u1', nome: 'Ana Operadora', email: 'ana@loja.test' },
  loja: { id: 'l1', nome: 'Loja Piloto' },
  perfil: { id: 'p1', nome: 'Operador' },
  permissoes: ['CONTAGEM_REGISTRAR'],
};
const saude = () => new Response('{"status":"UP","banco":"UP"}');

function memoria() {
  const dados = new Map<string, string>();
  vi.stubGlobal('localStorage', {
    getItem: (k: string) => dados.get(k) ?? null,
    setItem: (k: string, v: string) => void dados.set(k, v),
    removeItem: (k: string) => void dados.delete(k),
  });
}

function api(respostas: Record<string, () => Response>) {
  const chamadas: string[] = [];
  memoria();
  vi.stubGlobal('fetch', async (url: string, init?: RequestInit) => {
    chamadas.push(`${init?.method ?? 'GET'} ${url}`);
    const chave = Object.keys(respostas).find((k) => `${init?.method ?? 'GET'} ${url}`.endsWith(k));
    return chave ? respostas[chave]!() : new Response('{}', { status: 404 });
  });
  return chamadas;
}

describe('cofre de sessão da aba (Web/PWA)', () => {
  it('guarda, lê e limpa a sessão na aba', async () => {
    const cofre = cofreDeSessao()!;
    expect(await cofre.ler()).toBeNull();
    await cofre.guardar({ ...guardada, sessao: sessaoApi as never });
    expect((await cofre.ler())?.token).toBe(guardada.token);
    await cofre.limpar();
    expect(await cofre.ler()).toBeNull();
  });

  it('descarta sessão vencida ou corrompida sem consultar a rede', async () => {
    const cofre = cofreDeSessao()!;
    await cofre.guardar({ token: guardada.token, expiraEm: '2020-01-01T00:00:00Z' });
    expect(await cofre.ler()).toBeNull();
    expect(window.sessionStorage.getItem('mercadinho.sessao')).toBeNull();
    window.sessionStorage.setItem('mercadinho.sessao', '{nao e json');
    expect(await cofre.ler()).toBeNull();
    expect(window.sessionStorage.getItem('mercadinho.sessao')).toBeNull();
  });
});

describe('App na Web: a sessão sobrevive ao F5 na mesma aba', () => {
  it('login guarda a sessão da aba e um novo carregamento a recupera depois de a API confirmá-la', async () => {
    api({
      'POST /api/v1/auth/login': () => new Response(JSON.stringify({ ...guardada, sessao: sessaoApi })),
      'GET /api/v1/auth/sessao': () => new Response(JSON.stringify(sessaoApi)),
      '/api/v1/saude': saude,
    });
    render(<App />);
    fireEvent.change(await screen.findByLabelText('E-mail'), { target: { value: 'ana@loja.test' } });
    fireEvent.change(screen.getByLabelText('Senha'), { target: { value: 'senha-de-teste' } });
    fireEvent.click(screen.getByRole('button', { name: 'Entrar' }));
    expect(await screen.findByText('Ana Operadora')).toBeTruthy();
    await waitFor(() => expect(window.sessionStorage.getItem('mercadinho.sessao')).toContain(guardada.token));

    cleanup(); // F5: a aplicação sobe de novo, a aba é a mesma
    render(<App />);
    expect(await screen.findByText('Ana Operadora')).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Entrar' })).toBeNull();
  });

  it('sessão revogada (401) no recarregamento é apagada e volta à entrada', async () => {
    window.sessionStorage.setItem('mercadinho.sessao', JSON.stringify({ ...guardada, sessao: sessaoApi }));
    api({
      'GET /api/v1/auth/sessao': () => new Response(JSON.stringify({ codigo: 'NAO_AUTENTICADO', mensagem: 'x' }), { status: 401 }),
      '/api/v1/saude': saude,
    });
    render(<App />);
    expect(await screen.findByText(/expirou ou foi revogada/)).toBeTruthy();
    expect(window.sessionStorage.getItem('mercadinho.sessao')).toBeNull();
  });

  it('sair apaga a sessão da aba: o F5 seguinte pede nova entrada', async () => {
    window.sessionStorage.setItem('mercadinho.sessao', JSON.stringify({ ...guardada, sessao: sessaoApi }));
    api({
      'GET /api/v1/auth/sessao': () => new Response(JSON.stringify(sessaoApi)),
      'POST /api/v1/auth/logout': () => new Response(null, { status: 204 }),
      '/api/v1/saude': saude,
    });
    render(<App />);
    fireEvent.click(await screen.findByRole('button', { name: 'Sair' }));
    await screen.findByRole('button', { name: 'Entrar' });
    expect(window.sessionStorage.getItem('mercadinho.sessao')).toBeNull();
  });
});
