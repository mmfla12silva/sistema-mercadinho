import { chaveEscopo, gravarJson, lerJson, type Armazenamento, type Escopo } from './armazenamento';
import type { Produto } from '@mercadinho/contracts';
import type { Carrinho } from '../pdv/carrinho';

/** Rascunho de contagem em preenchimento: sobrevive à recarga, por usuário e loja. */
export interface RascunhoContagem {
  termo: string;
  /** Produto escolhido (cópia do catálogo no momento da escolha). */
  produto?: Produto;
  quantidade: string;
  motivo: string;
  /** Chave da operação, gerada uma vez por contagem (mantida mesmo se a página recarregar antes de enviar). */
  chaveOperacao: string;
}

export const lerRascunhoContagem = (arm: Armazenamento, escopo: Escopo) => lerJson<RascunhoContagem>(arm, escopo, 'rascunho-contagem');
export const salvarRascunhoContagem = (arm: Armazenamento, escopo: Escopo, r: RascunhoContagem) =>
  gravarJson(arm, escopo, 'rascunho-contagem', r);
export const removerRascunhoContagem = (arm: Armazenamento, escopo: Escopo) => arm.remover(chaveEscopo(escopo, 'rascunho-contagem'));

export async function lerRascunhoCarrinho(arm: Armazenamento, escopo: Escopo): Promise<Carrinho | null> {
  const salvo = await lerJson<Carrinho>(arm, escopo, 'rascunho-carrinho');
  if (!salvo || !Array.isArray(salvo.itens)) return null;
  const valido = salvo.itens.every(
    (i) =>
      typeof i?.produtoId === 'string' &&
      typeof i.descricao === 'string' &&
      Number.isInteger(i.precoCentavos) &&
      Number.isInteger(i.quantidadeMilesimos) &&
      i.quantidadeMilesimos > 0,
  );
  return valido ? salvo : null;
}
export const salvarRascunhoCarrinho = (arm: Armazenamento, escopo: Escopo, c: Carrinho) => gravarJson(arm, escopo, 'rascunho-carrinho', c);

