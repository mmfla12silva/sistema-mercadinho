/**
 * Dashboard gerencial por loja (REL-02). Tipos da resposta de `GET /api/v1/lojas/{lojaId}/dashboard` e regras puras de
 * apresentação compartilhadas pelos canais. Cada indicador traz a fórmula, a fonte e a referência de data: o painel não
 * calcula nada, só exibe o que a API leu da mesma fonte do relatório de origem.
 */

/**
 * `DISPONIVEL`: há valor. `SEM_DADOS`: a fonte respondeu, mas não há movimento ou cadastro que gere o número (não é zero).
 * `INDISPONIVEL`: a fonte não respondeu ou depende de uma definição da loja que não existe (ex.: critério de custo).
 */
export type EstadoIndicador = 'DISPONIVEL' | 'SEM_DADOS' | 'INDISPONIVEL';

export type UnidadeIndicador = 'MOEDA' | 'QUANTIDADE' | 'PERCENTUAL';

export type GrupoIndicador = 'VENDAS' | 'CAIXA' | 'ESTOQUE' | 'FINANCEIRO';

/** Relatório de origem de um indicador; o cliente reaplica o período do painel ao abri-lo. */
export type RelatorioOrigem = 'VENDAS' | 'FECHAMENTOS' | 'APURACAO' | 'ALERTAS_ESTOQUE' | 'CONTAS_PAGAR' | 'CONTAS_RECEBER';

export interface IndicadorDashboard {
  chave: string;
  grupo: GrupoIndicador;
  rotulo: string;
  unidade: UnidadeIndicador;
  /** Nulo quando o estado não é DISPONIVEL. */
  valor: number | null;
  estado: EstadoIndicador;
  mensagem: string;
  formula: string;
  fonte: string;
  /** A que data ou período o número se refere (período filtrado ou posição no momento da consulta). */
  referencia: string;
  origem: { relatorio: RelatorioOrigem; rotulo: string };
}

export interface ConferenciaDashboard {
  codigo: string;
  descricao: string;
  esperado: number;
  apurado: number;
  /** esperado - apurado; zero quando as fontes concordam. */
  diferenca: number;
}

export interface DashboardGerencial {
  lojaId: string;
  periodo: { de: string; ate: string; fuso: string };
  /** Momento (ISO) em que a API leu as fontes. */
  atualizadoEm: string;
  indicadores: IndicadorDashboard[];
  detalhes: {
    estoqueBaixo: { produtoId: string; sku: string; descricao: string; saldo: number; estoqueMinimo: number; falta: number }[];
    vencidos: DetalheVencimento[];
    aVencer: DetalheVencimento[];
  };
  conferencias: ConferenciaDashboard[];
}

export interface DetalheVencimento {
  loteId: string;
  sku: string;
  descricao: string;
  lote: string | null;
  validade: string | null;
  quantidade: number;
  diasParaVencer: number | null;
}

/** Depois deste tempo sem atualizar, os números são mostrados como desatualizados. */
export const LIMITE_DESATUALIZADO_MS = 5 * 60 * 1000;

/** `DESATUALIZADO` não vem da API: é o cliente que sabe há quanto tempo o número foi lido. */
export function frescorDoPainel(atualizadoEm: string | null | undefined, agora: number = Date.now()): 'ATUAL' | 'DESATUALIZADO' | 'NUNCA' {
  if (!atualizadoEm) return 'NUNCA';
  const lido = Date.parse(atualizadoEm);
  if (Number.isNaN(lido)) return 'NUNCA';
  return agora - lido > LIMITE_DESATUALIZADO_MS ? 'DESATUALIZADO' : 'ATUAL';
}

/** Divergências entre fontes: o painel as destaca; só diferença maior que meio centavo conta. */
export function conferenciasDivergentes(conferencias: readonly ConferenciaDashboard[]): ConferenciaDashboard[] {
  return conferencias.filter((c) => Math.abs(c.diferenca) >= 0.005);
}

/** Valor do indicador em texto pt-BR; nulo quando não há valor a exibir (a tela mostra o estado no lugar). */
export function formatarIndicador(i: Pick<IndicadorDashboard, 'valor' | 'unidade'>): string | null {
  if (i.valor === null || i.valor === undefined) return null;
  if (i.unidade === 'MOEDA') return i.valor.toLocaleString('pt-BR', { style: 'currency', currency: 'BRL' });
  if (i.unidade === 'PERCENTUAL') return `${i.valor.toLocaleString('pt-BR', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}%`;
  return i.valor.toLocaleString('pt-BR', { maximumFractionDigits: 3 });
}
