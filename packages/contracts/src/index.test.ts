import { describe, expect, it } from 'vitest';
import { consultarSaude, consultarSessao, entrar, ErroApi, sair, temPermissao } from './index';

const resposta = (status: number, corpo: unknown) =>
  (async () => new Response(JSON.stringify(corpo), { status })) as unknown as typeof fetch;

describe('consultarSaude', () => {
  it('retorna o corpo quando a API está saudável', async () => {
    const r = await consultarSaude('http://api', resposta(200, { status: 'UP', banco: 'UP' }));
    expect(r).toEqual({ status: 'UP', banco: 'UP' });
  });

  it('aceita 503 com estado degradado', async () => {
    const r = await consultarSaude('', resposta(503, { status: 'DEGRADED', banco: 'DOWN' }));
    expect(r.banco).toBe('DOWN');
  });

  it('falha em outros erros HTTP', async () => {
    await expect(consultarSaude('', resposta(500, {}))).rejects.toThrow('500');
  });
});

describe('acesso', () => {
  const sessao = {
    usuario: { id: 'u', nome: 'Op', email: 'op@teste.local' },
    loja: { id: 'l', nome: 'Loja' },
    perfil: { id: 'p', nome: 'Operador de Caixa' },
    permissoes: ['PDV_OPERAR'],
  };

  it('entrar envia credenciais e devolve a sessão', async () => {
    let corpo = '';
    const f = (async (_url: string, init?: RequestInit) => {
      corpo = String(init?.body);
      return new Response(JSON.stringify({ token: 't', expiraEm: 'x', sessao }));
    }) as unknown as typeof fetch;
    const r = await entrar({ email: 'op@teste.local', senha: 'segredo-123' }, 'http://api', f);
    expect(r.token).toBe('t');
    expect(JSON.parse(corpo)).toEqual({ email: 'op@teste.local', senha: 'segredo-123' });
  });

  it('traduz erro da API em ErroApi com código', async () => {
    const f = resposta(403, { codigo: 'ACESSO_NEGADO', mensagem: 'Sem permissão' });
    await expect(consultarSessao('t', '', f)).rejects.toMatchObject({ status: 403, codigo: 'ACESSO_NEGADO' });
    await expect(consultarSessao('t', '', resposta(401, {}))).rejects.toBeInstanceOf(ErroApi);
  });

  it('sair e consultarSessao usam o token Bearer', async () => {
    const cabecalhos: string[] = [];
    const f = (async (_u: string, init?: RequestInit) => {
      cabecalhos.push((init?.headers as Record<string, string>).Authorization ?? '');
      return new Response(init?.method === 'POST' ? null : JSON.stringify(sessao), { status: init?.method === 'POST' ? 204 : 200 });
    }) as unknown as typeof fetch;
    await consultarSessao('abc', '', f);
    await sair('abc', '', f);
    expect(cabecalhos).toEqual(['Bearer abc', 'Bearer abc']);
  });

  it('temPermissao reflete as permissões da sessão', () => {
    expect(temPermissao(sessao as never, 'PDV_OPERAR')).toBe(true);
    expect(temPermissao(sessao as never, 'AJUSTE_APROVAR')).toBe(false);
  });
});
