// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { ErroApi, type DashboardGerencial, type IndicadorDashboard } from '@mercadinho/contracts';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Painel } from './Painel';

afterEach(cleanup);

const origem = { relatorio: 'VENDAS' as const, rotulo: 'Relatório de vendas' };
const ind = (p: Partial<IndicadorDashboard> & Pick<IndicadorDashboard, 'chave' | 'rotulo'>): IndicadorDashboard => ({
  grupo: 'VENDAS',
  unidade: 'MOEDA',
  valor: 0,
  estado: 'DISPONIVEL',
  mensagem: '',
  formula: 'fórmula do indicador',
  fonte: 'fonte do indicador',
  referencia: 'referência do indicador',
  origem,
  ...p,
});

const base = (extra: Partial<DashboardGerencial> = {}): DashboardGerencial => ({
  lojaId: 'l1',
  periodo: { de: '2026-12-01', ate: '2026-12-15', fuso: 'America/Sao_Paulo' },
  atualizadoEm: '2026-12-15T15:00:00Z',
  indicadores: [
    ind({ chave: 'vendas_liquidas', rotulo: 'Vendas líquidas', valor: 118 }),
    ind({ chave: 'numero_vendas', rotulo: 'Número de vendas', unidade: 'QUANTIDADE', valor: 4 }),
    ind({ chave: 'ticket_medio', rotulo: 'Tíquete médio', estado: 'SEM_DADOS', valor: null, mensagem: 'Nenhuma venda no período.' }),
    ind({ chave: 'margem_bruta', rotulo: 'Margem bruta', unidade: 'PERCENTUAL', estado: 'INDISPONIVEL', valor: null, mensagem: 'A loja ainda não definiu o critério de custo.' }),
    ind({ chave: 'contas_pagar', rotulo: 'Contas a pagar', grupo: 'FINANCEIRO', valor: 50, origem: { relatorio: 'CONTAS_PAGAR', rotulo: 'Contas a pagar (fluxo de caixa)' } }),
  ],
  detalhes: { estoqueBaixo: [], vencidos: [], aVencer: [] },
  conferencias: [{ codigo: 'A', descricao: 'Vendas contra apuração', esperado: 118, apurado: 118, diferenca: 0 }],
  ...extra,
});

const periodo = { de: '2026-12-01', ate: '2026-12-15' };
const montar = (consultar: ReturnType<typeof vi.fn>, extra: Partial<React.ComponentProps<typeof Painel>> = {}) =>
  render(<Painel loja="Loja Centro" online periodo={periodo} aoMudarPeriodo={() => undefined} consultar={consultar as never} aoAbrirOrigem={() => undefined} agora={() => Date.parse('2026-12-15T15:01:00Z')} {...extra} />);

describe('Painel', () => {
  it('mostra o carregamento e depois cada indicador com valor, estado, e a hora da última atualização', async () => {
    const consultar = vi.fn().mockResolvedValue(base());
    montar(consultar);
    expect((screen.getByRole('status')).textContent).toContain('Carregando indicadores');
    expect(await screen.findByText(/R\$\s118,00/)).toBeTruthy();
    expect(consultar).toHaveBeenCalledWith('2026-12-01', '2026-12-15');
    expect(screen.getByText('4')).toBeTruthy();
    expect((screen.getByText(/Última atualização:/)).textContent).toContain('America/Sao_Paulo');
    expect(screen.getByText(/Números atualizados/)).toBeTruthy();
    expect(screen.getByText(/Loja Centro/)).toBeTruthy();
  });

  it('distingue ausência de dados de fonte indisponível, em texto', async () => {
    montar(vi.fn().mockResolvedValue(base()));
    const ticket = (await screen.findByRole('heading', { name: 'Tíquete médio' })).closest('article')!;
    expect(within(ticket).getByText('○ Sem dados')).toBeTruthy();
    expect(within(ticket).getByText('Nenhuma venda no período.')).toBeTruthy();
    const margem = screen.getByRole('heading', { name: 'Margem bruta' }).closest('article')!;
    expect(within(margem).getByText('✖ Fonte indisponível')).toBeTruthy();
    expect(within(margem).getByText(/critério de custo/)).toBeTruthy();
  });

  it('documenta fórmula, origem e referência de cada indicador', async () => {
    montar(vi.fn().mockResolvedValue(base()));
    const card = (await screen.findByRole('heading', { name: 'Vendas líquidas' })).closest('article')!;
    expect(within(card).getByText('Como é calculado')).toBeTruthy();
    expect(within(card).getByText('fórmula do indicador')).toBeTruthy();
    expect(within(card).getByText('fonte do indicador')).toBeTruthy();
    expect(within(card).getByText('referência do indicador')).toBeTruthy();
  });

  it('abre o relatório de origem com o período do painel', async () => {
    const aoAbrir = vi.fn();
    montar(vi.fn().mockResolvedValue(base()), { aoAbrirOrigem: aoAbrir });
    fireEvent.click(await screen.findByRole('button', { name: 'Abrir Contas a pagar (fluxo de caixa) de Contas a pagar' }));
    expect(aoAbrir).toHaveBeenCalledWith('CONTAS_PAGAR', { de: '2026-12-01', ate: '2026-12-15' });
  });

  it('aponta conferências que não fecham', async () => {
    montar(vi.fn().mockResolvedValue(base({ conferencias: [{ codigo: 'B', descricao: 'Vendas contra meios', esperado: 208, apurado: 248, diferenca: -40 }] })));
    expect((await screen.findByRole('alert')).textContent).toContain('1 conferência(s) entre as fontes não fecham');
    expect((screen.getByRole('alert')).textContent).toContain('Vendas contra meios');
  });

  it('falha de rede na primeira consulta mostra o erro com nova tentativa e não inventa números', async () => {
    const consultar = vi.fn().mockRejectedValueOnce(new TypeError('Failed to fetch')).mockResolvedValue(base());
    montar(consultar);
    const alerta = await screen.findByRole('alert');
    expect((alerta).textContent).toContain('Não foi possível consultar a API');
    expect(screen.queryByText(/R\$\s118,00/)).toBeNull();
    fireEvent.click(within(alerta).getByRole('button', { name: 'Tentar novamente' }));
    expect(await screen.findByText(/R\$\s118,00/)).toBeTruthy();
    expect(consultar).toHaveBeenCalledTimes(2);
  });

  it('acesso negado pela API é mostrado sem oferecer nova tentativa', async () => {
    montar(vi.fn().mockRejectedValue(new ErroApi(403, 'ACESSO_NEGADO', 'Você não tem permissão para esta operação.')));
    const alerta = await screen.findByRole('alert');
    expect((alerta).textContent).toContain('permissão');
    expect(within(alerta).queryByRole('button')).toBeNull();
  });

  it('falha ao atualizar mantém os últimos números marcados como desatualizados', async () => {
    const consultar = vi.fn().mockResolvedValueOnce(base()).mockRejectedValueOnce(new TypeError('Failed to fetch'));
    montar(consultar);
    await screen.findByText(/R\$\s118,00/);
    fireEvent.click(screen.getByRole('button', { name: 'Atualizar' }));
    await waitFor(() => expect(screen.getByText(/Números desatualizados/)).toBeTruthy());
    expect(screen.getByText(/R\$\s118,00/)).toBeTruthy();
    expect(screen.getByText(/Última atualização:/)).toBeTruthy();
  });

  it('números lidos há mais de 5 minutos aparecem como desatualizados', async () => {
    montar(vi.fn().mockResolvedValue(base()), { agora: () => Date.parse('2026-12-15T15:06:00Z') });
    expect(await screen.findByText(/Números desatualizados/)).toBeTruthy();
  });

  it('sem conexão não consulta e avisa', () => {
    const consultar = vi.fn();
    montar(consultar, { online: false });
    expect(consultar).not.toHaveBeenCalled();
    expect((screen.getByRole('status')).textContent).toContain('Sem conexão');
    expect((screen.getByRole('button', { name: 'Atualizar' }) as HTMLButtonElement).disabled).toBe(true);
  });

  it('valida o período antes de consultar e aplica o novo período ao atualizar', async () => {
    const aoMudar = vi.fn();
    const consultar = vi.fn().mockResolvedValue(base());
    montar(consultar, { aoMudarPeriodo: aoMudar });
    await screen.findByText(/R\$\s118,00/);
    fireEvent.change(screen.getByLabelText('Até'), { target: { value: '2026-11-30' } });
    fireEvent.click(screen.getByRole('button', { name: 'Atualizar' }));
    expect((screen.getByRole('alert')).textContent).toContain('data final não pode ser anterior');
    expect(aoMudar).not.toHaveBeenCalled();
    fireEvent.change(screen.getByLabelText('Até'), { target: { value: '2026-12-10' } });
    fireEvent.click(screen.getByRole('button', { name: 'Atualizar' }));
    expect(aoMudar).toHaveBeenCalledWith({ de: '2026-12-01', ate: '2026-12-10' });
  });

  it('tem controles acessíveis por teclado: campos rotulados, botões nomeados e detalhes nativos', async () => {
    montar(vi.fn().mockResolvedValue(base()));
    await screen.findByText(/R\$\s118,00/);
    expect(screen.getByLabelText('De')).toBeTruthy();
    expect(screen.getByLabelText('Até')).toBeTruthy();
    expect(screen.getAllByRole('button', { name: /^Abrir / }).length).toBe(5);
    for (const d of document.querySelectorAll('details')) expect(d.querySelector('summary')).not.toBeNull();
    expect(screen.getByRole('region', { name: 'Painel gerencial' })).toBeTruthy();
  });
});
