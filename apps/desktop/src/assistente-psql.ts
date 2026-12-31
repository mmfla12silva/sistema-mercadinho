/** Ferramentas de linha de comando do PostgreSQL instalado. */
import { spawn } from 'node:child_process';
import { existsSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import type { ExecutarPsql } from './provisionar';

/** Ferramenta da versão mais nova instalada; o instalador do PostgreSQL não as põe no PATH. */
export function localizarPg(programa: 'psql' | 'pg_dump' | 'pg_restore'): string {
  const raiz = join(process.env.ProgramFiles ?? 'C:\\Program Files', 'PostgreSQL');
  const versoes = existsSync(raiz) ? readdirSync(raiz).sort((a, b) => Number(b) - Number(a)) : [];
  const achado = versoes.map((v) => join(raiz, v, 'bin', `${programa}.exe`)).find((p) => existsSync(p));
  if (!achado) throw new Error('PostgreSQL não encontrado. Instale o PostgreSQL 16 ou superior e tente de novo.');
  return achado;
}

/** SQL pela entrada e senha pelo ambiente: nada sensível na linha de comando. */
export const executarPsql: ExecutarPsql = (c) =>
  new Promise((resolve, reject) => {
    const filho = spawn(localizarPg('psql'), ['-X', '-w', '-At', '-v', 'ON_ERROR_STOP=1', '-h', '127.0.0.1', '-p', String(c.porta),
      '-U', c.usuario, '-d', c.banco, '-f', '-'], {
      env: { SystemRoot: process.env.SystemRoot, PGPASSWORD: c.senha, PGCONNECT_TIMEOUT: '5', PGCLIENTENCODING: 'UTF8' },
      windowsHide: true,
    });
    let saida = '';
    let erro = '';
    filho.stdout.setEncoding('utf8').on('data', (t: string) => (saida += t));
    filho.stderr.setEncoding('utf8').on('data', (t: string) => (erro += t));
    filho.stdin.on('error', () => { /* o psql pode sair antes de ler */ });
    filho.once('error', reject);
    filho.once('close', (codigo) => resolve({ codigo: codigo ?? 1, saida, erro }));
    filho.stdin.end(`${c.sql};\n`);
  });
