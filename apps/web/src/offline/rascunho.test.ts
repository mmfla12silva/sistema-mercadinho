import { describe, expect, it } from 'vitest';
import { armazenamentoMemoria, chaveEscopo } from './armazenamento';
import { lerRascunhoCarrinho, lerRascunhoContagem, salvarRascunhoCarrinho, salvarRascunhoContagem } from './rascunho';

const escopo = { lojaId: 'loja-1', usuarioId: 'u-1' };

describe('rascunhos locais', () => {
  it('guarda e restaura o carrinho por usuário e loja', async () => {
    const arm = armazenamentoMemoria();
    const carrinho = { itens: [{ produtoId: 'p1', sku: 'A', descricao: 'Arroz', unidade: 'UN' as const, precoCentavos: 2490, quantidadeMilesimos: 2000 }] };
    await salvarRascunhoCarrinho(arm, escopo, carrinho);
    expect(await lerRascunhoCarrinho(arm, escopo)).toEqual(carrinho);
    expect(await lerRascunhoCarrinho(arm, { ...escopo, usuarioId: 'u-2' })).toBeNull();
  });

  it('descarta rascunho corrompido ou inválido em vez de quebrar o PDV', async () => {
    const arm = armazenamentoMemoria({ [chaveEscopo(escopo, 'rascunho-carrinho')]: '{nao-e-json' });
    expect(await lerRascunhoCarrinho(arm, escopo)).toBeNull();
    await arm.gravar(chaveEscopo(escopo, 'rascunho-carrinho'), JSON.stringify({ itens: [{ produtoId: 'p1', precoCentavos: 'x' }] }));
    expect(await lerRascunhoCarrinho(arm, escopo)).toBeNull();
  });

  it('guarda o rascunho de contagem', async () => {
    const arm = armazenamentoMemoria();
    const r = { termo: 'arroz', quantidade: '12', motivo: '', chaveOperacao: 'k1' };
    await salvarRascunhoContagem(arm, escopo, r);
    expect(await lerRascunhoContagem(arm, escopo)).toEqual(r);
  });
});
