import { chaveLogoLocal, CHAVE_ULTIMA_LOJA, serializarLogoLocal } from '@mercadinho/contracts';
import { act, renderHook, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { armazenamentoMemoria } from '../offline/armazenamento';
import { useLogo } from './useLogo';

const PNG_B64 = 'iVBORw0KGgo=';
const resposta = (o: unknown, status = 200) => new Response(JSON.stringify(o), { status, headers: { 'content-type': 'application/json' } });
const opcoes = (arm: ReturnType<typeof armazenamentoMemoria>, extra: Partial<Parameters<typeof useLogo>[0]> = {}) => ({ arm, lojaId: 'l1', token: 'tok', apiUrl: 'http://api', online: true, ...extra });

describe('useLogo', () => {
  it('sem cópia e sem rede, usa a marca padrão', async () => {
    const arm = armazenamentoMemoria();
    const { result } = renderHook(() => useLogo(opcoes(arm, { online: false })));
    await waitFor(() => expect(result.current.vigente.origem).toBe('padrao'));
    expect(result.current.url).toBeNull();
  });

  it('pinta com a cópia do aparelho e, com rede, troca pela versão da API guardando a nova cópia', async () => {
    const arm = armazenamentoMemoria({ [chaveLogoLocal('l1')]: serializarLogoLocal('l1', { versao: 1, tipo: 'image/png', dados: PNG_B64 }) });
    const f = vi.fn(async () => resposta({ versao: 2, tipo: 'image/svg+xml', dados: 'PHN2Zy8+', personalizado: true, atualizadoEm: null }));
    vi.stubGlobal('fetch', f);
    const { result } = renderHook(() => useLogo(opcoes(arm)));
    await waitFor(() => expect(result.current.vigente.origem).toBe('api'));
    expect(result.current.vigente.versao).toBe(2);
    expect(result.current.url).toBe('data:image/svg+xml;base64,PHN2Zy8+');
    expect(arm.dados.get(chaveLogoLocal('l1'))).toContain('"versao":2');
    vi.unstubAllGlobals();
  });

  it('com a API fora do ar mantém a cópia do aparelho (última versão válida)', async () => {
    const arm = armazenamentoMemoria({ [chaveLogoLocal('l1')]: serializarLogoLocal('l1', { versao: 1, tipo: 'image/png', dados: PNG_B64 }) });
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new TypeError('Failed to fetch')));
    const { result } = renderHook(() => useLogo(opcoes(arm)));
    await waitFor(() => expect(result.current.vigente.origem).toBe('local'));
    await new Promise((r) => setTimeout(r, 20));
    expect(result.current.url).toBe(`data:image/png;base64,${PNG_B64}`);
    vi.unstubAllGlobals();
  });

  it('resposta inválida da API não troca a cópia boa', async () => {
    const arm = armazenamentoMemoria({ [chaveLogoLocal('l1')]: serializarLogoLocal('l1', { versao: 1, tipo: 'image/png', dados: PNG_B64 }) });
    vi.stubGlobal('fetch', vi.fn(async () => resposta({ versao: 5, tipo: 'text/html', dados: '<script>', personalizado: true, atualizadoEm: null })));
    const { result } = renderHook(() => useLogo(opcoes(arm)));
    await waitFor(() => expect(result.current.vigente.origem).toBe('local'));
    await new Promise((r) => setTimeout(r, 20));
    expect(result.current.vigente.versao).toBe(1);
    expect(arm.dados.get(chaveLogoLocal('l1'))).toContain('"versao":1');
    vi.unstubAllGlobals();
  });

  it('na tela de entrada (sem loja) usa o logotipo da última loja do aparelho', async () => {
    const arm = armazenamentoMemoria({
      [CHAVE_ULTIMA_LOJA]: 'l1',
      [chaveLogoLocal('l1')]: serializarLogoLocal('l1', { versao: 1, tipo: 'image/png', dados: PNG_B64 }),
    });
    const { result } = renderHook(() => useLogo(opcoes(arm, { lojaId: null, token: null })));
    await waitFor(() => expect(result.current.vigente.origem).toBe('local'));
  });

  it('grava com a versão lida e restaura a marca padrão guardando a cópia', async () => {
    const arm = armazenamentoMemoria();
    const chamadas: string[] = [];
    vi.stubGlobal('fetch', vi.fn(async (url: string, init?: RequestInit) => {
      chamadas.push(`${init?.method ?? 'GET'} ${url}`);
      if (init?.method === 'PUT') return resposta({ versao: 1, tipo: 'image/png', dados: PNG_B64, personalizado: true, atualizadoEm: null });
      if (init?.method === 'DELETE') return resposta({ versao: 2, tipo: null, dados: null, personalizado: false, atualizadoEm: null });
      return resposta({ versao: 0, tipo: null, dados: null, personalizado: false, atualizadoEm: null });
    }));
    const { result } = renderHook(() => useLogo(opcoes(arm)));
    await waitFor(() => expect(result.current.vigente.origem).toBe('api'));
    await act(async () => void (await result.current.salvar('image/png', PNG_B64)));
    expect(result.current.url).toBe(`data:image/png;base64,${PNG_B64}`);
    await act(async () => void (await result.current.restaurarPadrao()));
    expect(result.current.url).toBeNull();
    expect(chamadas).toContain('DELETE http://api/api/v1/lojas/l1/logo?versao=1');
    expect(arm.dados.get(chaveLogoLocal('l1'))).toContain('"versao":2');
    vi.unstubAllGlobals();
  });
});
