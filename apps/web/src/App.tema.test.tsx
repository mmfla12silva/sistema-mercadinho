import { chaveTemaLocal, CHAVE_ULTIMA_LOJA, serializarTemaLocal } from '@mercadinho/contracts';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { App } from './App';

const guardada = { token: 'abcDEF123_-abcDEF123_-abcDEF123_-abcDEF123_-', expiraEm: '2030-01-01T00:00:00Z' };
const sessao = (permissoes: string[]) => ({
  usuario: { id: 'u1', nome: 'Ana Operadora', email: 'ana@loja.test' },
  loja: { id: 'l1', nome: 'Loja Piloto' },
  perfil: { id: 'p1', nome: 'Perfil' },
  permissoes,
});
const primaria = () => document.documentElement.style.getPropertyValue('--cor-primaria');

let dados: Map<string, string>;
function aparelho(guardadaNaPonte: boolean, permissoes: string[] = ['CONTAGEM_REGISTRAR']) {
  dados = new Map();
  vi.stubGlobal('localStorage', {
    getItem: (k: string) => dados.get(k) ?? null,
    setItem: (k: string, v: string) => void dados.set(k, v),
    removeItem: (k: string) => void dados.delete(k),
  });
  const ponte = {
    consultarSaude: async () => ({ status: 'UP', banco: 'UP' }),
    sessao: {
      ler: vi.fn(async () => (guardadaNaPonte ? { ...guardada, sessao: sessao(permissoes) } : null)),
      guardar: vi.fn(async () => true),
      limpar: vi.fn(async () => undefined),
    },
  };
  vi.stubGlobal('mercadinho', ponte);
  Object.defineProperty(window, 'mercadinho', { value: ponte, configurable: true });
}

function rede(tema: () => Response, permissoes: string[] = ['CONTAGEM_REGISTRAR']) {
  vi.stubGlobal('fetch', async (url: string, init?: RequestInit) => {
    const u = `${init?.method ?? 'GET'} ${url}`;
    if (u.endsWith('/api/v1/saude')) return new Response('{"status":"UP","banco":"UP"}');
    if (u.endsWith('GET /api/v1/auth/sessao')) return new Response(JSON.stringify(sessao(permissoes)));
    if (u.endsWith('GET /api/v1/lojas/l1/tema')) return tema();
    return new Response('{}', { status: 404 });
  });
}

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  Reflect.deleteProperty(window, 'mercadinho');
  document.documentElement.removeAttribute('style');
});

describe('Tema da loja no aplicativo', () => {
  it('carrega o tema salvo da API, guarda a cópia e mostra o rodapé de conexão', async () => {
    aparelho(true);
    rede(() => new Response(JSON.stringify({ versao: 2, corPrimaria: '#1D4ED8', personalizado: true, atualizadoEm: null })));
    render(<App />);
    await screen.findByText('Ana Operadora');
    await waitFor(() => expect(primaria()).toBe('#1D4ED8'));
    await waitFor(() => expect(dados.get(chaveTemaLocal('l1'))).toContain('#1D4ED8'));
    expect(dados.get(CHAVE_ULTIMA_LOJA)).toBe('l1');
    expect(screen.getByTestId('status-conexao').textContent).toMatch(/Conectado/);
  });

  it('sem rede usa a última versão válida guardada no aparelho', async () => {
    aparelho(true);
    dados.set(chaveTemaLocal('l1'), serializarTemaLocal('l1', { versao: 5, corPrimaria: '#7C2D12' }));
    vi.stubGlobal('fetch', async () => {
      throw new TypeError('rede');
    });
    render(<App />);
    await screen.findByText('Ana Operadora');
    await waitFor(() => expect(primaria()).toBe('#7C2D12'));
    // o estado "sem conexão" só aparece quando a sonda da API falha (assíncrona): espera em vez de supor
    await waitFor(() => expect(screen.getByTestId('status-conexao').textContent).toMatch(/Sem conexão/));
  });

  it('sem rede e sem cópia volta ao padrão verde petróleo', async () => {
    aparelho(true);
    vi.stubGlobal('fetch', async () => {
      throw new TypeError('rede');
    });
    render(<App />);
    await screen.findByText('Ana Operadora');
    await waitFor(() => expect(primaria()).toBe('#0F766E'));
  });

  it('cópia sem contraste é ignorada e a API inválida não a substitui', async () => {
    aparelho(true);
    dados.set(chaveTemaLocal('l1'), serializarTemaLocal('l1', { versao: 5, corPrimaria: '#FACC15' }));
    rede(() => new Response(JSON.stringify({ versao: 6, corPrimaria: '#FACC15', personalizado: true, atualizadoEm: null })));
    render(<App />);
    await screen.findByText('Ana Operadora');
    await waitFor(() => expect(primaria()).toBe('#0F766E'));
  });

  it('a tela de entrada já usa o tema da última loja do aparelho', async () => {
    aparelho(false);
    dados.set(CHAVE_ULTIMA_LOJA, 'l1');
    dados.set(chaveTemaLocal('l1'), serializarTemaLocal('l1', { versao: 1, corPrimaria: '#1D4ED8' }));
    rede(() => new Response('{}', { status: 404 }));
    render(<App />);
    await screen.findByLabelText('E-mail');
    await waitFor(() => expect(primaria()).toBe('#1D4ED8'));
  });

  it('a aba Aparência só aparece para quem tem LOJA_CONFIGURAR', async () => {
    aparelho(true, ['CONTAGEM_REGISTRAR']);
    rede(() => new Response(JSON.stringify({ versao: 0, corPrimaria: '#0F766E', personalizado: false, atualizadoEm: null })));
    render(<App />);
    await screen.findByText('Ana Operadora');
    expect(screen.queryByRole('button', { name: /Aparência/ })).toBeNull();
    cleanup();

    aparelho(true, ['CONTAGEM_REGISTRAR', 'LOJA_CONFIGURAR']);
    rede(() => new Response(JSON.stringify({ versao: 0, corPrimaria: '#0F766E', personalizado: false, atualizadoEm: null })), ['CONTAGEM_REGISTRAR', 'LOJA_CONFIGURAR']);
    render(<App />);
    fireEvent.click(await screen.findByRole('button', { name: /Aparência/ }));
    expect(await screen.findByRole('heading', { name: /Configurações · Aparência/ })).toBeTruthy();
  });
});
