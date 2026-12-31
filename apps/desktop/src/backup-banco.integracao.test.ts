/**
 * Ida e volta real com psql, pg_dump e pg_restore. Só roda quando há um PostgreSQL descartável apontado:
 * BACKUP_TESTE_PORTA=55432 BACKUP_TESTE_SENHA_ADMIN=... npx vitest run src/backup-banco.integracao.test.ts
 */
import { mkdtempSync, readdirSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import { executarPsql } from './assistente-psql';
import { fazerBackup, restaurarEmBancoNovo, type Conexao } from './backup-banco';

const porta = Number(process.env.BACKUP_TESTE_PORTA);
const admin = process.env.BACKUP_TESTE_SENHA_ADMIN ?? '';

describe.skipIf(!porta)('backup e restauração no PostgreSQL', () => {
  const origem: Conexao = { porta, banco: 'bkp_origem', usuario: 'bkp_app', senha: 'app-teste' };
  const sql = async (banco: string, comando: string) => {
    const r = await executarPsql({ porta, usuario: 'postgres', senha: admin, banco, sql: comando });
    if (r.codigo !== 0) throw new Error(r.erro);
    return r.saida.trim();
  };

  it('restaura num banco novo com as mesmas contagens, sem tocar no original', async () => {
    const pasta = mkdtempSync(join(tmpdir(), 'merc-int-'));
    try {
      await sql('postgres', 'drop database if exists bkp_origem with (force)');
      await sql('postgres', 'drop role if exists bkp_app').catch(() => undefined);
      await sql('postgres', "create role bkp_app login password 'app-teste'").catch(() => undefined);
      await sql('postgres', 'create database bkp_origem owner bkp_app');
      const criar = async (comando: string) => {
        const r = await executarPsql({ ...origem, sql: comando });
        if (r.codigo !== 0) throw new Error(r.erro);
      };
      await criar('create table venda (id int primary key, cliente text)');
      await criar("insert into venda select g, 'Cliente Fictício ' || g from generate_series(1, 500) g");
      await criar('create table "Item Extra" (id int)');

      const arquivo = await fazerBackup(origem, pasta, 'frase de teste bem longa', '1.0.0', new Date());
      await criar('delete from venda where id > 100');

      const r = await restaurarEmBancoNovo(arquivo, 'frase de teste bem longa', origem, admin, pasta, new Date());
      expect(r.diferencas).toEqual([]);
      expect(r.contagens).toEqual({ venda: 500, 'Item Extra': 0 });
      expect(await sql(r.banco, 'select count(*) from venda')).toBe('500');
      expect(await sql('bkp_origem', 'select count(*) from venda')).toBe('100');
      expect(readdirSync(pasta)).toHaveLength(1); // o dump decifrado não fica para trás
      await sql('postgres', `drop database ${r.banco} with (force)`);
    } finally {
      rmSync(pasta, { recursive: true, force: true });
    }
  }, 120_000);
});
