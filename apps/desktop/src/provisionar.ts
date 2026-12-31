/**
 * Primeira execução do terminal (MERC-REV-018): cria o usuário e o banco no PostgreSQL local e grava o
 * api-local.json, sem o lojista editar arquivo. A senha do administrador do PostgreSQL só existe durante a
 * configuração. Nada que já exista é apagado nem tem a senha trocada.
 */
import { randomBytes } from 'node:crypto';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

export interface PedidoConfiguracao {
  porta: number;
  senhaPostgres: string;
  /** Só quando o usuário `mercadinho` já existe no PostgreSQL. */
  senhaBanco: string;
  loja: string;
  nome: string;
  email: string;
  senha: string;
}

export interface ComandoPsql {
  porta: number;
  usuario: string;
  senha: string;
  banco: string;
  sql: string;
}

export type ExecutarPsql = (comando: ComandoPsql) => Promise<{ codigo: number; saida: string; erro: string }>;

const caminho = (pasta: string) => join(pasta, 'api-local.json');

export function validarPedido(dados: unknown): PedidoConfiguracao {
  const d = (dados ?? {}) as Record<string, unknown>;
  const texto = (chave: string) => (typeof d[chave] === 'string' ? (d[chave] as string) : '');
  const pedido = {
    porta: Number(d.porta),
    senhaPostgres: texto('senhaPostgres'),
    senhaBanco: texto('senhaBanco'),
    loja: texto('loja').trim(),
    nome: texto('nome').trim(),
    email: texto('email').trim(),
    senha: texto('senha'),
  };
  if (!Number.isInteger(pedido.porta) || pedido.porta < 1 || pedido.porta > 65535) throw new Error('Informe a porta do PostgreSQL (o padrão é 5432).');
  if (!pedido.senhaPostgres) throw new Error('Informe a senha do administrador do PostgreSQL, escolhida ao instalar o banco.');
  if (!pedido.loja || pedido.loja.length > 120) throw new Error('Informe o nome da loja (até 120 caracteres).');
  if (!pedido.nome || pedido.nome.length > 120) throw new Error('Informe o seu nome.');
  if (!/^[^\s@]+@[^\s@]+$/.test(pedido.email)) throw new Error('Informe um e-mail para entrar no sistema.');
  if (pedido.senha.length < 10 || pedido.senha.length > 72) throw new Error('A senha de entrada deve ter de 10 a 72 caracteres.');
  return pedido;
}

export async function provisionar(pedido: PedidoConfiguracao, executar: ExecutarPsql): Promise<{ senhaBanco: string }> {
  async function consultar(usuario: string, senha: string, banco: string, sql: string, recusada: string): Promise<string> {
    const r = await executar({ porta: pedido.porta, usuario, senha, banco, sql });
    if (r.codigo === 0) return r.saida.trim();
    if (/password authentication|autentica/i.test(r.erro)) throw new Error(recusada);
    if (/refused|recusa|could not connect|10061/i.test(r.erro)) {
      throw new Error(`O PostgreSQL não está respondendo na porta ${pedido.porta}. Confira se o serviço está iniciado e a porta.`);
    }
    throw new Error(`O PostgreSQL devolveu um erro: ${r.erro.trim().split('\n')[0]}`);
  }
  const admin = (sql: string) => consultar('postgres', pedido.senhaPostgres, 'postgres', sql,
    'A senha do administrador do PostgreSQL não foi aceita.');

  if (Number(await admin('show server_version_num')) < 160000) throw new Error('Instale o PostgreSQL 16 ou superior.');
  const existePapel = (await admin("select 1 from pg_roles where rolname = 'mercadinho'")) === '1';
  if (existePapel && !pedido.senhaBanco) {
    throw new Error('O usuário "mercadinho" já existe neste PostgreSQL. Informe a senha dele em "Instalação anterior".');
  }
  const senhaBanco = existePapel ? pedido.senhaBanco : randomBytes(24).toString('hex');
  if (!existePapel) await admin(`create role mercadinho login password '${senhaBanco}'`);
  let criouBanco = false;
  try {
    if ((await admin("select 1 from pg_database where datname = 'mercadinho'")) !== '1') {
      await admin('create database mercadinho owner mercadinho');
      criouBanco = true;
    }
    await consultar('mercadinho', senhaBanco, 'mercadinho', 'select 1', 'A senha do usuário mercadinho não foi aceita.');
  } catch (erro) {
    // Só o que esta tentativa criou (e está vazio): sem isto a próxima esbarraria num usuário de senha perdida.
    if (!existePapel) {
      if (criouBanco) await admin('drop database mercadinho').catch(() => undefined);
      await admin('drop role mercadinho').catch(() => undefined);
    }
    throw erro;
  }
  return { senhaBanco };
}

/** Primeira execução: sem arquivo, ou com a senha do banco ainda vazia. Arquivo ilegível não é sobrescrito. */
export function precisaConfigurar(pasta: string): boolean {
  let texto: string;
  try {
    texto = readFileSync(caminho(pasta), 'utf8');
  } catch (erro) {
    return (erro as NodeJS.ErrnoException).code === 'ENOENT';
  }
  try {
    return !(JSON.parse(texto) as { DB_PASSWORD?: string }).DB_PASSWORD;
  } catch {
    return false;
  }
}

export function gravarConfiguracao(pasta: string, pedido: PedidoConfiguracao, senhaBanco: string): void {
  mkdirSync(pasta, { recursive: true });
  writeFileSync(caminho(pasta), JSON.stringify({
    DB_URL: `jdbc:postgresql://127.0.0.1:${pedido.porta}/mercadinho`,
    DB_USER: 'mercadinho',
    DB_PASSWORD: senhaBanco,
    BOOTSTRAP_LOJA_NOME: pedido.loja,
    BOOTSTRAP_ADMIN_NOME: pedido.nome,
    BOOTSTRAP_ADMIN_EMAIL: pedido.email,
    BOOTSTRAP_ADMIN_SENHA: pedido.senha,
  }, null, 2), { mode: 0o600 });
}

/** A senha inicial só serve para criar o primeiro administrador: depois que a API sobe, sai do arquivo. */
export function apagarSenhaInicial(pasta: string): void {
  const dados = JSON.parse(readFileSync(caminho(pasta), 'utf8')) as Record<string, unknown>;
  if (!dados.BOOTSTRAP_ADMIN_SENHA) return;
  delete dados.BOOTSTRAP_ADMIN_SENHA;
  writeFileSync(caminho(pasta), JSON.stringify(dados, null, 2), { mode: 0o600 });
}

/** Passa a usar outro banco (o restaurado), mantendo o resto da configuração. */
export function trocarBanco(pasta: string, banco: string): void {
  const dados = JSON.parse(readFileSync(caminho(pasta), 'utf8')) as Record<string, unknown>;
  dados.DB_URL = String(dados.DB_URL).replace(/\/[a-zA-Z0-9_]+$/, `/${banco}`);
  writeFileSync(caminho(pasta), JSON.stringify(dados, null, 2), { mode: 0o600 });
}

/** Causa provável de a API não ter subido, lida no registro dela; nulo quando não há pista. */
export function explicarFalha(log: string): string | null {
  if (/password authentication failed|autentica\S+ do tipo .* falhou/i.test(log)) return 'O PostgreSQL recusou a senha do banco.';
  if (/connection to \S+ refused|connection refused|conexão .*recusada/i.test(log)) {
    return 'O PostgreSQL não está respondendo. Confira se o serviço está iniciado.';
  }
  if (/database "[^"]+" does not exist|banco de dados "[^"]+" não existe/i.test(log)) return 'O banco configurado não existe no PostgreSQL.';
  if (/Flyway\w*Exception|Migration .* failed/i.test(log)) return 'Não foi possível atualizar o banco para esta versão.';
  return null;
}
