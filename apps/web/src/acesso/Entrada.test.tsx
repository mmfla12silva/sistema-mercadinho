import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { App } from '../App';
import { Entrada } from './Entrada';

beforeEach(() => {
  const dados = new Map<string, string>();
  vi.stubGlobal('localStorage', {
    getItem: (k: string) => dados.get(k) ?? null,
    setItem: (k: string, v: string) => void dados.set(k, v),
    removeItem: (k: string) => void dados.delete(k),
  });
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const sessaoApi = {
  usuario: { id: 'u1', nome: 'Ana Operadora', email: 'ana@loja.test' },
  loja: { id: 'l1', nome: 'Loja Piloto' },
  perfil: { id: 'p1', nome: 'Operador' },
  permissoes: ['PDV_OPERAR', 'CAIXA_OPERAR'],
};
const login = { token: 'abcDEF123_-abcDEF123_-abcDEF123_-abcDEF123_-', expiraEm: '2030-01-01T00:00:00Z', sessao: sessaoApi };
const json = (corpo: unknown, status = 200) => new Response(JSON.stringify(corpo), { status });

function preencher(email = 'ana@loja.test', senha = 'senha-de-teste') {
  fireEvent.change(screen.getByLabelText('E-mail'), { target: { value: email } });
  fireEvent.change(screen.getByLabelText('Senha'), { target: { value: senha } });
}

function api(rotas: Record<string, (corpo?: unknown) => Response>) {
  const chamadas: { chave: string; corpo?: unknown }[] = [];
  vi.stubGlobal('fetch', async (url: string, init?: RequestInit) => {
    const chave = `${init?.method ?? 'GET'} ${url}`;
    const corpo = init?.body ? JSON.parse(String(init.body)) : undefined;
    chamadas.push({ chave, corpo });
    const rota = Object.keys(rotas).find((k) => chave.endsWith(k));
    return rota ? rotas[rota]!(corpo) : json({}, 404);
  });
  return chamadas;
}

describe('Entrada (Web/PWA/Desktop)', () => {
  it('mostra carregando e entrega a sessão ao entrar', async () => {
    let liberar!: () => void;
    vi.stubGlobal('fetch', () => new Promise((r) => (liberar = () => r(json(login)))));
    const aoEntrar = vi.fn();
    render(<Entrada apiUrl="" aviso={null} online aoEntrar={aoEntrar} />);
    preencher();
    fireEvent.click(screen.getByRole('button', { name: 'Entrar' }));
    expect(await screen.findByRole('button', { name: 'Entrando…' })).toHaveProperty('disabled', true);
    liberar();
    await waitFor(() => expect(aoEntrar).toHaveBeenCalledWith(login));
  });

  it('credenciais inválidas: avisa, limpa a senha e mantém o e-mail', async () => {
    api({ 'POST /api/v1/auth/login': () => json({ codigo: 'CREDENCIAIS_INVALIDAS', mensagem: 'x' }, 401) });
    render(<Entrada apiUrl="" aviso={null} online aoEntrar={vi.fn()} />);
    preencher();
    fireEvent.click(screen.getByRole('button', { name: 'Entrar' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/E-mail ou senha inválidos/);
    expect((screen.getByLabelText('E-mail') as HTMLInputElement).value).toBe('ana@loja.test');
    expect((screen.getByLabelText('Senha') as HTMLInputElement).value).toBe('');
  });

  it('API indisponível: mantém o digitado e permite tentar de novo até entrar', async () => {
    let fora = true;
    const aoEntrar = vi.fn();
    vi.stubGlobal('fetch', async () => {
      if (fora) throw new TypeError('Failed to fetch');
      return json(login);
    });
    render(<Entrada apiUrl="" aviso={null} online aoEntrar={aoEntrar} />);
    preencher();
    fireEvent.click(screen.getByRole('button', { name: 'Entrar' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/Não foi possível falar com a API/);
    expect((screen.getByLabelText('Senha') as HTMLInputElement).value).toBe('senha-de-teste');
    fora = false;
    fireEvent.click(screen.getByRole('button', { name: 'Tentar novamente' }));
    await waitFor(() => expect(aoEntrar).toHaveBeenCalledWith(login));
  });

  it('sem rede não libera acesso e avisa; com a rede de volta a mesma tela entra, mesmo com o estado antigo', async () => {
    let fora = true;
    const aoEntrar = vi.fn();
    vi.stubGlobal('fetch', async () => {
      if (fora) throw new TypeError('Failed to fetch');
      return json(login);
    });
    render(<Entrada apiUrl="" aviso={null} online={false} aoEntrar={aoEntrar} />);
    preencher();
    fireEvent.click(screen.getByRole('button', { name: 'Entrar' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/Sem conexão/);
    expect(aoEntrar).not.toHaveBeenCalled();
    fora = false;
    fireEvent.click(screen.getByRole('button', { name: 'Tentar novamente' }));
    await waitFor(() => expect(aoEntrar).toHaveBeenCalledWith(login));
  });

  it('mais de uma loja: mostra as lojas pelo nome e repete o login com a escolhida', async () => {
    const lojas = [{ id: 'l1', nome: 'Loja Centro' }, { id: 'l2', nome: 'Loja Bairro' }];
    const chamadas = api({
      'POST /api/v1/auth/login': (c) => ((c as { lojaId?: string }).lojaId ? json(login) : json({ codigo: 'LOJA_OBRIGATORIA', mensagem: 'x', lojas }, 400)),
    });
    const aoEntrar = vi.fn();
    render(<Entrada apiUrl="" aviso={null} online aoEntrar={aoEntrar} />);
    expect(screen.queryByLabelText('Loja')).toBeNull();
    preencher();
    fireEvent.click(screen.getByRole('button', { name: 'Entrar' }));
    const seletor = await screen.findByLabelText('Loja');
    expect(screen.getByRole('option', { name: 'Loja Bairro' })).toBeTruthy();
    expect((screen.getByLabelText('Senha') as HTMLInputElement).value).toBe('senha-de-teste');
    fireEvent.change(seletor, { target: { value: 'l1' } });
    fireEvent.click(screen.getByRole('button', { name: 'Entrar' }));
    await waitFor(() => expect(aoEntrar).toHaveBeenCalledWith(login));
    expect(chamadas.at(-1)?.corpo).toEqual({ email: 'ana@loja.test', senha: 'senha-de-teste', lojaId: 'l1' });
  });

  it('não registra a senha nem o token em console', async () => {
    const espioes = (['log', 'info', 'warn', 'error', 'debug'] as const).map((m) => vi.spyOn(console, m).mockImplementation(() => undefined));
    api({ 'POST /api/v1/auth/login': () => json(login) });
    render(<Entrada apiUrl="" aviso={null} online aoEntrar={vi.fn()} />);
    preencher();
    fireEvent.click(screen.getByRole('button', { name: 'Entrar' }));
    await waitFor(() => expect(screen.getByLabelText('Senha')).toBeTruthy());
    const saida = JSON.stringify(espioes.flatMap((e) => e.mock.calls));
    expect(saida).not.toContain('senha-de-teste');
    expect(saida).not.toContain(login.token);
    espioes.forEach((e) => e.mockRestore());
  });
});

describe('App: sessão nos canais Web/PWA', () => {
  const saude = () => json({ status: 'UP', banco: 'UP' });

  async function entrarNoApp(extra: Record<string, () => Response> = {}) {
    const chamadas = api({
      '/api/v1/saude': saude,
      'POST /api/v1/auth/login': () => json(login),
      'POST /api/v1/auth/logout': () => new Response(null, { status: 204 }),
      // a sincronização revalida a sessão ao montar: sem esta rota o 404 vira "sem conexão" e a tela de abrir turno some no meio do teste
      'GET /api/v1/auth/sessao': () => json(sessaoApi),
      ...extra,
    });
    render(<App />);
    preencher_depois();
    return chamadas;
  }
  function preencher_depois() {
    return screen.findByLabelText('E-mail').then(() => {
      preencher();
      fireEvent.click(screen.getByRole('button', { name: 'Entrar' }));
    });
  }

  it('rotas privadas não aparecem sem sessão', async () => {
    api({ '/api/v1/saude': saude });
    render(<App />);
    expect(await screen.findByRole('button', { name: 'Entrar' })).toBeTruthy();
    expect(screen.queryByRole('navigation', { name: 'Áreas' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Sair' })).toBeNull();
  });

  it('login válido abre a área protegida com loja e perfil da API', async () => {
    await entrarNoApp({ 'GET /api/v1/lojas/l1/caixa/turnos?status=ABERTO&operadorId=u1': () => json([]) });
    expect(await screen.findByText('Ana Operadora')).toBeTruthy();
    expect(screen.getAllByText(/Loja Piloto/).length).toBeGreaterThan(0);
    expect(screen.getByRole('navigation', { name: 'Áreas' })).toBeTruthy();
  });

  it('sessão revogada em uma chamada protegida (401) volta à entrada', async () => {
    await entrarNoApp({ '/caixa/turnos?status=ABERTO&operadorId=u1': () => json({ codigo: 'NAO_AUTENTICADO', mensagem: 'x' }, 401) });
    expect(await screen.findByText(/Sua sessão expirou ou foi revogada/)).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Entrar' })).toBeTruthy();
    expect(screen.queryByText('Ana Operadora')).toBeNull();
  });

  it('401 em qualquer ação protegida (ex.: abrir turno) leva à entrada', async () => {
    await entrarNoApp({
      '/caixa/turnos?status=ABERTO&operadorId=u1': () => json([]),
      'POST /api/v1/lojas/l1/caixa/turnos': () => json({ codigo: 'NAO_AUTENTICADO', mensagem: 'x' }, 401),
    });
    fireEvent.click(await screen.findByRole('button', { name: 'Abrir turno' }, { timeout: 5000 }));
    // a ida à entrada passa por chamadas assíncronas (logout, limpeza): no CI, mais lento, o prazo padrão de 1 s não basta
    expect(await screen.findByText(/Sua sessão expirou ou foi revogada/, {}, { timeout: 5000 })).toBeTruthy();
    expect(screen.queryByText('Ana Operadora')).toBeNull();
  });

  it('ação proibida (403) mantém a sessão e mostra acesso negado', async () => {
    await entrarNoApp({ '/caixa/turnos?status=ABERTO&operadorId=u1': () => json({ codigo: 'ACESSO_NEGADO', mensagem: 'x' }, 403) });
    expect((await screen.findByText(/Acesso negado/)).textContent).toMatch(/sessão continua ativa/);
    expect(screen.getByText('Ana Operadora')).toBeTruthy();
  });

  it('sessão expirada: ao entrar de novo o mesmo operador volta à aba em que estava', async () => {
    const dois = { ...login, sessao: { ...sessaoApi, permissoes: ['PDV_OPERAR', 'CAIXA_OPERAR', 'CONTAGEM_REGISTRAR'] } };
    let expirou = true;
    let liberar!: () => void;
    const portao = new Promise<void>((r) => (liberar = r));
    vi.stubGlobal('fetch', async (url: string, init?: RequestInit) => {
      const chave = `${init?.method ?? 'GET'} ${url}`;
      if (chave.endsWith('/api/v1/saude')) return saude();
      if (chave.endsWith('POST /api/v1/auth/login')) return json(dois);
      if (chave.endsWith('POST /api/v1/auth/logout')) return new Response(null, { status: 204 });
      if (chave.endsWith('GET /api/v1/auth/sessao')) {
        await portao; // a primeira revalidação só responde depois de o operador abrir a aba Contagem
        return expirou ? json({ codigo: 'NAO_AUTENTICADO', mensagem: 'x' }, 401) : json(dois.sessao);
      }
      if (chave.includes('/caixa/turnos')) return json([]);
      return json([]);
    });
    render(<App />);
    await preencher_depois();
    fireEvent.click(await screen.findByRole('button', { name: /Contagem/ }));
    liberar();
    expect(await screen.findByText(/Sua sessão expirou ou foi revogada/)).toBeTruthy();
    expirou = false;
    preencher();
    fireEvent.click(screen.getByRole('button', { name: 'Entrar' }));
    await waitFor(() => expect(screen.getByRole('button', { name: /Contagem/ }).getAttribute('aria-pressed')).toBe('true'));
  });

  it('logout encerra no servidor, apaga o token e volta à entrada', async () => {
    const chamadas = await entrarNoApp({ '/caixa/turnos?status=ABERTO&operadorId=u1': () => json([]) });
    fireEvent.click(await screen.findByRole('button', { name: 'Sair' }));
    expect(await screen.findByText('Sessão encerrada.')).toBeTruthy();
    expect(screen.queryByText('Ana Operadora')).toBeNull();
    await waitFor(() => expect(chamadas.map((c) => c.chave)).toContain('POST /api/v1/auth/logout'));
    expect((screen.getByLabelText('Senha') as HTMLInputElement).value).toBe('');
  });

  it('trocar de loja encerra a sessão e volta à entrada com o aviso', async () => {
    await entrarNoApp({ '/caixa/turnos?status=ABERTO&operadorId=u1': () => json([]) });
    fireEvent.click(await screen.findByRole('button', { name: 'Trocar de loja' }));
    expect(await screen.findByText('Informe a loja para a nova sessão.')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Entrar' })).toBeTruthy();
    expect(screen.queryByText('Ana Operadora')).toBeNull();
  });
});
