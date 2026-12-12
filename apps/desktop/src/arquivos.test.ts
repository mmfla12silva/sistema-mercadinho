import path from 'node:path';
import { describe, expect, it } from 'vitest';
import { arquivoDaInterface } from './arquivos';

const raiz = path.resolve('web-dist');

describe('arquivoDaInterface', () => {
  it('serve index.html na raiz', () => {
    expect(arquivoDaInterface(raiz, '/')).toBe(path.join(raiz, 'index.html'));
  });
  it('resolve arquivos dentro da pasta', () => {
    expect(arquivoDaInterface(raiz, '/assets/app.js')).toBe(path.join(raiz, 'assets', 'app.js'));
    expect(arquivoDaInterface(raiz, '/assets/a%20b.js')).toBe(path.join(raiz, 'assets', 'a b.js'));
  });
  it('bloqueia saída da pasta (path traversal)', () => {
    expect(arquivoDaInterface(raiz, '/../secreto.txt')).toBeNull();
    expect(arquivoDaInterface(raiz, '/%2e%2e/secreto.txt')).toBeNull();
    expect(arquivoDaInterface(raiz, '/assets/..%2f..%2fsecreto.txt')).toBeNull();
    expect(arquivoDaInterface(raiz, '/..\\secreto.txt')).toBeNull();
    expect(arquivoDaInterface(raiz, '/C:/Windows/win.ini')).not.toBe('C:\\Windows\\win.ini');
  });
  it('rejeita escape inválido e byte nulo', () => {
    expect(arquivoDaInterface(raiz, '/%E0%A4%A')).toBeNull();
    expect(arquivoDaInterface(raiz, '/index.html%00.png')).toBeNull();
  });
});
