import { describe, expect, it } from 'vitest';
import {
  CANAIS,
  escolherApiUrl,
  origemConfiavel,
  resolverApiUrl,
  sessaoExpirada,
  urlDaApi,
  validarSessaoGuardada,
} from './ipc';

describe('resolverApiUrl', () => {
  it('usa o padrão sem valor', () => expect(resolverApiUrl(undefined)).toBe('http://localhost:8080'));
  it('aceita http(s)', () => expect(resolverApiUrl('https://api.loja.com/x')).toBe('https://api.loja.com'));
  it('rejeita protocolos não http', () => expect(resolverApiUrl('file:///etc/passwd')).toBe('http://localhost:8080'));
  it('rejeita lixo', () => expect(resolverApiUrl('???')).toBe('http://localhost:8080'));
});

describe('escolherApiUrl', () => {
  it('a variável de ambiente vence o config.json', () =>
    expect(escolherApiUrl('https://a.loja.com', { apiUrl: 'https://b.loja.com' })).toBe('https://a.loja.com'));
  it('usa o apiUrl do config.json', () =>
    expect(escolherApiUrl(undefined, { apiUrl: 'https://b.loja.com/v1' })).toBe('https://b.loja.com'));
  it('config inválido cai no padrão', () => {
    expect(escolherApiUrl(undefined, { apiUrl: 'javascript:alert(1)' })).toBe('http://localhost:8080');
    expect(escolherApiUrl(undefined, { apiUrl: 42 })).toBe('http://localhost:8080');
    expect(escolherApiUrl(undefined, null)).toBe('http://localhost:8080');
    expect(escolherApiUrl(undefined, undefined)).toBe('http://localhost:8080');
  });
});

describe('canais IPC', () => {
  it('expõe só as operações nomeadas esperadas', () => {
    expect(Object.values(CANAIS).sort()).toEqual([
      'mercadinho:perifericos:abrir-gaveta',
      'mercadinho:perifericos:imprimir-comprovante',
      'mercadinho:perifericos:imprimir-teste',
      'mercadinho:perifericos:ler-peso',
      'mercadinho:perifericos:status',
      'mercadinho:saude:consultar',
      'mercadinho:sessao:guardar',
      'mercadinho:sessao:informar-perfil',
      'mercadinho:sessao:ler',
      'mercadinho:sessao:limpar',
    ]);
  });
});

describe('origemConfiavel', () => {
  it('aceita a interface empacotada', () => {
    expect(origemConfiavel('mercadinho-app://interface/index.html')).toBe(true);
    expect(origemConfiavel('mercadinho-app://interface/')).toBe(true);
  });
  it('rejeita qualquer outra origem', () => {
    expect(origemConfiavel(undefined)).toBe(false);
    expect(origemConfiavel('')).toBe(false);
    expect(origemConfiavel('https://interface')).toBe(false);
    expect(origemConfiavel('file:///C:/app/index.html')).toBe(false);
    expect(origemConfiavel('mercadinho-app://outro/index.html')).toBe(false);
    expect(origemConfiavel('https://mercadinho-app.evil.com/')).toBe(false);
  });
});

describe('urlDaApi', () => {
  const api = 'https://api.loja.com';
  it('encaminha só caminhos /api/ para a origem da API', () => {
    expect(urlDaApi('mercadinho-app://interface/api/v1/auth/login', api)).toBe('https://api.loja.com/api/v1/auth/login');
    expect(urlDaApi('mercadinho-app://interface/api/v1/produtos?q=a%20b', api)).toBe('https://api.loja.com/api/v1/produtos?q=a%20b');
  });
  it('não encaminha arquivos da interface nem outras origens', () => {
    expect(urlDaApi('mercadinho-app://interface/index.html', api)).toBeNull();
    expect(urlDaApi('mercadinho-app://interface/apix/v1', api)).toBeNull();
    expect(urlDaApi('https://evil.com/api/v1/auth/login', api)).toBeNull();
    expect(urlDaApi('não é url', api)).toBeNull();
  });
  it('não deixa o caminho trocar o destino', () => {
    expect(urlDaApi('mercadinho-app://interface/api/../../etc', api)).toBeNull();
    expect(urlDaApi('mercadinho-app://interface//evil.com/api/x', api)).toBeNull();
  });
});

describe('validarSessaoGuardada', () => {
  const ok = { token: 'abcDEF123_-abcDEF123_-abcDEF123_-abcDEF123_-', expiraEm: '2030-01-01T00:00:00Z' };
  it('aceita token opaco e data válida e descarta campos extras', () => {
    expect(validarSessaoGuardada({ ...ok, extra: 'x' })).toEqual(ok);
  });
  it('rejeita formatos inesperados', () => {
    expect(validarSessaoGuardada(null)).toBeNull();
    expect(validarSessaoGuardada('texto')).toBeNull();
    expect(validarSessaoGuardada({ ...ok, token: 'curto' })).toBeNull();
    expect(validarSessaoGuardada({ ...ok, token: 'a'.repeat(20) + ' ; rm -rf' })).toBeNull();
    expect(validarSessaoGuardada({ ...ok, token: 123 })).toBeNull();
    expect(validarSessaoGuardada({ ...ok, expiraEm: 'ontem' })).toBeNull();
    expect(validarSessaoGuardada({ token: ok.token })).toBeNull();
  });
  it('detecta sessão expirada', () => {
    expect(sessaoExpirada(ok, new Date('2029-12-31T23:59:59Z'))).toBe(false);
    expect(sessaoExpirada(ok, new Date('2030-01-01T00:00:00Z'))).toBe(true);
  });
});

describe('validarSessaoGuardada com instantâneo da sessão', () => {
  const base = { token: 'a'.repeat(20), expiraEm: '2030-01-01T00:00:00Z' };
  const sessao = {
    usuario: { id: 'u1', nome: 'Ana', email: 'ana@loja.test' },
    loja: { id: 'l1', nome: 'Loja Piloto' },
    perfil: { id: 'p1', nome: 'Operador' },
    permissoes: ['PDV_OPERAR', 'CONTAGEM_REGISTRAR'],
  };

  it('aceita e copia só os campos esperados', () => {
    const r = validarSessaoGuardada({ ...base, sessao: { ...sessao, intruso: 'x', usuario: { ...sessao.usuario, senha: 'x' } } });
    expect(r).toEqual({ ...base, sessao });
  });

  it('descarta o instantâneo malformado mas mantém a sessão', () => {
    expect(validarSessaoGuardada({ ...base, sessao: { ...sessao, permissoes: 'tudo' } })).toEqual(base);
    expect(validarSessaoGuardada({ ...base, sessao: { ...sessao, loja: { id: '', nome: 'x' } } })).toEqual(base);
    expect(validarSessaoGuardada({ ...base, sessao: { ...sessao, permissoes: [1] } })).toEqual(base);
    expect(validarSessaoGuardada({ ...base, sessao: { ...sessao, permissoes: Array(201).fill('X') } })).toEqual(base);
    expect(validarSessaoGuardada({ ...base, sessao: null })).toEqual(base);
  });
});
