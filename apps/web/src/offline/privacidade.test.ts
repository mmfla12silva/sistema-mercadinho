import { describe, expect, it } from 'vitest';
import { armazenamentoMemoria, chaveEscopo, gravarJson } from './armazenamento';
import { CACHES_DERIVADOS, limparDadosLocais, limparEscoposAlheios } from './privacidade';

const ana = { lojaId: 'loja-1', usuarioId: 'ana' };
const beto = { lojaId: 'loja-1', usuarioId: 'beto' };

async function povoar(arm: ReturnType<typeof armazenamentoMemoria>, escopo: typeof ana, filas: { operacoes?: string[]; vendas?: string[] } = {}) {
  for (const nome of CACHES_DERIVADOS) await gravarJson(arm, escopo, nome, { dono: escopo.usuarioId, cliente: 'Maria 529.982.247-25' });
  await gravarJson(arm, escopo, 'fila', { operacoes: (filas.operacoes ?? []).map((estado) => ({ estado })) });
  await gravarJson(arm, escopo, 'fila-vendas', { vendas: (filas.vendas ?? []).map((estado) => ({ estado })), proximoNumero: 1 });
}

describe('privacidade do aparelho: limpeza ao sair ou trocar de usuário', () => {
  it('apaga todos os caches do usuário e as filas sem pendência', async () => {
    const arm = armazenamentoMemoria();
    await povoar(arm, ana, { operacoes: ['ENVIADA'], vendas: ['ENVIADA', 'DESCARTADA'] });
    const r = await limparDadosLocais(arm, ana);
    expect(r.pendencias).toBe(0);
    expect(await arm.chaves()).toEqual([]);
  });

  it('mantém a fila com pendências (só do dono) e apaga o resto', async () => {
    const arm = armazenamentoMemoria();
    await povoar(arm, ana, { operacoes: ['PENDENTE', 'ENVIADA'], vendas: ['CONFLITO'] });
    const r = await limparDadosLocais(arm, ana);
    expect(r.pendencias).toBe(2);
    expect((await arm.chaves()).sort()).toEqual([chaveEscopo(ana, 'fila'), chaveEscopo(ana, 'fila-vendas')].sort());
  });

  it('não perde trabalho quando o formato da fila é desconhecido ou corrompido', async () => {
    const arm = armazenamentoMemoria({ [chaveEscopo(ana, 'fila')]: '{nao-e-json', [chaveEscopo(ana, 'fila-vendas')]: '{"outro":1}' });
    const r = await limparDadosLocais(arm, ana);
    expect(r.pendencias).toBe(2);
    expect(await arm.chaves()).toHaveLength(2);
  });

  it('a troca de usuário limpa os caches de quem não saiu pelo logout e preserva só as pendências dele', async () => {
    const arm = armazenamentoMemoria({ 'mercadinho:v1:sessao': 'token-nao-mexer' });
    await povoar(arm, ana, { vendas: ['PENDENTE'] });
    await povoar(arm, beto);
    const r = await limparEscoposAlheios(arm, beto);
    expect(r.pendencias).toBe(1);
    const chaves = await arm.chaves();
    // nada do Ana é legível pelo Beto além da fila pendente, que continua sob a chave dela
    expect(chaves.filter((c) => c.includes(':ana:')).sort()).toEqual([chaveEscopo(ana, 'fila-vendas')]);
    expect(chaves).toContain(chaveEscopo(beto, 'catalogo'));
    expect(chaves).toContain('mercadinho:v1:sessao');
    for (const nome of CACHES_DERIVADOS) expect(chaves).not.toContain(chaveEscopo(ana, nome));
  });
});
