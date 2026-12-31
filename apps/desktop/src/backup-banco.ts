/** Backup e restauração no PostgreSQL local. Senhas só pelo ambiente; nada sensível na linha de comando. */
import { spawn } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { rmSync } from 'node:fs';
import { join } from 'node:path';
import { executarPsql, localizarPg } from './assistente-psql';
import { abrirBackup, gravarBackup } from './backup';

export interface Conexao {
  porta: number;
  banco: string;
  usuario: string;
  senha: string;
}

const CONTAGENS = `select tablename || '=' || (xpath('/row/c/text()', query_to_xml(format('select count(*) c from public.%I', tablename), false, true, '')))[1]::text from pg_tables where schemaname = 'public' order by 1`;

function lerContagens(linhas: string[]): Record<string, number> {
  return Object.fromEntries(linhas.filter(Boolean).map((l) => [l.slice(0, l.lastIndexOf('=')), Number(l.slice(l.lastIndexOf('=') + 1))]));
}

const ambiente = (senha: string) => ({ SystemRoot: process.env.SystemRoot, PGPASSWORD: senha, PGCONNECT_TIMEOUT: '5', PGCLIENTENCODING: 'UTF8' });
const destino = (c: Conexao) => ['-w', '-h', '127.0.0.1', '-p', String(c.porta), '-U', c.usuario, '-d', c.banco];

/** Transação aberta que fixa uma "foto" do banco: contagens e dump veem os mesmos dados, mesmo com vendas em curso. */
function fotografar(c: Conexao): Promise<{ foto: string; contagens: Record<string, number>; soltar: () => void }> {
  return new Promise((resolve, reject) => {
    const filho = spawn(localizarPg('psql'), ['-X', '-q', '-At', '-v', 'ON_ERROR_STOP=1', ...destino(c)], { env: ambiente(c.senha), windowsHide: true });
    let saida = '';
    let erro = '';
    filho.stderr.setEncoding('utf8').on('data', (t: string) => (erro += t));
    filho.stdout.setEncoding('utf8').on('data', (t: string) => {
      saida += t;
      if (!/^__FIM__\r?$/m.test(saida)) return;
      const [foto, ...linhas] = saida.split(/\r?\n/);
      resolve({ foto: foto!, contagens: lerContagens(linhas.slice(0, linhas.indexOf('__FIM__'))), soltar: () => filho.stdin.end() });
    });
    filho.stdin.on('error', () => { /* o psql pode sair antes de ler */ });
    filho.once('error', reject);
    filho.once('close', () => reject(new Error(erro.trim().split('\n')[0] || 'Não foi possível ler o banco.')));
    filho.stdin.write(`begin isolation level repeatable read;\nselect pg_export_snapshot();\n${CONTAGENS};\n\\echo __FIM__\n`);
  });
}

export async function fazerBackup(c: Conexao, pasta: string, frase: string, versaoApp: string, agora: Date): Promise<string> {
  const { foto, contagens, soltar } = await fotografar(c);
  try {
    const dump = spawn(localizarPg('pg_dump'), ['--format=custom', '--no-owner', '--no-privileges', `--snapshot=${foto}`, ...destino(c)],
      { env: ambiente(c.senha), windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'] });
    let erro = '';
    dump.stderr.setEncoding('utf8').on('data', (t: string) => (erro += t));
    const fim = new Promise<void>((resolve, reject) => {
      dump.once('error', reject);
      dump.once('close', (codigo) => (codigo === 0 ? resolve() : reject(new Error(erro.trim().split('\n')[0] || 'pg_dump falhou.'))));
    });
    try {
      return await gravarBackup(pasta, frase, { criadoEm: agora.toISOString(), versaoApp, contagens }, dump.stdout, fim, agora);
    } catch (falha) {
      dump.kill();
      throw falha;
    }
  } finally {
    soltar();
  }
}

/**
 * Restaura sempre num banco novo, criado com o administrador, e confere as contagens. O banco em uso não é
 * alterado; quem decide passar a usar o restaurado é a pessoa.
 */
export async function restaurarEmBancoNovo(arquivo: string, frase: string, app: Conexao, senhaAdmin: string, pastaTemporaria: string, agora: Date) {
  const temporario = join(pastaTemporaria, `restaurar-${randomBytes(6).toString('hex')}.dump`);
  const banco = `mercadinho_restaurado_${agora.toISOString().replace(/\D/g, '').slice(0, 14)}`;
  const admin = async (sql: string) => {
    const r = await executarPsql({ porta: app.porta, usuario: 'postgres', senha: senhaAdmin, banco: 'postgres', sql });
    if (r.codigo !== 0) {
      throw new Error(/password|autentica/i.test(r.erro) ? 'A senha do administrador do PostgreSQL não foi aceita.' : r.erro.trim().split('\n')[0]);
    }
  };
  const manifesto = await abrirBackup(arquivo, frase, temporario);
  try {
    await admin(`create database ${banco} owner "${app.usuario.replace(/"/g, '""')}" template template0 encoding 'UTF8'`);
    try {
      const alvo = { ...app, banco };
      await new Promise<void>((resolve, reject) => {
        const filho = spawn(localizarPg('pg_restore'), ['--no-owner', '--no-privileges', '--exit-on-error', ...destino(alvo), temporario],
          { env: ambiente(app.senha), windowsHide: true, stdio: ['ignore', 'ignore', 'pipe'] });
        let erro = '';
        filho.stderr.setEncoding('utf8').on('data', (t: string) => (erro += t));
        filho.once('error', reject);
        filho.once('close', (codigo) => (codigo === 0 ? resolve() : reject(new Error(erro.trim().split('\n')[0] || 'pg_restore falhou.'))));
      });
      const r = await executarPsql({ ...alvo, sql: CONTAGENS });
      if (r.codigo !== 0) throw new Error(r.erro.trim().split('\n')[0]);
      const contagens = lerContagens(r.saida.split(/\r?\n/));
      const tabelas = new Set([...Object.keys(manifesto.contagens), ...Object.keys(contagens)]);
      const diferencas = [...tabelas].filter((t) => manifesto.contagens[t] !== contagens[t]);
      return { banco, contagens, diferencas, criadoEm: manifesto.criadoEm };
    } catch (falha) {
      // Só o banco criado por esta tentativa.
      await admin(`drop database ${banco} with (force)`).catch(() => undefined);
      throw falha;
    }
  } finally {
    rmSync(temporario, { force: true });
  }
}
