import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { criarCofreDeSessao, type Cifra } from './cofre';

/** Cifra de teste: inverte os bytes e marca o prefixo, para provar que o arquivo não guarda texto puro. */
const cifraFalsa = (disponivel = true): Cifra => ({
  disponivel: () => disponivel,
  cifrar: (t) => Buffer.from(`ENC:${Buffer.from(t).reverse().toString('latin1')}`, 'latin1'),
  decifrar: (d) => {
    const s = d.toString('latin1');
    if (!s.startsWith('ENC:')) throw new Error('não decifrável');
    return Buffer.from(s.slice(4), 'latin1').reverse().toString();
  },
});

const sessao = { token: 'abcDEF123_-abcDEF123_-abcDEF123_-abcDEF123_-', expiraEm: '2030-01-01T00:00:00Z' };

let pasta: string;
let arquivo: string;

beforeEach(() => {
  pasta = fs.mkdtempSync(path.join(os.tmpdir(), 'cofre-'));
  arquivo = path.join(pasta, 'dados', 'sessao.bin');
});
afterEach(() => fs.rmSync(pasta, { recursive: true, force: true }));

describe('cofre de sessão', () => {
  it('guarda cifrada e recupera depois de reiniciar', () => {
    expect(criarCofreDeSessao(arquivo, cifraFalsa()).guardar(sessao)).toBe(true);
    expect(fs.readFileSync(arquivo, 'latin1')).not.toContain(sessao.token);
    // "reinício": novo cofre sobre o mesmo arquivo
    expect(criarCofreDeSessao(arquivo, cifraFalsa()).ler()).toEqual(sessao);
  });

  it('substitui a sessão anterior (troca de operador no terminal)', () => {
    const cofre = criarCofreDeSessao(arquivo, cifraFalsa());
    cofre.guardar(sessao);
    const outra = { ...sessao, token: 'ZZZZ123_-ZZZZ123_-ZZZZ123_-ZZZZ123_-' };
    cofre.guardar(outra);
    expect(cofre.ler()).toEqual(outra);
  });

  it('logout apaga a sessão', () => {
    const cofre = criarCofreDeSessao(arquivo, cifraFalsa());
    cofre.guardar(sessao);
    cofre.limpar();
    expect(fs.existsSync(arquivo)).toBe(false);
    expect(cofre.ler()).toBeNull();
    expect(() => cofre.limpar()).not.toThrow();
  });

  it('descarta sessão expirada', () => {
    const cofre = criarCofreDeSessao(arquivo, cifraFalsa(), () => new Date('2031-01-01T00:00:00Z'));
    cofre.guardar(sessao);
    expect(cofre.ler()).toBeNull();
    expect(fs.existsSync(arquivo)).toBe(false);
  });

  it('descarta arquivo corrompido ou que não decifra', () => {
    fs.mkdirSync(path.dirname(arquivo), { recursive: true });
    fs.writeFileSync(arquivo, 'lixo');
    const cofre = criarCofreDeSessao(arquivo, cifraFalsa());
    expect(cofre.ler()).toBeNull();
    expect(fs.existsSync(arquivo)).toBe(false);
  });

  it('sem cifra do sistema não grava nada', () => {
    const cofre = criarCofreDeSessao(arquivo, cifraFalsa(false));
    expect(cofre.guardar(sessao)).toBe(false);
    expect(fs.existsSync(arquivo)).toBe(false);
    expect(cofre.ler()).toBeNull();
  });
});

describe('cofre de sessão com instantâneo da sessão', () => {
  const verificada = {
    usuario: { id: 'u1', nome: 'Ana', email: 'ana@loja.test' },
    loja: { id: 'l1', nome: 'Loja Piloto' },
    perfil: { id: 'p1', nome: 'Operador' },
    permissoes: ['CONTAGEM_REGISTRAR'],
  };

  it('guarda o instantâneo cifrado e o devolve depois de reiniciar', () => {
    const completa = { ...sessao, sessao: verificada };
    criarCofreDeSessao(arquivo, cifraFalsa()).guardar(completa);
    expect(fs.readFileSync(arquivo, 'latin1')).not.toContain('ana@loja.test');
    expect(criarCofreDeSessao(arquivo, cifraFalsa()).ler()).toEqual(completa);
  });

  it('o instantâneo some junto com a sessão expirada', () => {
    const cofre = criarCofreDeSessao(arquivo, cifraFalsa(), () => new Date('2031-01-01T00:00:00Z'));
    cofre.guardar({ ...sessao, sessao: verificada });
    expect(cofre.ler()).toBeNull();
  });
});
