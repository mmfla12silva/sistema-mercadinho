import { existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { ambienteDaConfiguracao, garantirConfiguracao, lerConfiguracao, rotacionarLog } from './api-local';

describe('ambienteDaConfiguracao', () => {
  it('repassa o nome da loja e do administrador e ignora chaves desconhecidas', () => {
    expect(ambienteDaConfiguracao({ BOOTSTRAP_LOJA_NOME: 'Mercado São João', BOOTSTRAP_ADMIN_NOME: 'Ana', PATH: 'x' }))
      .toEqual({ BOOTSTRAP_LOJA_NOME: 'Mercado São João', BOOTSTRAP_ADMIN_NOME: 'Ana' });
  });

  it('omite valores vazios, para a API usar o padrão', () => {
    expect(ambienteDaConfiguracao({ BOOTSTRAP_LOJA_NOME: '  ', DB_USER: 'mercadinho' })).toEqual({ DB_USER: 'mercadinho' });
  });

  it('recusa conteúdo que não é um objeto', () => {
    expect(() => ambienteDaConfiguracao(null)).toThrow('inválida');
  });
});

describe('arquivos da API local', () => {
  let pasta = '';
  beforeEach(() => (pasta = mkdtempSync(join(tmpdir(), 'merc-api-'))));
  afterEach(() => rmSync(pasta, { recursive: true, force: true }));
  const ler = (nome: string) => readFileSync(join(pasta, nome), 'utf8');

  it('cria a configuração uma vez e preserva a existente', () => {
    const arquivo = garantirConfiguracao(pasta);
    writeFileSync(arquivo, '{"DB_USER":"meu"}');
    garantirConfiguracao(pasta);
    expect(ler('api-local.json')).toBe('{"DB_USER":"meu"}');
  });

  it('JSON inválido gera mensagem sem o conteúdo do arquivo', () => {
    writeFileSync(join(pasta, 'api-local.json'), '{"DB_PASSWORD": segredo-123}');
    expect(() => lerConfiguracao(pasta)).toThrow('JSON inválido');
    try {
      lerConfiguracao(pasta);
    } catch (e) {
      expect(String((e as Error).message)).not.toContain('segredo');
    }
  });

  it('recusa configuração sem senha do banco', () => {
    expect(() => lerConfiguracao(pasta)).toThrow('senha');
  });

  it('guarda os logs anteriores em vez de apagar, até o limite', () => {
    for (let i = 1; i <= 8; i++) {
      rotacionarLog(pasta);
      writeFileSync(join(pasta, 'api-local.log'), `inicio ${i}`);
    }
    expect(ler('api-local.1.log')).toBe('inicio 7');
    expect(ler('api-local.5.log')).toBe('inicio 3');
    expect(existsSync(join(pasta, 'api-local.6.log'))).toBe(false);
  });
});
