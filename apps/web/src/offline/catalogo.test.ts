import { ErroApi, type Produto } from '@mercadinho/contracts';
import { describe, expect, it, vi } from 'vitest';
import { armazenamentoMemoria } from './armazenamento';
import { buscarLocal, catalogoComReserva, lerCatalogo, sincronizarCatalogo, type ApiCatalogo } from './catalogo';

const escopo = { lojaId: 'loja-1', usuarioId: 'u-1' };
const produto = (id: string, descricao: string, codigo: string): Produto => ({
  id, sku: id.toUpperCase(), descricao, unidade: 'UN', preco: 5, ativo: true, codigos: [{ id: `c-${id}`, codigo }],
});
const arroz = produto('p1', 'Arroz Tipo 1', '789001');
const feijao = produto('p2', 'Feijão Preto', '789002');

const semRede = (): ApiCatalogo => ({
  buscar: vi.fn(async () => { throw new TypeError('Failed to fetch'); }),
  porCodigo: vi.fn(async () => { throw new TypeError('Failed to fetch'); }),
});

describe('catálogo offline', () => {
  it('sincroniza todas as páginas e guarda por usuário e loja', async () => {
    const arm = armazenamentoMemoria();
    const todos = Array.from({ length: 250 }, (_, i) => produto(`p${i}`, `Item ${i}`, `${i}`));
    const api: ApiCatalogo = {
      porCodigo: vi.fn(),
      buscar: vi.fn(async ({ limite = 200, deslocamento = 0 }) => todos.slice(deslocamento, deslocamento + limite)),
    };
    const salvo = await sincronizarCatalogo(api, arm, escopo, () => new Date('2026-12-12T10:00:00Z'));
    expect(salvo.produtos).toHaveLength(250);
    expect((await lerCatalogo(arm, escopo))?.atualizadoEm).toBe('2026-12-12T10:00:00.000Z');
    expect(await lerCatalogo(arm, { ...escopo, usuarioId: 'u-2' })).toBeNull();
    expect(await lerCatalogo(arm, { ...escopo, lojaId: 'loja-2' })).toBeNull();
  });

  it('falha no meio da sincronização preserva o catálogo anterior', async () => {
    const arm = armazenamentoMemoria();
    await sincronizarCatalogo({ porCodigo: vi.fn(), buscar: async () => [arroz] }, arm, escopo);
    await expect(sincronizarCatalogo(semRede(), arm, escopo)).rejects.toThrow();
    expect((await lerCatalogo(arm, escopo))?.produtos).toEqual([arroz]);
  });

  it('sem rede responde pelo catálogo salvo e avisa que veio do aparelho', async () => {
    const arm = armazenamentoMemoria();
    await sincronizarCatalogo({ porCodigo: vi.fn(), buscar: async () => [arroz, feijao] }, arm, escopo, () => new Date('2026-12-12T10:00:00Z'));
    const aviso = vi.fn();
    const cat = catalogoComReserva(semRede(), arm, escopo, aviso);
    expect(await cat.porCodigo('789002')).toEqual(feijao);
    expect(await cat.buscar({ q: 'feijao' })).toEqual([feijao]);
    expect(aviso).toHaveBeenCalledWith('2026-12-12T10:00:00.000Z');
    await expect(cat.porCodigo('000')).rejects.toMatchObject({ status: 404 });
  });

  it('sem rede e sem catálogo salvo explica o que fazer', async () => {
    const cat = catalogoComReserva(semRede(), armazenamentoMemoria(), escopo);
    await expect(cat.porCodigo('1')).rejects.toThrow(/sem catálogo salvo/);
  });

  it('erro da API nunca cai no catálogo salvo', async () => {
    const arm = armazenamentoMemoria();
    await sincronizarCatalogo({ porCodigo: vi.fn(), buscar: async () => [arroz] }, arm, escopo);
    const api: ApiCatalogo = {
      porCodigo: async () => { throw new ErroApi(403, 'ACESSO_NEGADO', 'Sem permissão'); },
      buscar: async () => { throw new ErroApi(401, 'NAO_AUTENTICADO', 'Sessão inválida'); },
    };
    const cat = catalogoComReserva(api, arm, escopo);
    await expect(cat.porCodigo('789001')).rejects.toMatchObject({ status: 403 });
    await expect(cat.buscar({ q: 'arroz' })).rejects.toMatchObject({ status: 401 });
  });

  it('busca local ignora acentos e prioriza código exato', () => {
    expect(buscarLocal([arroz, feijao], 'FEIJAO')).toEqual([feijao]);
    expect(buscarLocal([arroz, feijao], '789001')).toEqual([arroz]);
    expect(buscarLocal([arroz, feijao], '  ')).toEqual([]);
  });
});
