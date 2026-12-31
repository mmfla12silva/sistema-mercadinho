import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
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

  it('ao perder a conexão some o "API: UP" lido antes, que já não vale', async () => {
    vi.stubGlobal('fetch', async () => new Response(JSON.stringify({ status: 'UP', banco: 'UP' })));
    render(<App />);
    expect(await screen.findByText(/API: UP · Banco: UP/)).toBeTruthy();
    window.dispatchEvent(new Event('offline'));
    await waitFor(() => expect(screen.queryByText(/API: UP · Banco: UP/)).toBeNull());
    expect(screen.getAllByText(/Sem conexão/).length).toBeGreaterThan(0);
  });

  it('mostra erro quando a API cai', async () => {
    vi.stubGlobal('fetch', async () => {
      throw new Error('rede');
    });
    render(<App />);
    expect(await screen.findByText(/API indisponível: rede/)).toBeTruthy();
  });
});

describe('App no Desktop (sessão guardada)', () => {
  const guardada = { token: 'abcDEF123_-abcDEF123_-abcDEF123_-abcDEF123_-', expiraEm: '2030-01-01T00:00:00Z' };
  const sessaoApi = {
    usuario: { id: 'u1', nome: 'Ana Operadora', email: 'ana@loja.test' },
    loja: { id: 'l1', nome: 'Loja Piloto' },
    perfil: { id: 'p1', nome: 'Operador' },
    permissoes: ['CONTAGEM_REGISTRAR'],
  };

  function memoria() {
    const dados = new Map<string, string>();
    vi.stubGlobal('localStorage', {
      getItem: (k: string) => dados.get(k) ?? null,
      setItem: (k: string, v: string) => void dados.set(k, v),
      removeItem: (k: string) => void dados.delete(k),
    });
  }

  function ponte(inicial: (typeof guardada & { sessao?: typeof sessaoApi }) | null) {
    memoria();
    const ponte = {
      consultarSaude: async () => ({ status: 'UP', banco: 'UP' }),
      sessao: {
        ler: vi.fn(async () => inicial),
        guardar: vi.fn(async () => true),
        limpar: vi.fn(async () => undefined),
      },
    };
    vi.stubGlobal('mercadinho', ponte);
    Object.defineProperty(window, 'mercadinho', { value: ponte, configurable: true });
    return ponte;
  }

  afterEach(() => {
    Reflect.deleteProperty(window, 'mercadinho');
  });

  function api(respostas: Record<string, () => Response>) {
    const chamadas: string[] = [];
    vi.stubGlobal('fetch', async (url: string, init?: RequestInit) => {
      chamadas.push(`${init?.method ?? 'GET'} ${url}`);
      const chave = Object.keys(respostas).find((k) => `${init?.method ?? 'GET'} ${url}`.endsWith(k));
      return chave ? respostas[chave]!() : new Response('{}', { status: 404 });
    });
    return chamadas;
  }

  it('recupera a sessão guardada depois de a API confirmá-la', async () => {
    ponte(guardada);
    api({ 'GET /api/v1/auth/sessao': () => new Response(JSON.stringify(sessaoApi)), '/api/v1/saude': () => new Response('{"status":"UP","banco":"UP"}') });
    render(<App />);
    expect(await screen.findByText('Ana Operadora')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Trocar operador' })).toBeTruthy();
  });

  it('sessão revogada (401) é apagada e volta à entrada', async () => {
    const p = ponte(guardada);
    api({
      'GET /api/v1/auth/sessao': () => new Response(JSON.stringify({ codigo: 'NAO_AUTENTICADO', mensagem: 'x' }), { status: 401 }),
      '/api/v1/saude': () => new Response('{"status":"UP","banco":"UP"}'),
    });
    render(<App />);
    expect(await screen.findByText(/expirou ou foi revogada/)).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Entrar' })).toBeTruthy();
    expect(p.sessao.limpar).toHaveBeenCalled();
  });

  it('sem rede não libera acesso nem apaga a sessão guardada', async () => {
    const p = ponte(guardada);
    vi.stubGlobal('fetch', async () => {
      throw new TypeError('rede');
    });
    render(<App />);
    expect(await screen.findByText(/Não foi possível verificar a sessão/)).toBeTruthy();
    expect(screen.queryByText('Ana Operadora')).toBeNull();
    expect(screen.getByRole('button', { name: 'Tentar novamente' })).toBeTruthy();
    expect(p.sessao.limpar).not.toHaveBeenCalled();
  });

  it('trocar operador apaga a sessão guardada, revoga no servidor e pede nova entrada', async () => {
    const p = ponte(guardada);
    const chamadas = api({
      'GET /api/v1/auth/sessao': () => new Response(JSON.stringify(sessaoApi)),
      'POST /api/v1/auth/logout': () => new Response(null, { status: 204 }),
      '/api/v1/saude': () => new Response('{"status":"UP","banco":"UP"}'),
    });
    render(<App />);
    fireEvent.click(await screen.findByRole('button', { name: 'Trocar operador' }));
    expect(await screen.findByText('Informe o próximo operador.')).toBeTruthy();
    expect(screen.queryByText('Ana Operadora')).toBeNull();
    expect(p.sessao.limpar).toHaveBeenCalled();
    await waitFor(() => expect(chamadas).toContain('POST /api/v1/auth/logout'));
  });

  it('login guarda a sessão cifrada pelo Desktop', async () => {
    const p = ponte(null);
    api({
      'POST /api/v1/auth/login': () => new Response(JSON.stringify({ token: guardada.token, expiraEm: guardada.expiraEm, sessao: sessaoApi })),
      '/api/v1/saude': () => new Response('{"status":"UP","banco":"UP"}'),
    });
    render(<App />);
    fireEvent.change(await screen.findByLabelText('E-mail'), { target: { value: 'ana@loja.test' } });
    fireEvent.change(screen.getByLabelText('Senha'), { target: { value: 'senha-de-teste' } });
    fireEvent.click(screen.getByRole('button', { name: 'Entrar' }));
    expect(await screen.findByText('Ana Operadora')).toBeTruthy();
    expect(p.sessao.guardar).toHaveBeenCalledWith({ token: guardada.token, expiraEm: guardada.expiraEm, sessao: sessaoApi });
    // MERC-REV-022: depois de entrar, o "tudo certo" técnico não ocupa mais o topo das telas
    expect(screen.queryByText(/API: UP/)).toBeNull();
  });

  it('sem rede reabre com a última sessão verificada, avisa e mantém o escopo do operador', async () => {
    const p = ponte({ ...guardada, sessao: sessaoApi });
    vi.stubGlobal('fetch', async () => {
      throw new TypeError('rede');
    });
    render(<App />);
    expect(await screen.findByText('Ana Operadora')).toBeTruthy();
    expect(await screen.findByText(/Terminal reaberto sem rede/)).toBeTruthy();
    expect(screen.getByRole('button', { name: /Contagem/ })).toBeTruthy();
    expect(p.sessao.limpar).not.toHaveBeenCalled();
  });

  it('ao reconectar, revalida na API e adota as permissões atuais (perda de permissão vale na hora)', async () => {
    const p = ponte({ ...guardada, sessao: sessaoApi });
    let comRede = false;
    const semPermissoes = { ...sessaoApi, permissoes: [] as string[] };
    vi.stubGlobal('fetch', async (url: string) => {
      if (!comRede) throw new TypeError('rede');
      if (String(url).endsWith('/api/v1/saude')) return new Response('{"status":"UP","banco":"UP"}');
      if (String(url).endsWith('/api/v1/auth/sessao')) return new Response(JSON.stringify(semPermissoes));
      return new Response('[]');
    });
    render(<App />);
    expect(await screen.findByText(/Terminal reaberto sem rede/)).toBeTruthy();
    comRede = true;
    window.dispatchEvent(new Event('online'));
    await waitFor(() => expect(screen.queryByText(/Terminal reaberto sem rede/)).toBeNull(), { timeout: 5000 });
    await waitFor(() => expect(screen.queryByRole('button', { name: /Contagem/ })).toBeNull(), { timeout: 5000 });
    expect(p.sessao.guardar).toHaveBeenCalledWith({ token: guardada.token, expiraEm: guardada.expiraEm, sessao: semPermissoes });
  });

  it('sessão guardada sem instantâneo (versão anterior) continua exigindo a API', async () => {
    ponte(guardada);
    vi.stubGlobal('fetch', async () => {
      throw new TypeError('rede');
    });
    render(<App />);
    expect(await screen.findByText(/Não foi possível verificar a sessão/)).toBeTruthy();
  });
});
