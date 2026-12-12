import { ErroApi, type Produto } from '@mercadinho/contracts';
import { describe, expect, it, vi } from 'vitest';
import { armazenamentoMemoria } from './armazenamento';
import { buscarLocal, lerCatalogo, localizarProduto, sincronizarCatalogo } from './catalogo';
import { interpretarQuantidade } from './quantidade';

const escopo = { lojaId: 'l', usuarioId: 'u' };
const p = (id: string, descricao: string, codigo: string, unidade: Produto['unidade'] = 'UN'): Produto => ({
  id, sku: `SKU${id}`, descricao, unidade, preco: 1, ativo: true, codigos: [{ id: `c${id}`, codigo }],
});
const cafe = p('1', 'Café torrado 500g', '7890000000017');
const acucar = p('2', 'Açúcar refinado 1kg', '7890000000024', 'KG');

describe('catálogo', () => {
  it('sincroniza todas as páginas e guarda por usuário e loja', async () => {
    const todos = Array.from({ length: 250 }, (_, i) => p(String(i), `Produto ${i}`, `789${i}`));
    const api = {
      buscar: vi.fn(async ({ deslocamento = 0, limite = 200 }) => todos.slice(deslocamento, deslocamento + limite)),
      porCodigo: vi.fn(),
    };
    const arm = armazenamentoMemoria();
    const salvo = await sincronizarCatalogo(api, arm, escopo, () => new Date('2026-12-12T10:00:00Z'));
    expect(salvo.produtos).toHaveLength(250);
    expect((await lerCatalogo(arm, escopo))?.atualizadoEm).toBe('2026-12-12T10:00:00.000Z');
    expect(await lerCatalogo(arm, { ...escopo, usuarioId: 'outro' })).toBeNull();
  });

  it('busca local por código exato, SKU e trecho da descrição sem acento', () => {
    expect(buscarLocal([cafe, acucar], '7890000000024')).toEqual([acucar]);
    expect(buscarLocal([cafe, acucar], 'sku1')).toEqual([cafe]);
    expect(buscarLocal([cafe, acucar], 'acucar')).toEqual([acucar]);
    expect(buscarLocal([cafe, acucar], '')).toEqual([]);
  });

  it('localiza pela API quando online e cai no catálogo salvo só em falha de rede', async () => {
    const arm = armazenamentoMemoria();
    await arm.gravar('mercadinho:v1:l:u:catalogo', JSON.stringify({ produtos: [cafe], atualizadoEm: 'ontem' }));
    const online = { buscar: vi.fn(), porCodigo: vi.fn().mockResolvedValue(acucar) };
    expect(await localizarProduto(online, arm, escopo, '7890000000024')).toEqual({ produtos: [acucar], origem: 'rede' });

    const off = { buscar: vi.fn(), porCodigo: vi.fn().mockRejectedValue(new TypeError('Network request failed')) };
    const local = await localizarProduto(off, arm, escopo, '7890000000017');
    expect(local).toMatchObject({ origem: 'local', produtos: [cafe], catalogoAtualizadoEm: 'ontem' });

    const negado = { buscar: vi.fn(), porCodigo: vi.fn().mockRejectedValue(new ErroApi(403, 'ACESSO_NEGADO', 'Sem acesso')) };
    await expect(localizarProduto(negado, arm, escopo, '1')).rejects.toBeInstanceOf(ErroApi);
  });

  it('código desconhecido (404) tenta a busca por descrição na API', async () => {
    const api = {
      porCodigo: vi.fn().mockRejectedValue(new ErroApi(404, 'NAO_ENCONTRADO', 'x')),
      buscar: vi.fn().mockResolvedValue([cafe]),
    };
    const r = await localizarProduto(api, armazenamentoMemoria(), escopo, 'café');
    expect(r.produtos).toEqual([cafe]);
    expect(api.buscar).toHaveBeenCalledWith({ q: 'café', limite: 20 });
  });

  it('sem rede e sem catálogo salvo explica o que fazer', async () => {
    const off = { buscar: vi.fn(), porCodigo: vi.fn().mockRejectedValue(new TypeError('x')) };
    await expect(localizarProduto(off, armazenamentoMemoria(), escopo, '1')).rejects.toThrow('Sem conexão');
  });
});

describe('quantidade', () => {
  it('aceita vírgula, valida casas por unidade e zero só na contagem', () => {
    expect(interpretarQuantidade('2,5', 'KG')).toEqual({ ok: true, valor: 2.5 });
    expect(interpretarQuantidade('2,5', 'UN')).toMatchObject({ ok: false });
    expect(interpretarQuantidade('1,2345', 'KG')).toMatchObject({ ok: false });
    expect(interpretarQuantidade('0', 'UN')).toMatchObject({ ok: false });
    expect(interpretarQuantidade('0', 'UN', { permitirZero: true })).toEqual({ ok: true, valor: 0 });
    expect(interpretarQuantidade('abc', 'UN')).toMatchObject({ ok: false });
    expect(interpretarQuantidade('-1', 'UN')).toMatchObject({ ok: false });
  });
});
