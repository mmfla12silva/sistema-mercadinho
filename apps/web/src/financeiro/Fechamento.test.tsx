import { ErroApi, type ApuracaoFinanceira, type FechamentoFinanceiro, type ResumoFechamento } from '@mercadinho/contracts';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Fechamento, type PermissoesFechamento, type ServicoFechamento } from './Fechamento';

afterEach(cleanup);

const apuracao = (extra: Partial<ApuracaoFinanceira> = {}): ApuracaoFinanceira =>
  ({
    de: '2026-12-01', ate: '2026-12-15', criterioCusto: 'CUSTO_MEDIO', custoCompleto: true,
    competencia: {} as ApuracaoFinanceira['competencia'], caixa: {} as ApuracaoFinanceira['caixa'],
    conferencias: [
      { codigo: 'CAIXA_VENDAS', descricao: 'Vendas contra o caixa', esperado: 1000, apurado: 1000, diferenca: 0 },
      { codigo: 'COMPRAS_OBRIGACOES', descricao: 'Compras contra obrigações', esperado: 500, apurado: 450, diferenca: 50 },
    ],
    pendencias: [], produtos: [], ajustes: [], semDivergencias: false, aptoParaFechar: false, ...extra,
  }) as ApuracaoFinanceira;

const todas: PermissoesFechamento = { fechar: true, reabrir: true, classificar: true };

const resumo = (numero: number, extra: Partial<ResumoFechamento> = {}): ResumoFechamento => ({
  id: `f${numero}`, numero, de: '2026-11-01', ate: '2026-11-30', status: 'FECHADO', criterioCusto: 'CUSTO_MEDIO', divergenciasAceitas: false,
  receitaLiquida: 900, custoMercadoria: 500, lucroBruto: 400, resultado: 250, fechadoEm: '2026-12-01T10:00:00Z', reabertoEm: null, ...extra,
});

const completo = (numero: number, extra: Partial<FechamentoFinanceiro> = {}): FechamentoFinanceiro =>
  ({
    ...resumo(numero), justificativa: 'Fechamento de novembro conferido', fechadoPor: 'u1', reabertoPor: null, reaberturaJustificativa: null,
    apuracao: apuracao(), ajustes: [], ...extra,
  }) as FechamentoFinanceiro;

function servico(extra: Partial<ServicoFechamento> = {}): ServicoFechamento {
  return {
    politicaCusto: vi.fn(async () => ({ criterioCusto: 'CUSTO_MEDIO' as const, atualizadoPor: 'u1', atualizadoEm: '2026-12-01T10:00:00Z' })),
    definirCriterioCusto: vi.fn(async (c) => ({ criterioCusto: c, atualizadoPor: 'u1', atualizadoEm: '2026-12-16T10:00:00Z' })),
    classesDeDespesa: vi.fn(async () => [{ categoria: 'aluguel', classe: 'ADMINISTRATIVA' as const, atualizadoPor: 'u1', atualizadoEm: '2026-12-01T10:00:00Z' }]),
    classificarDespesa: vi.fn(async (categoria, classe) => ({ categoria, classe, atualizadoPor: 'u1', atualizadoEm: '2026-12-16T10:00:00Z' })),
    fechar: vi.fn(async () => completo(2, { de: '2026-12-01', ate: '2026-12-15' })),
    fechamentos: vi.fn(async () => [resumo(1), resumo(2, { de: '2026-12-01', ate: '2026-12-15' })]),
    fechamento: vi.fn(async (id: string) => completo(id === 'f2' ? 2 : 1)),
    reabrir: vi.fn(async () => completo(2, { status: 'REABERTO' })),
    ajustar: vi.fn(async () => ({})),
    ...extra,
  };
}

function montar(s: ServicoFechamento, a = apuracao(), p: PermissoesFechamento = todas, aoMudar = vi.fn()) {
  render(<Fechamento servico={s} apuracao={a} permissoes={p} aoMudar={aoMudar} />);
  return aoMudar;
}

const preencher = (rotulo: string | RegExp, valor: string) => fireEvent.change(screen.getByLabelText(rotulo), { target: { value: valor } });
const form = (nome: string) => screen.getByRole('form', { name: nome });

describe('Fechamento: conferências, critério e histórico', () => {
  it('mostra as conferências com a diferença, o critério de custo e o histórico', async () => {
    montar(servico());
    const conf = screen.getByRole('region', { name: 'Conferências do período' });
    expect(conf.textContent).toMatch(/✔ Vendas contra o caixa/);
    expect(conf.textContent).toMatch(/✖ Compras contra obrigações.*50,00/);
    expect(conf.textContent).toMatch(/diferença em alguma conferência/);
    expect((await screen.findByRole('region', { name: 'Critério de custo' })).textContent).toMatch(/Margem calculada por Custo médio/);
    const hist = await screen.findByRole('region', { name: 'Fechamentos anteriores' });
    expect(hist.textContent).toMatch(/01\/11\/2026 a 30\/11\/2026/);
    expect(hist.textContent).toMatch(/Fechado/);
  });

  it('sem critério de custo avisa e define o critério pela tela', async () => {
    const s = servico({ politicaCusto: vi.fn(async () => ({ criterioCusto: null, atualizadoPor: null, atualizadoEm: null })) });
    const aoMudar = montar(s, apuracao({ criterioCusto: null }));
    expect(await screen.findByText(/Critério de custo não definido/)).toBeTruthy();
    fireEvent.change(screen.getByLabelText('Critério'), { target: { value: 'ULTIMA_COMPRA' } });
    fireEvent.submit(form('Definir critério de custo'));
    await screen.findByText(/Critério de custo definido: Custo da última compra/);
    expect(s.definirCriterioCusto).toHaveBeenCalledWith('ULTIMA_COMPRA');
    expect(aoMudar).toHaveBeenCalled();
  });

  it('perfil só de consulta vê tudo, mas nenhum formulário de ação', async () => {
    montar(servico(), apuracao(), { fechar: false, reabrir: false, classificar: false });
    await screen.findByRole('region', { name: 'Fechamentos anteriores' });
    expect(screen.queryByRole('form', { name: 'Fechar período' })).toBeNull();
    expect(screen.queryByRole('form', { name: 'Definir critério de custo' })).toBeNull();
    expect(screen.queryByRole('form', { name: 'Classificar categoria de despesa' })).toBeNull();
    fireEvent.click(await screen.findByRole('button', { name: 'Ver fechamento 2' }));
    await screen.findByRole('region', { name: 'Fechamento 2' });
    expect(screen.queryByRole('form', { name: 'Reabrir fechamento' })).toBeNull();
    expect(screen.queryByRole('form', { name: 'Lançar ajuste' })).toBeNull();
  });
});

describe('Fechamento: classificar despesas', () => {
  it('lista as classes e classifica uma categoria nova', async () => {
    const s = servico();
    montar(s);
    expect((await screen.findByRole('list', { name: 'Categorias classificadas' })).textContent).toMatch(/aluguel: Administrativa/);
    preencher(/Categoria \(vazio/, 'energia');
    fireEvent.change(screen.getByLabelText('Classe'), { target: { value: 'OPERACIONAL' } });
    fireEvent.submit(form('Classificar categoria de despesa'));
    await screen.findByText(/Categoria energia classificada/);
    expect(s.classificarDespesa).toHaveBeenCalledWith('energia', 'OPERACIONAL');
  });

  it('categoria vazia vale para despesa sem categoria e o erro da API aparece', async () => {
    const classificarDespesa = vi.fn().mockRejectedValueOnce(new ErroApi(403, 'ACESSO_NEGADO', 'Sem permissão para classificar.')).mockResolvedValue({ categoria: '', classe: 'OUTRA', atualizadoPor: 'u1', atualizadoEm: 'x' });
    montar(servico({ classificarDespesa }));
    await screen.findByRole('list', { name: 'Categorias classificadas' });
    fireEvent.submit(form('Classificar categoria de despesa'));
    expect((await screen.findByText(/Sem permissão para classificar/)).textContent).toMatch(/✖/);
    fireEvent.submit(form('Classificar categoria de despesa'));
    await screen.findByText(/Categoria \(sem categoria\) classificada/);
    expect(classificarDespesa).toHaveBeenLastCalledWith('', 'OPERACIONAL');
  });
});

describe('Fechamento: fechar o período', () => {
  it('recusa justificativa curta e exige aceitar as divergências antes de chamar a API', async () => {
    const s = servico();
    montar(s);
    await screen.findByRole('region', { name: 'Fechamentos anteriores' });
    preencher(/Justificativa do fechamento/, 'curta');
    fireEvent.submit(form('Fechar período'));
    expect(screen.getByText(/de 10 a 300 caracteres\./).tagName).toBe('P');
    preencher(/Justificativa do fechamento/, 'Compra sem nota lançada, confirmada com o fornecedor');
    fireEvent.submit(form('Fechar período'));
    expect(within(form('Fechar período')).getByRole('alert').textContent).toMatch(/aceita as divergências/);
    expect(s.fechar).not.toHaveBeenCalled();
  });

  it('fecha com divergência aceita, envia o período e a justificativa e avisa a tela', async () => {
    const s = servico();
    const aoMudar = montar(s);
    await screen.findByRole('region', { name: 'Fechamentos anteriores' });
    preencher(/Justificativa do fechamento/, 'Compra sem nota lançada, confirmada com o fornecedor');
    fireEvent.click(screen.getByLabelText(/Aceitar as divergências/));
    fireEvent.submit(form('Fechar período'));
    await screen.findByText(/Período de 01\/12\/2026 a 15\/12\/2026 fechado \(fechamento 2\)/);
    expect(s.fechar).toHaveBeenCalledWith(
      expect.objectContaining({ de: '2026-12-01', ate: '2026-12-15', justificativa: 'Compra sem nota lançada, confirmada com o fornecedor', aceitarDivergencias: true }),
    );
    expect(aoMudar).toHaveBeenCalled();
  });

  it('sem divergência não pede aceite e não envia aceitarDivergencias', async () => {
    const s = servico();
    montar(s, apuracao({ semDivergencias: true, aptoParaFechar: true, conferencias: [] }));
    await screen.findByRole('region', { name: 'Fechamentos anteriores' });
    expect(screen.queryByLabelText(/Aceitar as divergências/)).toBeNull();
    preencher(/Justificativa do fechamento/, 'Período conferido sem diferenças');
    fireEvent.submit(form('Fechar período'));
    await waitFor(() => expect(s.fechar).toHaveBeenCalledTimes(1));
    expect((s.fechar as ReturnType<typeof vi.fn>).mock.calls[0]?.[0]).not.toHaveProperty('aceitarDivergencias');
  });

  it('pendência ou falta de critério bloqueia o botão e nada é enviado', async () => {
    const s = servico();
    montar(s, apuracao({ pendencias: [{ codigo: 'DESPESAS_NAO_CLASSIFICADAS', mensagem: 'Classifique as categorias: energia.' }] }));
    await screen.findByRole('region', { name: 'Fechamentos anteriores' });
    expect((screen.getByRole('button', { name: 'Fechar período' }) as HTMLButtonElement).disabled).toBe(true);
    expect(screen.getByText(/Resolva as pendências do período/)).toBeTruthy();
    cleanup();
    montar(servico({ politicaCusto: vi.fn(async () => ({ criterioCusto: null, atualizadoPor: null, atualizadoEm: null })) }), apuracao({ criterioCusto: null }));
    await screen.findByText(/Critério de custo não definido/);
    expect((screen.getByRole('button', { name: 'Fechar período' }) as HTMLButtonElement).disabled).toBe(true);
    expect(screen.getByText(/Defina o critério de custo antes de fechar/)).toBeTruthy();
  });

  it('erro da API é mostrado e o reenvio reaproveita a mesma chave de operação', async () => {
    const fechar = vi.fn().mockRejectedValueOnce(new ErroApi(409, 'PERIODO_JA_FECHADO', 'O período já está fechado.')).mockResolvedValue(completo(2, { de: '2026-12-01', ate: '2026-12-15' }));
    montar(servico({ fechar }));
    await screen.findByRole('region', { name: 'Fechamentos anteriores' });
    preencher(/Justificativa do fechamento/, 'Compra sem nota lançada, confirmada com o fornecedor');
    fireEvent.click(screen.getByLabelText(/Aceitar as divergências/));
    fireEvent.submit(form('Fechar período'));
    expect((await screen.findByText(/O período já está fechado/)).textContent).toMatch(/✖/);
    fireEvent.submit(form('Fechar período'));
    await waitFor(() => expect(fechar).toHaveBeenCalledTimes(2));
    expect(fechar.mock.calls[1]?.[0].chaveOperacao).toBe(fechar.mock.calls[0]?.[0].chaveOperacao);
  });
});

describe('Fechamento: detalhe, reabertura e ajustes', () => {
  it('só o fechamento mais recente oferece reabertura e ela exige justificativa', async () => {
    const s = servico();
    const aoMudar = montar(s);
    fireEvent.click(await screen.findByRole('button', { name: 'Ver fechamento 1' }));
    await screen.findByRole('region', { name: 'Fechamento 1' });
    expect(screen.queryByRole('form', { name: 'Reabrir fechamento' })).toBeNull();
    expect(screen.getByRole('form', { name: 'Lançar ajuste' })).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Ver fechamento 2' }));
    await screen.findByRole('region', { name: 'Fechamento 2' });
    fireEvent.submit(form('Reabrir fechamento'));
    expect(within(form('Reabrir fechamento')).getByRole('alert').textContent).toMatch(/pelo menos 10 caracteres/);
    expect(s.reabrir).not.toHaveBeenCalled();
    preencher(/Justificativa da reabertura/, 'Faltou lançar a compra do fornecedor');
    fireEvent.submit(form('Reabrir fechamento'));
    await screen.findByText(/Fechamento 2 reaberto/);
    expect(s.reabrir).toHaveBeenCalledWith('f2', expect.objectContaining({ justificativa: 'Faltou lançar a compra do fornecedor' }));
    expect(aoMudar).toHaveBeenCalled();
  });

  it('lança ajuste com sinal, valida os campos e mostra o erro da API', async () => {
    const ajustar = vi.fn().mockRejectedValueOnce(new ErroApi(422, 'FECHAMENTO_NAO_VIGENTE', 'Este fechamento foi reaberto.')).mockResolvedValue({});
    montar(servico({ ajustar }));
    fireEvent.click(await screen.findByRole('button', { name: 'Ver fechamento 2' }));
    await screen.findByRole('form', { name: 'Lançar ajuste' });
    preencher('Valor do ajuste (R$)', '0');
    fireEvent.submit(form('Lançar ajuste'));
    expect(within(form('Lançar ajuste')).getByRole('alert').textContent).toMatch(/diferente de zero/);
    preencher('Valor do ajuste (R$)', '-10,50');
    fireEvent.submit(form('Lançar ajuste'));
    expect(within(form('Lançar ajuste')).getByRole('alert').textContent).toMatch(/Descreva o ajuste/);
    preencher('Descrição do ajuste', 'Quebra de lote');
    preencher('Justificativa do ajuste', 'Perda confirmada na contagem');
    fireEvent.change(screen.getByLabelText('Classe do ajuste'), { target: { value: 'PERDA' } });
    fireEvent.submit(form('Lançar ajuste'));
    expect((await screen.findByText(/Este fechamento foi reaberto/)).textContent).toMatch(/✖/);
    fireEvent.submit(form('Lançar ajuste'));
    await screen.findByText(/Ajuste lançado/);
    expect(ajustar).toHaveBeenLastCalledWith('f2', expect.objectContaining({ classe: 'PERDA', valor: -10.5, descricao: 'Quebra de lote' }));
    expect(ajustar.mock.calls[1]?.[1].chaveOperacao).toBe(ajustar.mock.calls[0]?.[1].chaveOperacao);
  });

  it('fechamento reaberto mostra a justificativa e não oferece reabrir nem ajustar', async () => {
    const fechamento = vi.fn(async () => completo(2, { status: 'REABERTO', reabertoEm: '2026-12-16T10:00:00Z', reaberturaJustificativa: 'Faltou lançar a compra' }));
    montar(servico({ fechamento }));
    fireEvent.click(await screen.findByRole('button', { name: 'Ver fechamento 2' }));
    const detalhe = await screen.findByRole('region', { name: 'Fechamento 2' });
    expect(detalhe.textContent).toMatch(/Reaberto: Faltou lançar a compra/);
    expect(screen.queryByRole('form', { name: 'Reabrir fechamento' })).toBeNull();
    expect(screen.queryByRole('form', { name: 'Lançar ajuste' })).toBeNull();
  });

  it('falha ao carregar o histórico é recuperável', async () => {
    const fechamentos = vi.fn().mockRejectedValueOnce(new ErroApi(403, 'ACESSO_NEGADO', 'Sem permissão para consultar.')).mockResolvedValue([resumo(1)]);
    montar(servico({ fechamentos }));
    expect((await screen.findByText(/Sem permissão para consultar/)).textContent).toMatch(/✖/);
    fireEvent.click(screen.getByRole('button', { name: 'Tentar de novo' }));
    await screen.findByRole('button', { name: 'Ver fechamento 1' });
    expect(fechamentos).toHaveBeenCalledTimes(2);
  });
});
