import { existsSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { Readable } from 'node:stream';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { aEliminar, abrirBackup, gravarBackup, identificarPacote, motivoDoBackup, validarFrase } from './backup';

const FRASE = 'frase de teste bem longa';
const manifesto = { criadoEm: '2026-03-10T12:00:00.000Z', versaoApp: '0.1.0', contagens: { venda: 2 } };

describe('arquivo de backup', () => {
  let pasta = '';
  beforeEach(() => (pasta = mkdtempSync(join(tmpdir(), 'merc-bkp-'))));
  afterEach(() => rmSync(pasta, { recursive: true, force: true }));
  const gravar = (fim = Promise.resolve()) =>
    gravarBackup(pasta, FRASE, manifesto, Readable.from([Buffer.from('DADOS-DO-CLIENTE '.repeat(5000))]), fim, new Date(manifesto.criadoEm));

  it('cifra o conteúdo e devolve o mesmo dump e manifesto com a frase certa', async () => {
    const arquivo = await gravar();
    expect(readFileSync(arquivo).includes('DADOS-DO-CLIENTE')).toBe(false);
    const saida = join(pasta, 'dump');
    expect(await abrirBackup(arquivo, FRASE, saida)).toEqual(manifesto);
    expect(readFileSync(saida, 'utf8')).toBe('DADOS-DO-CLIENTE '.repeat(5000));
  });

  it('frase errada ou arquivo alterado não deixam nada para trás', async () => {
    const arquivo = await gravar();
    const saida = join(pasta, 'dump');
    await expect(abrirBackup(arquivo, 'outra frase qualquer', saida)).rejects.toThrow('Frase incorreta');
    const bytes = readFileSync(arquivo);
    bytes[bytes.length - 40]! ^= 1;
    writeFileSync(arquivo, bytes);
    await expect(abrirBackup(arquivo, FRASE, saida)).rejects.toThrow('danificado');
    expect(existsSync(saida)).toBe(false);
  });

  it('dump que falhou não vira backup', async () => {
    await expect(gravar(Promise.reject(new Error('pg_dump falhou')))).rejects.toThrow('pg_dump falhou');
    expect(readdirSync(pasta)).toEqual([]);
  });
});

describe('quando fazer backup', () => {
  const agora = new Date('2026-03-10T12:00:00Z');
  const estado = { ultimoOk: '2026-03-10T01:00:00Z', versaoApp: '1.0.0' };

  it('antes de atualizar, uma vez por dia, e nunca duas vezes à toa', () => {
    expect(motivoDoBackup(estado, '1.0.0', agora)).toBeNull();
    expect(motivoDoBackup(estado, '1.1.0', agora)).toBe('atualizacao');
    expect(motivoDoBackup({ ...estado, ultimoOk: '2026-03-09T11:00:00Z' }, '1.0.0', agora)).toBe('diario');
    expect(motivoDoBackup({}, '1.0.0', agora)).toBe('atualizacao');
  });

  it('retenção: apaga só o que é do sistema, tem mais de 30 dias e não está entre os 7 mais novos', () => {
    const nome = (dia: string) => `mercadinho-${dia}T120000Z.mbk`;
    const antigos = Array.from({ length: 9 }, (_, i) => nome(`2026010${i + 1}`));
    expect(aEliminar([...antigos, 'fotos.zip', 'mercadinho-notas.txt'], agora)).toEqual(antigos.slice(0, 2));
    expect(aEliminar([nome('20260309'), nome('20260101')], agora)).toEqual([]);
  });

  it('pacote novo com o mesmo número de versão também conta como atualização', () => {
    const pasta = mkdtempSync(join(tmpdir(), 'merc-jar-'));
    const jar = join(pasta, 'api.jar');
    writeFileSync(jar, 'um');
    const antes = identificarPacote('0.1.0', jar);
    writeFileSync(jar, 'outro pacote');
    expect(identificarPacote('0.1.0', jar)).not.toBe(antes);
    expect(identificarPacote('0.1.0', join(pasta, 'ausente.jar'))).toBe('0.1.0');
    rmSync(pasta, { recursive: true, force: true });
  });

  it('a frase precisa de 16 caracteres', () => {
    expect(() => validarFrase('curta')).toThrow('16');
    expect(validarFrase(FRASE)).toBe(FRASE);
  });
});
