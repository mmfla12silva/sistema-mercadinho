import { ErroApi, type Promocao } from '@mercadinho/contracts';
import { describe, expect, it, vi } from 'vitest';
import { armazenamentoMemoria } from './armazenamento';
import { carregarPromocoes, lerPromocoes, promocoesDoPdv, sincronizarPromocoes } from './promocoes';

const escopo = { lojaId: 'loja-1', usuarioId: 'u-1' };
const promocao = (id: string): Promocao => ({
  id, nome: `Promo ${id}`, tipo: 'PERCENTUAL', valor: 10, quantidadeMinima: 1, prioridade: 1, acumulavel: false,
  inicio: '2026-12-14T08:00:00.000Z', fim: '2026-12-21T08:00:00.000Z', situacao: 'VIGENTE', produtoIds: ['p1'], criadaPor: 'u', criadaEm: '2026-12-04T08:00:00.000Z',
});
const semRede = { paraPdv: vi.fn(async () => { throw new TypeError('Failed to fetch'); }) };

describe('promoções offline', () => {
  it('sincroniza e guarda por usuário e loja, como o catálogo', async () => {
    const arm = armazenamentoMemoria();
    const salvo = await sincronizarPromocoes({ paraPdv: async () => [promocao('a')] }, arm, escopo, () => new Date('2026-12-15T10:00:00Z'));
    expect(salvo.promocoes).toHaveLength(1);
    expect((await lerPromocoes(arm, escopo))?.atualizadoEm).toBe('2026-12-15T10:00:00.000Z');
    expect(await lerPromocoes(arm, { ...escopo, usuarioId: 'u-2' })).toBeNull();
    expect(await lerPromocoes(arm, { ...escopo, lojaId: 'loja-2' })).toBeNull();
  });

  it('falha ao baixar preserva a lista anterior', async () => {
    const arm = armazenamentoMemoria();
    await sincronizarPromocoes({ paraPdv: async () => [promocao('a')] }, arm, escopo);
    await expect(sincronizarPromocoes(semRede, arm, escopo)).rejects.toThrow();
    expect((await lerPromocoes(arm, escopo))?.promocoes.map((p) => p.id)).toEqual(['a']);
  });

  it('com rede usa a API e a guarda; sem rede usa a lista salva e avisa que veio do aparelho', async () => {
    const arm = armazenamentoMemoria();
    const online = await carregarPromocoes({ paraPdv: async () => [promocao('a')] }, arm, escopo);
    expect(online?.origem).toBe('api');
    const offline = await carregarPromocoes(semRede, arm, escopo);
    expect(offline?.origem).toBe('local');
    expect(offline?.promocoes.map((p) => p.id)).toEqual(['a']);
  });

  it('sem rede e sem lista salva devolve null; erro da API nunca cai na lista local', async () => {
    const arm = armazenamentoMemoria();
    expect(await carregarPromocoes(semRede, arm, escopo)).toBeNull();
    await sincronizarPromocoes({ paraPdv: async () => [promocao('a')] }, arm, escopo);
    const negada = { paraPdv: async () => { throw new ErroApi(403, 'SEM_PERMISSAO', 'sem acesso'); } };
    await expect(carregarPromocoes(negada, arm, escopo)).rejects.toBeInstanceOf(ErroApi);
  });

  it('com a conexão perdida lê a lista do aparelho sem chamar a API, mesmo que ela responda 5xx', async () => {
    const arm = armazenamentoMemoria();
    await sincronizarPromocoes({ paraPdv: async () => [promocao('a')] }, arm, escopo);
    const api5xx = { paraPdv: vi.fn(async () => { throw new ErroApi(500, 'ERRO', 'API indisponível'); }) };
    const r = await promocoesDoPdv(api5xx, arm, escopo, false);
    expect(r?.origem).toBe('local');
    expect(r?.promocoes.map((p) => p.id)).toEqual(['a']);
    expect(api5xx.paraPdv).not.toHaveBeenCalled();
  });

  it('com a conexão perdida e sem lista salva devolve null; online usa a API', async () => {
    const arm = armazenamentoMemoria();
    expect(await promocoesDoPdv(semRede, arm, escopo, false)).toBeNull();
    const r = await promocoesDoPdv({ paraPdv: async () => [promocao('b')] }, arm, escopo, true);
    expect(r?.origem).toBe('api');
    expect(r?.promocoes.map((p) => p.id)).toEqual(['b']);
  });
});
