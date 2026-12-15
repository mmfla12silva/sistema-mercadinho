import type {
  AlertasEstoque,
  ApuracaoFinanceira,
  FaixasAtrasoReceber,
  FluxoCaixa,
  RelatorioFechamentos,
  RelatorioOrigem,
  RelatorioVendas,
} from '@mercadinho/contracts';

/** Forma comum a todos os relatórios de origem: um resumo e tabelas. A tela só sabe desenhar isto. */
export interface RelatorioMontado {
  titulo: string;
  /** Quando o relatório mostra a posição de hoje em vez de filtrar pelo período do painel. */
  semPeriodo?: string;
  resumo: { rotulo: string; valor: string }[];
  tabelas: { titulo: string; colunas: string[]; linhas: string[][]; vazio: string }[];
}

/** Fontes consultadas pelos relatórios de origem; cada uma é o mesmo cliente HTTP dos relatórios da API. */
export interface FontesOrigem {
  vendas: (de: string, ate: string) => Promise<RelatorioVendas>;
  fechamentos: (de: string, ate: string) => Promise<RelatorioFechamentos>;
  apuracao: (de: string, ate: string) => Promise<ApuracaoFinanceira>;
  alertasEstoque: () => Promise<AlertasEstoque>;
  fluxoPagar: (de: string, ate: string) => Promise<FluxoCaixa>;
  faixasReceber: () => Promise<FaixasAtrasoReceber>;
}

export const reais = (v: number | null | undefined) =>
  v === null || v === undefined ? '—' : v.toLocaleString('pt-BR', { style: 'currency', currency: 'BRL' });
const data = (iso: string | null | undefined) => (iso ? iso.split('-').reverse().join('/') : '—');
const dataHora = (iso: string) => new Date(iso).toLocaleString('pt-BR', { dateStyle: 'short', timeStyle: 'short' });
const numero = (v: number) => v.toLocaleString('pt-BR', { maximumFractionDigits: 3 });
const MEIOS: Record<string, string> = { DINHEIRO: 'Dinheiro', PIX: 'Pix', CARTAO_DEBITO: 'Cartão de débito', CARTAO_CREDITO: 'Cartão de crédito' };

export const NOME_RELATORIO: Record<RelatorioOrigem, string> = {
  VENDAS: 'Relatório de vendas',
  FECHAMENTOS: 'Fechamentos de turno',
  APURACAO: 'Apuração financeira e margem',
  ALERTAS_ESTOQUE: 'Alertas de estoque',
  CONTAS_PAGAR: 'Contas a pagar (fluxo de caixa)',
  CONTAS_RECEBER: 'Contas a receber (faixas de atraso)',
};

/** Posição de hoje: o período do painel é preservado ao voltar, mas não filtra este relatório. */
export const SEM_PERIODO: Partial<Record<RelatorioOrigem, string>> = {
  ALERTAS_ESTOQUE: 'Este relatório mostra a posição de hoje; o período do painel não o filtra.',
  CONTAS_RECEBER: 'Este relatório mostra a posição de hoje; o período do painel não o filtra.',
};

export async function carregarOrigem(origem: RelatorioOrigem, de: string, ate: string, f: FontesOrigem): Promise<RelatorioMontado> {
  switch (origem) {
    case 'VENDAS': {
      const r = await f.vendas(de, ate);
      return {
        titulo: NOME_RELATORIO.VENDAS,
        resumo: [
          { rotulo: 'Vendas', valor: String(r.totais.quantidadeVendas) },
          { rotulo: 'Vendido', valor: reais(r.totais.vendido) },
          { rotulo: 'Devolvido e cancelado', valor: reais(r.totais.devolvido) },
          { rotulo: 'Vendas líquidas', valor: reais(r.totais.liquido) },
        ],
        tabelas: [
          {
            titulo: 'Por meio de pagamento',
            colunas: ['Meio', 'Recebido', 'Restituído', 'Líquido'],
            linhas: r.porMeio.map((m) => [MEIOS[m.meio] ?? m.meio, reais(m.recebido), reais(m.restituido), reais(m.liquido)]),
            vazio: 'Sem pagamentos no período.',
          },
          {
            titulo: 'Por dia',
            colunas: ['Dia', 'Vendas', 'Vendido', 'Devolvido', 'Líquido'],
            linhas: r.porDia.map((d) => [data(d.dia), String(d.quantidadeVendas), reais(d.vendido), reais(d.devolvido), reais(d.liquido)]),
            vazio: 'Nenhuma venda ou devolução no período.',
          },
        ],
      };
    }
    case 'FECHAMENTOS': {
      const r = await f.fechamentos(de, ate);
      return {
        titulo: NOME_RELATORIO.FECHAMENTOS,
        resumo: [
          { rotulo: 'Turnos fechados', valor: String(r.totais.quantidade) },
          { rotulo: 'Turnos ainda abertos', valor: String(r.turnosAbertos) },
          { rotulo: 'Esperado', valor: reais(r.totais.esperado) },
          { rotulo: 'Contado', valor: reais(r.totais.contado) },
          { rotulo: 'Diferença', valor: reais(r.totais.diferenca) },
        ],
        tabelas: [
          {
            titulo: 'Fechamentos',
            colunas: ['Fechado em', 'Terminal', 'Operador', 'Esperado', 'Contado', 'Diferença'],
            linhas: r.fechamentos.map((x) => [dataHora(x.fechadoEm), x.terminal, x.operador, reais(x.esperado), reais(x.contado), reais(x.diferenca)]),
            vazio: 'Nenhum turno fechado no período.',
          },
        ],
      };
    }
    case 'APURACAO': {
      const r = await f.apuracao(de, ate);
      return {
        titulo: NOME_RELATORIO.APURACAO,
        resumo: [
          { rotulo: 'Vendas', valor: reais(r.competencia.vendas) },
          { rotulo: 'Devoluções', valor: reais(r.competencia.devolucoes) },
          { rotulo: 'Receita líquida', valor: reais(r.competencia.receitaLiquida) },
          { rotulo: 'Custo da mercadoria', valor: r.competencia.custoMercadoria === null ? 'Critério de custo não definido' : reais(r.competencia.custoMercadoria) },
          {
            rotulo: 'Margem bruta',
            valor: r.competencia.margemBrutaPercentual === null ? 'Indisponível' : `${r.competencia.margemBrutaPercentual.toLocaleString('pt-BR', { maximumFractionDigits: 2 })}%`,
          },
          { rotulo: 'Entradas de caixa', valor: reais(r.caixa.entradas) },
          { rotulo: 'Saídas de caixa', valor: reais(r.caixa.saidas) },
        ],
        tabelas: [
          {
            titulo: 'Conferências entre as fontes',
            colunas: ['Conferência', 'Esperado', 'Apurado', 'Diferença'],
            linhas: r.conferencias.map((c) => [c.descricao, reais(c.esperado), reais(c.apurado), reais(c.diferenca)]),
            vazio: 'Sem conferências.',
          },
        ],
      };
    }
    case 'ALERTAS_ESTOQUE': {
      const r = await f.alertasEstoque();
      const lote = (l: AlertasEstoque['vencidos'][number]) => [l.sku, l.descricao, l.lote ?? '—', data(l.validade), numero(l.quantidade)];
      return {
        titulo: NOME_RELATORIO.ALERTAS_ESTOQUE,
        semPeriodo: SEM_PERIODO.ALERTAS_ESTOQUE,
        resumo: [
          { rotulo: 'Posição em', valor: data(r.dataBase) },
          { rotulo: 'Dias de alerta de validade', valor: String(r.diasAlerta) },
        ],
        tabelas: [
          {
            titulo: 'Abaixo do estoque mínimo',
            colunas: ['SKU', 'Produto', 'Saldo', 'Mínimo', 'Falta', 'A receber'],
            linhas: r.abaixoDoMinimo.map((i) => [i.sku, i.descricao, numero(i.saldo), numero(i.estoqueMinimo), numero(i.falta), numero(i.aReceber)]),
            vazio: 'Nenhum produto abaixo do mínimo.',
          },
          { titulo: 'Lotes vencidos', colunas: ['SKU', 'Produto', 'Lote', 'Validade', 'Quantidade'], linhas: r.vencidos.map(lote), vazio: 'Nenhum lote vencido com saldo.' },
          { titulo: 'Lotes a vencer', colunas: ['SKU', 'Produto', 'Lote', 'Validade', 'Quantidade'], linhas: r.aVencer.map(lote), vazio: 'Nenhum lote a vencer no prazo de alerta.' },
        ],
      };
    }
    case 'CONTAS_PAGAR': {
      const r = await f.fluxoPagar(de, ate);
      return {
        titulo: NOME_RELATORIO.CONTAS_PAGAR,
        resumo: [
          { rotulo: 'Pago no período', valor: reais(r.totais.pago) },
          { rotulo: 'Estornado', valor: reais(r.totais.estornado) },
          { rotulo: 'Previsto a vencer no período', valor: reais(r.totais.saidaPrevista) },
          { rotulo: 'Vencido antes do período', valor: reais(r.totais.vencidoAntesDoPeriodo) },
        ],
        tabelas: [
          {
            titulo: 'Saídas por dia',
            colunas: ['Dia', 'Realizado', 'Previsto'],
            linhas: r.dias.map((d) => [data(d.data), reais(d.saidaRealizada), reais(d.saidaPrevista)]),
            vazio: 'Sem pagamentos nem vencimentos no período.',
          },
        ],
      };
    }
    case 'CONTAS_RECEBER': {
      const r = await f.faixasReceber();
      return {
        titulo: NOME_RELATORIO.CONTAS_RECEBER,
        semPeriodo: SEM_PERIODO.CONTAS_RECEBER,
        resumo: [
          { rotulo: 'Saldo a receber', valor: reais(r.saldoTotal) },
          { rotulo: 'Saldo vencido', valor: reais(r.saldoVencido) },
          { rotulo: 'Posição em', valor: data(r.hoje) },
        ],
        tabelas: [
          {
            titulo: 'Por faixa de atraso',
            colunas: ['Faixa', 'Parcelas', 'Saldo'],
            linhas: r.faixas.map((x) => [x.descricao, String(x.parcelas), reais(x.saldo)]),
            vazio: 'Sem parcelas em aberto.',
          },
        ],
      };
    }
  }
}
