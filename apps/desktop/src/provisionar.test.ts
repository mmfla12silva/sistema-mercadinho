import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { lerConfiguracao } from './api-local';
import {
  apagarSenhaInicial, explicarFalha, gravarConfiguracao, precisaConfigurar, provisionar, validarPedido,
  type ComandoPsql, type PedidoConfiguracao,
} from './provisionar';

const pedido: PedidoConfiguracao = {
  porta: 5432, senhaPostgres: 'admin-do-banco', senhaBanco: '', loja: 'Mercado Teste', nome: 'Ana',
  email: 'ana@mercadinho.test', senha: 'senha-inicial-123',
};

/** PostgreSQL de mentira: guarda quais papéis e bancos existem e responde ao que o assistente pergunta. */
function postgres({ papel = false, banco = false, versao = '160004', senhaDoPapel = '' } = {}) {
  const comandos: ComandoPsql[] = [];
  const executar = async (c: ComandoPsql) => {
    comandos.push(c);
    const senhaCerta = c.usuario === 'postgres' ? pedido.senhaPostgres : senhaDoPapel;
    if (c.senha !== senhaCerta) return { codigo: 2, saida: '', erro: 'FATAL: password authentication failed' };
    let saida = '';
    if (c.sql.includes('server_version_num')) saida = versao;
    else if (c.sql.includes('from pg_roles')) saida = papel ? '1' : '';
    else if (c.sql.includes('from pg_database')) saida = banco ? '1' : '';
    else if (c.sql.startsWith('create role')) {
      papel = true;
      senhaDoPapel = /password '([^']+)'/.exec(c.sql)![1]!;
    } else if (c.sql.startsWith('create database')) banco = true;
    return { codigo: 0, saida, erro: '' };
  };
  return { comandos, executar };
}

describe('provisionar', () => {
  it('cria usuário e banco, com senha gerada que nunca vai para os argumentos do administrador', async () => {
    const pg = postgres();
    const { senhaBanco } = await provisionar(pedido, pg.executar);
    expect(senhaBanco).toMatch(/^[a-f0-9]{48}$/);
    const sqls = pg.comandos.map((c) => c.sql);
    expect(sqls.some((s) => s.startsWith('create role mercadinho login'))).toBe(true);
    expect(sqls).toContain('create database mercadinho owner mercadinho');
    expect(pg.comandos.at(-1)).toMatchObject({ usuario: 'mercadinho', banco: 'mercadinho', senha: senhaBanco });
  });

  it('usuário que já existe não tem a senha trocada: pede a atual', async () => {
    const pg = postgres({ papel: true, banco: true, senhaDoPapel: 'antiga' });
    await expect(provisionar(pedido, pg.executar)).rejects.toThrow('já existe');
    expect(pg.comandos.every((c) => !/^(create|alter|drop)/.test(c.sql))).toBe(true);
    await expect(provisionar({ ...pedido, senhaBanco: 'errada' }, pg.executar)).rejects.toThrow('senha do usuário mercadinho');
    await expect(provisionar({ ...pedido, senhaBanco: 'antiga' }, pg.executar)).resolves.toEqual({ senhaBanco: 'antiga' });
  });

  it('distingue senha errada, serviço parado e versão antiga', async () => {
    await expect(provisionar({ ...pedido, senhaPostgres: 'x' }, postgres().executar)).rejects.toThrow('administrador');
    const parado = async () => ({ codigo: 2, saida: '', erro: 'connection to server failed: Connection refused' });
    await expect(provisionar(pedido, parado)).rejects.toThrow('não está respondendo na porta 5432');
    await expect(provisionar(pedido, postgres({ versao: '150000' }).executar)).rejects.toThrow('16 ou superior');
  });
});

describe('provisionar interrompido', () => {
  it('desfaz o que acabou de criar, para a próxima tentativa não ficar presa num usuário de senha desconhecida', async () => {
    const pg = postgres();
    const falhaNoBanco: typeof pg.executar = async (c) =>
      c.sql.startsWith('create database') ? { codigo: 1, saida: '', erro: 'ERROR: sem espaço' } : pg.executar(c);
    await expect(provisionar(pedido, falhaNoBanco)).rejects.toThrow('sem espaço');
    expect(pg.comandos.at(-1)!.sql).toBe('drop role mercadinho');
  });
});

describe('validarPedido', () => {
  it('aceita o pedido completo e apara os textos', () => {
    expect(validarPedido({ ...pedido, loja: '  Mercado Teste  ' })).toEqual(pedido);
  });

  it.each([
    [{ porta: 0 }, 'porta'], [{ senhaPostgres: '' }, 'administrador do PostgreSQL'], [{ loja: ' ' }, 'nome da loja'],
    [{ nome: '' }, 'seu nome'], [{ email: 'sem-arroba' }, 'e-mail'], [{ senha: 'curta' }, '10 a 72'],
  ])('recusa %o', (parte, trecho) => {
    expect(() => validarPedido({ ...pedido, ...parte })).toThrow(trecho);
  });
});

describe('configuração gravada', () => {
  let pasta = '';
  beforeEach(() => (pasta = mkdtempSync(join(tmpdir(), 'merc-prov-'))));
  afterEach(() => rmSync(pasta, { recursive: true, force: true }));
  const arquivo = () => join(pasta, 'api-local.json');

  it('pede configuração só quando não há arquivo ou a senha do banco está vazia', () => {
    expect(precisaConfigurar(pasta)).toBe(true);
    writeFileSync(arquivo(), '{"DB_PASSWORD":""}');
    expect(precisaConfigurar(pasta)).toBe(true);
    writeFileSync(arquivo(), '{"DB_PASSWORD":"x"}');
    expect(precisaConfigurar(pasta)).toBe(false);
    writeFileSync(arquivo(), '{ quebrado');
    expect(precisaConfigurar(pasta)).toBe(false);
  });

  it('grava uma configuração que a API aceita e nunca guarda a senha do administrador do banco', () => {
    gravarConfiguracao(pasta, pedido, 'abc123');
    expect(lerConfiguracao(pasta)).toMatchObject({
      DB_URL: 'jdbc:postgresql://127.0.0.1:5432/mercadinho', DB_PASSWORD: 'abc123', BOOTSTRAP_LOJA_NOME: 'Mercado Teste',
    });
    expect(readFileSync(arquivo(), 'utf8')).not.toContain('admin-do-banco');
  });

  it('apaga a senha inicial depois do uso e mantém o resto', () => {
    gravarConfiguracao(pasta, pedido, 'abc123');
    apagarSenhaInicial(pasta);
    const salvo = JSON.parse(readFileSync(arquivo(), 'utf8'));
    expect(salvo.BOOTSTRAP_ADMIN_SENHA).toBeUndefined();
    expect(salvo.DB_PASSWORD).toBe('abc123');
  });
});

describe('explicarFalha', () => {
  it.each([
    ['FATAL: password authentication failed for user "mercadinho"', 'recusou a senha'],
    ['FATAL: autenticação do tipo senha falhou para o usuário "mercadinho"', 'recusou a senha'],
    ['Connection to 127.0.0.1:5432 refused', 'não está respondendo'],
    ['FATAL: database "mercadinho" does not exist', 'não existe'],
    ['org.flywaydb.core.api.exception.FlywayValidateException: Validate failed', 'atualizar o banco'],
  ])('%s', (log, trecho) => {
    expect(explicarFalha(log)).toContain(trecho);
  });

  it('sem pista conhecida, não inventa a causa', () => {
    expect(explicarFalha('outra coisa')).toBeNull();
  });
});
