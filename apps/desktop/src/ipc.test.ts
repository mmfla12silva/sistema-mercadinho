import { describe, expect, it } from 'vitest';
import { resolverApiUrl } from './ipc';

describe('resolverApiUrl', () => {
  it('usa o padrão sem valor', () => expect(resolverApiUrl(undefined)).toBe('http://localhost:8080'));
  it('aceita http(s)', () => expect(resolverApiUrl('https://api.loja.com/x')).toBe('https://api.loja.com'));
  it('rejeita protocolos não http', () => expect(resolverApiUrl('file:///etc/passwd')).toBe('http://localhost:8080'));
  it('rejeita lixo', () => expect(resolverApiUrl('???')).toBe('http://localhost:8080'));
});
