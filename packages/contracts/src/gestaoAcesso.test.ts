import { describe, expect, it, vi } from 'vitest';
import { clienteGestaoAcesso, ErroApi } from './index';

const resposta = (corpo: unknown, status = 200) => new Response(corpo === undefined ? null : JSON.stringify(corpo), { status });

describe('clienteGestaoAcesso', () => {
  it('envia o token, a loja e os corpos nas rotas de usuários e perfis', async () => {
    const f = vi.fn(async () => resposta({ id: 'u1' }));
    const c = clienteGestaoAcesso('l 1', 'tok', 'http://api', f as unknown as typeof fetch);
    await c.usuarios();
    await c.vincular({ email: 'a@b.com', senhaInicial: '1234567890', perfilId: 'p1' });
    await c.alterarPerfil('u1', 'p2');
    await c.criarPerfil({ nome: 'Fiscal', permissoes: ['PDV_OPERAR'] });
    await c.atualizarPerfil('p3', { nome: 'Fiscal', permissoes: [] });
    const chamadas = f.mock.calls as unknown as [string, RequestInit][];
    expect(chamadas.map(([u, i]) => `${i.method} ${u}`)).toEqual([
      'GET http://api/api/v1/lojas/l%201/usuarios',
      'POST http://api/api/v1/lojas/l%201/usuarios',
      'PUT http://api/api/v1/lojas/l%201/usuarios/u1/perfil',
      'POST http://api/api/v1/lojas/l%201/perfis',
      'PUT http://api/api/v1/lojas/l%201/perfis/p3',
    ]);
    expect((chamadas[0]![1].headers as Record<string, string>).Authorization).toBe('Bearer tok');
    expect(JSON.parse(chamadas[1]![1].body as string)).toEqual({ email: 'a@b.com', senhaInicial: '1234567890', perfilId: 'p1' });
    expect(JSON.parse(chamadas[2]![1].body as string)).toEqual({ perfilId: 'p2' });
  });

  it('auditoria envia só os filtros informados, codificados, com o token', async () => {
    const f = vi.fn(async () => resposta([]));
    const c = clienteGestaoAcesso('l1', 'tok', '', f as unknown as typeof fetch);
    await c.auditoria();
    await c.auditoria({ modulo: 'PERFIL', acao: '', de: '2026-12-01T00:00:00Z', operadorId: 'u 1', limite: 100 });
    const chamadas = f.mock.calls as unknown as [string, RequestInit][];
    expect(chamadas[0]![0]).toBe('/api/v1/lojas/l1/auditoria');
    expect(chamadas[1]![0]).toBe('/api/v1/lojas/l1/auditoria?modulo=PERFIL&de=2026-12-01T00%3A00%3A00Z&operadorId=u+1&limite=100');
    expect((chamadas[1]![1].headers as Record<string, string>).Authorization).toBe('Bearer tok');
  });

  it('revogar aceita 204 sem corpo e repassa o erro da API', async () => {
    const ok = clienteGestaoAcesso('l1', 't', '', (async () => resposta(undefined, 204)) as unknown as typeof fetch);
    await expect(ok.revogar('u1')).resolves.toBeUndefined();
    const ruim = clienteGestaoAcesso('l1', 't', '', (async () => resposta({ codigo: 'ULTIMO_ADMINISTRADOR', mensagem: 'A loja precisa de um administrador.' }, 409)) as unknown as typeof fetch);
    const erro = await ruim.revogar('u1').catch((e: unknown) => e);
    expect(erro).toBeInstanceOf(ErroApi);
    expect((erro as ErroApi).codigo).toBe('ULTIMO_ADMINISTRADOR');
  });
});
