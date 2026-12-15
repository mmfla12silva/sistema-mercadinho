import type { ElegibilidadeDevolucao, ElegibilidadeItem, MeioPagamento } from '@mercadinho/contracts';
import { MILESIMOS, paraCentavos } from './dinheiro';

/**
 * Prévia da devolução (PDV-03). A API é quem decide: estas contas só mostram ao operador o que ela vai calcular, com a
 * mesma regra (valor proporcional ao total do item, meio centavo para cima, e a última unidade leva o resto).
 * Tudo em centavos e milésimos inteiros.
 */

const divisaoArredondada = (numerador: number, denominador: number): number =>
  Math.floor((2 * numerador + denominador) / (2 * denominador));

/** Valor em centavos de devolver `quantidadeMilesimos` do item, depois do que já foi devolvido. */
export function valorDevolucaoItem(item: ElegibilidadeItem, quantidadeMilesimos: number): number {
  const vendida = Math.round(item.quantidade * MILESIMOS);
  const acumulada = Math.round(item.quantidadeDevolvida * MILESIMOS) + quantidadeMilesimos;
  const total = paraCentavos(item.total);
  const valorAcumulado = acumulada === vendida ? total : divisaoArredondada(total * acumulada, vendida);
  return valorAcumulado - paraCentavos(item.valorDevolvido);
}

export interface PreviaDevolucao {
  /** Valor devolvido pelos itens escolhidos. */
  valorTotal: number;
  /** Venda com fiado: parte que baixa o saldo em aberto antes de haver excedente. */
  abatimento: number;
  /** O que deve ser restituído ao cliente (a soma das restituições tem de ser exatamente isto). */
  aRestituir: number;
  /** Há excedente de fiado e a loja ainda não aprovou a política: a API recusa sem efeito. */
  semPoliticaDoExcedente: boolean;
}

export function previaDevolucao(
  elegibilidade: ElegibilidadeDevolucao,
  quantidades: ReadonlyMap<string, number>,
): PreviaDevolucao {
  let valorTotal = 0;
  for (const item of elegibilidade.itens) {
    const q = quantidades.get(item.vendaItemId) ?? 0;
    if (q > 0) valorTotal += valorDevolucaoItem(item, q);
  }
  const saldo = elegibilidade.saldoFiadoEmAberto;
  const abatimento = saldo == null ? 0 : Math.min(valorTotal, paraCentavos(saldo));
  const aRestituir = valorTotal - abatimento;
  return {
    valorTotal,
    abatimento,
    aRestituir,
    semPoliticaDoExcedente: saldo != null && aRestituir > 0 && !elegibilidade.politicaExcedenteFiado,
  };
}

const ORDEM_MEIOS: MeioPagamento[] = ['DINHEIRO', 'PIX', 'CARTAO_DEBITO', 'CARTAO_CREDITO'];

/** Sugestão de restituição: dinheiro primeiro, depois os demais meios, sem passar do elegível de cada um. */
export function sugerirRestituicao(elegibilidade: ElegibilidadeDevolucao, aRestituir: number): Map<MeioPagamento, number> {
  const sugestao = new Map<MeioPagamento, number>();
  let falta = aRestituir;
  for (const meio of ORDEM_MEIOS) {
    if (falta <= 0) break;
    const elegivel = paraCentavos(elegibilidade.meios.find((m) => m.meio === meio)?.elegivel ?? 0);
    const parte = Math.min(falta, elegivel);
    if (parte > 0) {
      sugestao.set(meio, parte);
      falta -= parte;
    }
  }
  return sugestao;
}

export const exigeReferencia = (meio: MeioPagamento): boolean => meio !== 'DINHEIRO';
