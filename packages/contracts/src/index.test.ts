import { describe, expect, it } from 'vitest';
import { consultarSaude } from './index';

const resposta = (status: number, corpo: unknown) =>
  (async () => new Response(JSON.stringify(corpo), { status })) as unknown as typeof fetch;

describe('consultarSaude', () => {
  it('retorna o corpo quando a API está saudável', async () => {
    const r = await consultarSaude('http://api', resposta(200, { status: 'UP', banco: 'UP' }));
    expect(r).toEqual({ status: 'UP', banco: 'UP' });
  });

  it('aceita 503 com estado degradado', async () => {
    const r = await consultarSaude('', resposta(503, { status: 'DEGRADED', banco: 'DOWN' }));
    expect(r.banco).toBe('DOWN');
  });

  it('falha em outros erros HTTP', async () => {
    await expect(consultarSaude('', resposta(500, {}))).rejects.toThrow('500');
  });
});
