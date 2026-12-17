import { ErroApi, type ApuracaoFinanceira, type FluxoCaixa } from '@mercadinho/contracts';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Financeiro, type ServicoFinanceiro } from './Financeiro';
import type { ServicoFechamento } from './Fechamento';

afterEach(cleanup);

const apuracao = (extra: Partial<ApuracaoFinanceira['competencia']> = {}, criterio: ApuracaoFinanceira['criterioCusto'] = 'CUSTO_MEDIO'): ApuracaoFinanceira =>
  ({
    de: '2026-12-01', ate: '2026-12-15', criterioCusto: criterio, custoCompleto: true,
    competencia: {
      vendas: 1000, devolucoes: 50, ajustesReceita: 0, receitaLiquida: 950, custoMercadoria: 600, lucroBruto: 350, margemBrutaPercentual: 36.8,
      taxas: 0, perdas: [], totalPerdas: 0, contribuicao: 350, contribuicaoPercentual: 36.8,
      despesas: [{ chave: 'ALUGUEL', descricao: 'Aluguel', valor: 200 }], totalDespesas: 200, resultado: 150, ...extra,
    },
    caixa: { vendasDinheiro: 400, devolucoesDinheiro: 0, recebimentos: 100, estornosRecebimentos: 0, pagamentos: 200, estornosPagamentos: 0, entradas: 500, saidas: 200, saldoMovimento: 300 },
    conferencias: [], pendencias: [], produtos: [], ajustes: [], semDivergencias: true, aptoParaFechar: true,
  }) as ApuracaoFinanceira;

const fluxo: FluxoCaixa = {
  de: '2026-12-01', ate: '2026-12-15', hoje: '2026-12-15',
  dias: [{ data: '2026-12-10', pago: 200, estornado: 0, saidaRealizada: 200, saidaPrevista: 0 }],
  totais: { pago: 200, estornado: 0, saidaRealizada: 200, saidaPrevista: 80, saidaProjetada: 280, vencidoAntesDoPeriodo: 0 },
};

const servico = (a: ServicoFinanceiro['apurar'], f: ServicoFinanceiro['fluxoCaixa'] = vi.fn(async () => fluxo)): ServicoFinanceiro => ({ apurar: a, fluxoCaixa: f });

describe('Financeiro', () => {
  it('mostra competência e caixa separados, despesas por categoria e saídas por dia', async () => {
    render(<Financeiro servico={servico(vi.fn(async () => apuracao()))} />);
    expect(await screen.findByRole('region', { name: 'Resultado por competência' })).toBeTruthy();
    expect(screen.getByRole('region', { name: 'Resultado por competência' }).textContent).toMatch(/Resultado gerencial.*150,00/);
    expect(screen.getByRole('region', { name: 'Fluxo realizado de caixa' }).textContent).toMatch(/Saldo do movimento.*300,00/);
    expect(screen.getByRole('region', { name: 'Despesas por categoria' }).textContent).toMatch(/Aluguel/);
    expect(screen.getByRole('region', { name: 'Saídas por dia' }).textContent).toMatch(/10\/12\/2026/);
  });

  it('sem fonte de custo não inventa resultado: informa "Indisponível" e o motivo', async () => {
    render(<Financeiro servico={servico(vi.fn(async () => apuracao({ custoMercadoria: null, lucroBruto: null, resultado: null }, null)))} />);
    await screen.findByRole('region', { name: 'Resultado por competência' });
    const texto = screen.getByRole('region', { name: 'Resultado por competência' }).textContent ?? '';
    expect(texto).toMatch(/Resultado gerencial\s*Indisponível/);
    expect(screen.getByText(/Fonte de custo indisponível/)).toBeTruthy();
  });

  it('erro de acesso é recuperável e a consulta é repetida', async () => {
    const apurar = vi.fn().mockRejectedValueOnce(new ErroApi(403, 'ACESSO_NEGADO', 'Sem permissão para o financeiro.')).mockResolvedValue(apuracao());
    render(<Financeiro servico={servico(apurar)} />);
    expect((await screen.findByRole('alert')).textContent).toMatch(/Sem permissão para o financeiro/);
    fireEvent.click(screen.getByRole('button', { name: 'Tentar de novo' }));
    await screen.findByRole('region', { name: 'Resultado por competência' });
    expect(apurar).toHaveBeenCalledTimes(2);
  });

  it('recusa período invertido sem consultar e envia o período escolhido', async () => {
    const apurar = vi.fn(async () => apuracao());
    render(<Financeiro servico={servico(apurar)} />);
    await screen.findByRole('region', { name: 'Resultado por competência' });
    fireEvent.change(screen.getByLabelText('De'), { target: { value: '2026-12-10' } });
    fireEvent.change(screen.getByLabelText('Até'), { target: { value: '2026-12-01' } });
    fireEvent.submit(screen.getByRole('form', { name: 'Período do financeiro' }));
    expect(screen.getByRole('alert').textContent).toMatch(/anterior à inicial/);
    expect(apurar).toHaveBeenCalledTimes(1);
    fireEvent.change(screen.getByLabelText('Até'), { target: { value: '2026-12-12' } });
    fireEvent.submit(screen.getByRole('form', { name: 'Período do financeiro' }));
    await waitFor(() => expect(apurar).toHaveBeenLastCalledWith('2026-12-10', '2026-12-12'));
  });

  it('ação do fechamento recarrega a apuração sem fechar o detalhe nem apagar o aviso', async () => {
    const apurar = vi.fn(async () => apuracao());
    const fechamento: ServicoFechamento = {
      politicaCusto: vi.fn(async () => ({ criterioCusto: 'CUSTO_MEDIO' as const, atualizadoPor: 'u1', atualizadoEm: 'x' })),
      definirCriterioCusto: vi.fn(),
      classesDeDespesa: vi.fn(async () => []),
      classificarDespesa: vi.fn(async (categoria, classe) => ({ categoria, classe, atualizadoPor: 'u1', atualizadoEm: 'x' })),
      fechar: vi.fn(),
      fechamentos: vi.fn(async () => []),
      fechamento: vi.fn(),
      reabrir: vi.fn(),
      ajustar: vi.fn(),
    };
    render(<Financeiro servico={{ ...servico(apurar), fechamento }} permissoes={{ fechar: true, reabrir: true, classificar: true }} />);
    await screen.findByRole('region', { name: 'Fechamento do período' });
    fireEvent.change(screen.getByLabelText(/Categoria \(vazio/), { target: { value: 'energia' } });
    fireEvent.submit(screen.getByRole('form', { name: 'Classificar categoria de despesa' }));
    await waitFor(() => expect(apurar).toHaveBeenCalledTimes(2));
    expect(await screen.findByText(/Categoria energia classificada/)).toBeTruthy();
    expect(screen.getByRole('region', { name: 'Fechamento do período' })).toBeTruthy();
  });
});
