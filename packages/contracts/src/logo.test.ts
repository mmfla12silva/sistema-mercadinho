import { describe, expect, it, vi } from 'vitest';
import {
  avaliarArquivoLogo,
  chaveLogoLocal,
  clienteLogo,
  interpretarLogoLocal,
  LOGO_TAMANHO_MAXIMO,
  serializarLogoLocal,
  urlDoLogo,
} from './index';

const PNG_B64 = 'iVBORw0KGgo=';

describe('avaliarArquivoLogo', () => {
  it('aceita PNG e SVG dentro do limite', () => {
    expect(avaliarArquivoLogo({ tipo: 'image/png', tamanho: 1000 })).toEqual({ valido: true });
    expect(avaliarArquivoLogo({ tipo: 'image/svg+xml', tamanho: LOGO_TAMANHO_MAXIMO })).toEqual({ valido: true });
  });
  it('recusa outro tipo, arquivo vazio e arquivo acima de 512 KB, com o motivo', () => {
    expect(avaliarArquivoLogo({ tipo: 'image/jpeg', tamanho: 10 })).toMatchObject({ valido: false, motivo: expect.stringContaining('PNG ou SVG') });
    expect(avaliarArquivoLogo({ tipo: 'image/png', tamanho: 0 })).toMatchObject({ valido: false });
    expect(avaliarArquivoLogo({ tipo: 'image/png', tamanho: LOGO_TAMANHO_MAXIMO + 1 })).toMatchObject({ valido: false, motivo: expect.stringContaining('512 KB') });
  });
});

describe('urlDoLogo', () => {
  it('monta um endereço data: só com tipo e base64 válidos', () => {
    expect(urlDoLogo({ tipo: 'image/png', dados: PNG_B64 })).toBe(`data:image/png;base64,${PNG_B64}`);
    expect(urlDoLogo({ tipo: null, dados: null })).toBeNull();
    expect(urlDoLogo({ tipo: 'image/png', dados: 'x" onerror="alert(1)' })).toBeNull();
    expect(urlDoLogo({ tipo: 'text/html' as never, dados: PNG_B64 })).toBeNull();
    expect(urlDoLogo(null)).toBeNull();
  });
});

describe('cópia local do logotipo', () => {
  it('guarda e lê de volta o logotipo da mesma loja', () => {
    const bruto = serializarLogoLocal('l1', { versao: 2, tipo: 'image/png', dados: PNG_B64 });
    expect(interpretarLogoLocal(bruto, 'l1')).toEqual({ versao: 2, tipo: 'image/png', dados: PNG_B64 });
  });
  it('guarda também "marca padrão" (sem arquivo) para valer sem rede', () => {
    const bruto = serializarLogoLocal('l1', { versao: 3, tipo: null, dados: null });
    expect(interpretarLogoLocal(bruto, 'l1')).toEqual({ versao: 3, tipo: null, dados: null });
  });
  it('descarta cópia de outra loja, corrompida, de tipo inválido ou com base64 inválido', () => {
    const bruto = serializarLogoLocal('l1', { versao: 2, tipo: 'image/png', dados: PNG_B64 });
    expect(interpretarLogoLocal(bruto, 'l2')).toBeNull();
    expect(interpretarLogoLocal('{', 'l1')).toBeNull();
    expect(interpretarLogoLocal(null, 'l1')).toBeNull();
    expect(interpretarLogoLocal(JSON.stringify({ lojaId: 'l1', versao: 1, tipo: 'text/html', dados: PNG_B64 }), 'l1')).toBeNull();
    expect(interpretarLogoLocal(JSON.stringify({ lojaId: 'l1', versao: 1, tipo: 'image/png', dados: '<script>' }), 'l1')).toBeNull();
    expect(interpretarLogoLocal(JSON.stringify({ lojaId: 'l1', versao: 1, tipo: 'image/png', dados: null }), 'l1')).toBeNull();
  });
  it('a chave leva a loja e não o usuário', () => {
    expect(chaveLogoLocal('l 1')).toBe('mercadinho:logo:v1:l%201');
  });
});

describe('clienteLogo', () => {
  const resposta = (o: unknown, status = 200) => new Response(JSON.stringify(o), { status, headers: { 'content-type': 'application/json' } });
  it('consulta, grava e restaura com a versão lida e o token', async () => {
    const f = vi.fn().mockImplementation(async () => resposta({ versao: 1, tipo: 'image/png', dados: PNG_B64, personalizado: true, atualizadoEm: null }));
    const c = clienteLogo('l1', 'tok', 'http://api', f);
    await c.obter();
    await c.salvar(0, 'image/png', PNG_B64);
    await c.restaurarPadrao(1);
    expect(f.mock.calls[0]).toEqual(['http://api/api/v1/lojas/l1/logo', { headers: { Authorization: 'Bearer tok' } }]);
    expect(f.mock.calls[1]![1]).toMatchObject({ method: 'PUT', body: JSON.stringify({ versao: 0, tipo: 'image/png', dados: PNG_B64 }) });
    expect(f.mock.calls[2]![0]).toBe('http://api/api/v1/lojas/l1/logo?versao=1');
    expect(f.mock.calls[2]![1]).toMatchObject({ method: 'DELETE' });
  });
  it('mostra o motivo da API quando recusa', async () => {
    const f = vi.fn().mockResolvedValue(resposta({ codigo: 'LOGO_SVG_INSEGURO', mensagem: 'SVG com script.' }, 400));
    await expect(clienteLogo('l1', 'tok', '', f).salvar(0, 'image/svg+xml', 'AAAA')).rejects.toMatchObject({ status: 400, codigo: 'LOGO_SVG_INSEGURO' });
  });
});
