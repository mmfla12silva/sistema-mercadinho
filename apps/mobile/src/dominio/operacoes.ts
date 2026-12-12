import type { AjusteEstoque, NovoAjusteEstoque, NovoRecebimento, Produto, Recebimento } from '@mercadinho/contracts';
import type { Enviar, NovaOperacao } from './fila';

export const MOTIVO_PADRAO_CONTAGEM = 'Contagem de estoque pelo app';

/** Subconjunto de clienteEstoque usado no envio. */
export interface ApiEstoque {
  registrarAjuste(ajuste: NovoAjusteEstoque): Promise<AjusteEstoque>;
  receber(recebimento: NovoRecebimento): Promise<Recebimento>;
}

export function novaContagem(chaveOperacao: string, produto: Produto, quantidade: number, motivo: string): NovaOperacao {
  return {
    tipo: 'CONTAGEM',
    descricao: `Contagem de ${produto.descricao}: ${quantidade} ${produto.unidade}`,
    dados: { chaveOperacao, tipo: 'CONTAGEM', produtoId: produto.id, quantidade, motivo: motivo.trim() || MOTIVO_PADRAO_CONTAGEM },
  };
}

export function novoRecebimento(
  chaveOperacao: string,
  produto: Produto,
  quantidade: number,
  custoUnitario: number,
  documentoRef?: string,
): NovaOperacao {
  return {
    tipo: 'RECEBIMENTO',
    descricao: `Recebimento de ${produto.descricao}: ${quantidade} ${produto.unidade}`,
    dados: {
      chaveOperacao,
      documentoRef: documentoRef?.trim() || undefined,
      itens: [{ produtoId: produto.id, quantidade, custoUnitario }],
    },
  };
}

const brl = (n: number) => n.toLocaleString('pt-BR', { maximumFractionDigits: 3 });

/** Monta o `Enviar` da fila a partir do cliente de estoque; o texto devolvido é o retorno mostrado ao usuário. */
export function enviadorEstoque(api: ApiEstoque): Enviar {
  return async (op) => {
    if (op.tipo === 'CONTAGEM') {
      const r = await api.registrarAjuste(op.dados);
      return r.status === 'SEM_DIVERGENCIA'
        ? `Sem divergência (saldo ${brl(r.saldoSistema)})`
        : `Divergência ${r.variacao > 0 ? '+' : ''}${brl(r.variacao)} (sistema ${brl(r.saldoSistema)}), aguardando aprovação`;
    }
    const r = await api.receber(op.dados);
    return `Recebimento confirmado${r.documentoRef ? ` (${r.documentoRef})` : ''}`;
  };
}
