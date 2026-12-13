import type { SessaoResposta } from '@mercadinho/contracts';
import { describe, expect, it, vi } from 'vitest';
import { armazenamentoMemoria } from './armazenamento';
import { classificarFalhaDeAcesso } from '@mercadinho/contracts';
import { encerrarSessao, fazerLogin, restaurarSessao } from './sessao';

const sessao: SessaoResposta = {
  usuario: { id: 'u1', nome: 'Ana', email: 'ana@x.test' },
  loja: { id: 'l1', nome: 'Loja' },
  perfil: { id: 'p', nome: 'Estoquista' },
  permissoes: ['CONTAGEM_REGISTRAR'],
};
const json = (status: number, corpo: unknown) => new Response(JSON.stringify(corpo), { status });
const futuro = new Date(Date.now() + 3600_000).toISOString();

describe('sessão do app', () => {
  it('login grava a sessão; restaurar revalida e atualiza permissões', async () => {
    const seguro = armazenamentoMemoria();
    const f = vi.fn().mockResolvedValueOnce(json(200, { token: 't', expiraEm: futuro, sessao }));
    await fazerLogin({ email: 'ana@x.test', senha: 'segredo-teste' }, 'http://api', seguro, f);
    const f2 = vi.fn().mockResolvedValue(json(200, { ...sessao, permissoes: ['CONTAGEM_REGISTRAR', 'ESTOQUE_MOVIMENTAR'] }));
    const r = await restaurarSessao('http://api', seguro, f2);
    expect(r.situacao).toBe('ativa');
    if (r.situacao === 'ativa') expect(r.sessao.sessao.permissoes).toContain('ESTOQUE_MOVIMENTAR');
  });

  it('credencial inválida não grava nada', async () => {
    const seguro = armazenamentoMemoria();
    const f = vi.fn().mockResolvedValue(json(401, { codigo: 'CREDENCIAIS_INVALIDAS', mensagem: 'E-mail ou senha inválidos' }));
    await expect(fazerLogin({ email: 'a', senha: 'b' }, '', seguro, f)).rejects.toMatchObject({ codigo: 'CREDENCIAIS_INVALIDAS' });
    expect(seguro.dados.size).toBe(0);
  });

  it('sem rede mantém a sessão já verificada; 401 e vencimento exigem novo login', async () => {
    const seguro = armazenamentoMemoria();
    await fazerLogin({ email: 'a', senha: 'b' }, '', seguro, vi.fn().mockResolvedValue(json(200, { token: 't', expiraEm: futuro, sessao })));
    expect((await restaurarSessao('', seguro, vi.fn().mockRejectedValue(new TypeError('offline')))).situacao).toBe('offline');
    expect((await restaurarSessao('', seguro, vi.fn().mockResolvedValue(json(401, { codigo: 'NAO_AUTENTICADO', mensagem: 'x' })))).situacao).toBe('expirada');
    expect(seguro.dados.size).toBe(0);
    expect((await restaurarSessao('', seguro)).situacao).toBe('sem-sessao');
  });

  it('logout apaga o token mesmo sem rede', async () => {
    const seguro = armazenamentoMemoria();
    const local = await fazerLogin({ email: 'a', senha: 'b' }, '', seguro, vi.fn().mockResolvedValue(json(200, { token: 't', expiraEm: futuro, sessao })));
    await encerrarSessao(local, '', seguro, vi.fn().mockRejectedValue(new TypeError('offline')));
    expect(seguro.dados.size).toBe(0);
  });
});

describe('privacidade do aparelho', () => {
  const outra: SessaoResposta = { ...sessao, usuario: { id: 'u2', nome: 'Beto', email: 'beto@x.test' } };

  it('logout apaga o catálogo do usuário e mantém só a fila com pendências', async () => {
    const seguro = armazenamentoMemoria();
    const local = armazenamentoMemoria({
      'mercadinho:v1:l1:u1:catalogo': '{"produtos":[]}',
      'mercadinho:v1:l1:u1:fila': JSON.stringify({ operacoes: [{ estado: 'PENDENTE' }] }),
    });
    const l = await fazerLogin({ email: 'a', senha: 'b' }, '', seguro, vi.fn().mockResolvedValue(json(200, { token: 't', expiraEm: futuro, sessao })));
    await encerrarSessao(l, '', seguro, vi.fn().mockRejectedValue(new TypeError('offline')), local);
    expect([...local.dados.keys()]).toEqual(['mercadinho:v1:l1:u1:fila']);
  });

  it('o login de outro usuário apaga o que ficou do anterior, sem tocar nas pendências dele nem em quem entrou', async () => {
    const seguro = armazenamentoMemoria();
    const local = armazenamentoMemoria({
      'mercadinho:v1:l1:u1:catalogo': '{"produtos":[]}',
      'mercadinho:v1:l1:u1:fila': JSON.stringify({ operacoes: [{ estado: 'REJEITADA' }] }),
      'mercadinho:v1:l1:u2:catalogo': '{"produtos":[]}',
    });
    await fazerLogin({ email: 'b', senha: 'b' }, '', seguro, vi.fn().mockResolvedValue(json(200, { token: 't2', expiraEm: futuro, sessao: outra })), local);
    expect([...local.dados.keys()].sort()).toEqual(['mercadinho:v1:l1:u1:fila', 'mercadinho:v1:l1:u2:catalogo']);
  });

  it('mais de uma loja: a API pede a loja e o login repetido com ela guarda a sessão', async () => {
    const seguro = armazenamentoMemoria();
    const f = vi
      .fn()
      .mockResolvedValueOnce(json(400, { codigo: 'LOJA_OBRIGATORIA', mensagem: 'Informe a loja para entrar.' }))
      .mockResolvedValueOnce(json(200, { token: 't', expiraEm: futuro, sessao }));
    const erro = await fazerLogin({ email: 'ana@x.test', senha: 'segredo-teste' }, '', seguro, f).catch((e: unknown) => e);
    expect(classificarFalhaDeAcesso(erro, { noLogin: true }).tipo).toBe('loja-obrigatoria');
    expect(seguro.dados.size).toBe(0);
    await fazerLogin({ email: 'ana@x.test', senha: 'segredo-teste', lojaId: 'l1' }, '', seguro, f);
    expect(JSON.parse(String(f.mock.calls[1]![1].body)).lojaId).toBe('l1');
    expect(seguro.dados.size).toBe(1);
  });

  it('sem rede no primeiro login: nada é gravado e a falha é de API indisponível', async () => {
    const seguro = armazenamentoMemoria();
    const f = vi.fn().mockRejectedValue(new TypeError('Network request failed'));
    const erro = await fazerLogin({ email: 'a@x.test', senha: 'segredo-teste' }, '', seguro, f).catch((e: unknown) => e);
    expect(classificarFalhaDeAcesso(erro, { noLogin: true })).toMatchObject({ tipo: 'api-indisponivel', podeTentarDeNovo: true });
    expect(seguro.dados.size).toBe(0);
  });
});
