import { ErroApi, type ResumoConciliacao, type TransacaoConciliacao } from '@mercadinho/contracts';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Conciliacao, type ServicoConciliacao } from './Conciliacao';

afterEach(cleanup);

const pendente = {
  id: 't1', arquivoId: 'a1', linha: 2, tipo: 'VENDA', meio: 'PIX', referenciaExterna: 'TX-77', dataTransacao: '2026-12-10', dataCredito: '2026-12-11',
  valorBruto: 50, taxa: 0.5, valorLiquido: 49.5, status: 'PENDENTE', divergencia: 'VALOR_DIFERENTE', valorSistema: 45, vendaId: 'v1', resolucaoAcao: null, resolucaoMotivo: null,
} as unknown as TransacaoConciliacao;
const semRegistro = { ...pendente, id: 't3', referenciaExterna: 'TX-99', divergencia: 'SEM_REGISTRO', valorSistema: null, vendaId: null } as unknown as TransacaoConciliacao;
const resolvida = { ...pendente, id: 't2', referenciaExterna: 'TX-78', status: 'RESOLVIDA', divergencia: null, resolucaoAcao: 'ACEITAR_DIVERGENCIA', resolucaoMotivo: 'Taxa combinada por telefone' } as unknown as TransacaoConciliacao;
const resumo: ResumoConciliacao = {
  de: '2026-12-01', ate: '2026-12-16', bruto: 150, taxas: 1.5, estornos: 0, recebimentoLiquido: 148.5, conciliadas: 3, pendentes: 1, resolvidas: 1,
  porMeio: [{ meio: 'PIX', bruto: 150, taxas: 1.5, liquido: 148.5 }],
  pagamentosSemRetorno: [{ vendaId: 'v9', numeroVenda: 9, meio: 'CARTAO_DEBITO', referenciaExterna: 'NSU-9', valor: 20 }],
  tentativasCartaoPendentes: [{ id: 'tc1', terminal: 'CAIXA-01', meio: 'CARTAO_CREDITO', valor: 80, status: 'PENDENTE', motivo: 'Timeout', criadaEm: '2026-12-16T10:00:00Z' }],
};

function montar(gerenciar = true, extra: Partial<ServicoConciliacao> = {}) {
  const servico: ServicoConciliacao = {
    importar: vi.fn(async () => ({ id: 'a2', adquirente: 'Banco X', nomeArquivo: null, linhas: 3, conciliadas: 2, pendentes: 1, ignoradas: 0, referenciasConflitantes: [], repetido: false })),
    transacoes: vi.fn(async (f) => (f?.status === 'RESOLVIDA' ? [resolvida] : f?.status === 'PENDENTE' ? [pendente] : [pendente, resolvida])),
    resumo: vi.fn(async () => resumo),
    reprocessar: vi.fn(async () => ({ avaliadas: 1, conciliadas: 1, pendentes: 0 })),
    resolver: vi.fn(async () => ({ ...pendente, status: 'RESOLVIDA' }) as TransacaoConciliacao),
    ...extra,
  };
  render(<Conciliacao servico={servico} gerenciar={gerenciar} />);
  return servico;
}
const preencher = (rotulo: RegExp | string, valor: string) => fireEvent.change(screen.getByLabelText(rotulo), { target: { value: valor } });

describe('Conciliação', () => {
  it('mostra resumo, pendências, pagamentos sem retorno e tentativas de cartão', async () => {
    const servico = montar();
    expect((await screen.findByTestId('resumo-conciliacao')).textContent).toMatch(/Recebimento líquido: R\$\s148,50/);
    expect(await screen.findByText(/Divergência: valor diferente do PDV \(PDV R\$\s45,00\)/)).toBeTruthy();
    expect(screen.getByText(/Venda 9 · Cartão de débito/)).toBeTruthy();
    expect(screen.getByText(/Terminal CAIXA-01.*Timeout/)).toBeTruthy();
    expect(servico.transacoes).toHaveBeenCalledWith(expect.objectContaining({ status: 'PENDENTE' }));
  });

  it('filtra por situação e mostra a decisão das resolvidas', async () => {
    const servico = montar();
    await screen.findByText('TX-77 · 10/12/2026');
    preencher('Situação', 'RESOLVIDA');
    await screen.findByText(/Aceitar a divergência: Taxa combinada por telefone/);
    expect(servico.transacoes).toHaveBeenLastCalledWith(expect.objectContaining({ status: 'RESOLVIDA' }));
  });

  it('importa o CSV colado e informa o resultado', async () => {
    const servico = montar();
    await screen.findByText('TX-77 · 10/12/2026');
    fireEvent.click(screen.getByRole('button', { name: 'Importar extrato' }));
    fireEvent.submit(screen.getByRole('form', { name: 'Importar extrato' }));
    expect(screen.getByRole('alert').textContent).toMatch(/adquirente/);
    preencher('Adquirente ou PSP', 'Banco X');
    fireEvent.submit(screen.getByRole('form', { name: 'Importar extrato' }));
    expect(screen.getByRole('alert').textContent).toMatch(/arquivo do extrato/);
    preencher(/cole o conteúdo/, 'tipo;meio\nVENDA;PIX');
    fireEvent.submit(screen.getByRole('form', { name: 'Importar extrato' }));
    await screen.findByText(/Extrato importado: 3 linha\(s\), 2 conciliada\(s\), 1 pendente\(s\)/);
    expect(servico.importar).toHaveBeenCalledWith('Banco X', 'tipo;meio\nVENDA;PIX', undefined);
  });

  it('avisa quando o extrato já tinha sido importado e quando há conflito de valor', async () => {
    const importar = vi.fn()
      .mockResolvedValueOnce({ id: 'a', adquirente: 'B', nomeArquivo: null, linhas: 1, conciliadas: 0, pendentes: 0, ignoradas: 0, referenciasConflitantes: [], repetido: true })
      .mockResolvedValueOnce({ id: 'a', adquirente: 'B', nomeArquivo: null, linhas: 2, conciliadas: 1, pendentes: 0, ignoradas: 1, referenciasConflitantes: ['TX-1'], repetido: false });
    montar(true, { importar });
    await screen.findByText('TX-77 · 10/12/2026');
    for (const esperado of [/já tinha sido importado/, /conflito de valor nas referências TX-1/]) {
      fireEvent.click(screen.getByRole('button', { name: 'Importar extrato' }));
      preencher('Adquirente ou PSP', 'Banco X');
      preencher(/cole o conteúdo/, 'x');
      fireEvent.submit(screen.getByRole('form', { name: 'Importar extrato' }));
      await screen.findByText(esperado);
    }
  });

  it('mostra o erro da API na importação', async () => {
    montar(true, { importar: vi.fn(async () => { throw new ErroApi(422, 'CABECALHO_INVALIDO', 'Cabeçalho do extrato inválido.'); }) });
    await screen.findByText('TX-77 · 10/12/2026');
    fireEvent.click(screen.getByRole('button', { name: 'Importar extrato' }));
    preencher('Adquirente ou PSP', 'Banco X');
    preencher(/cole o conteúdo/, 'x');
    fireEvent.submit(screen.getByRole('form', { name: 'Importar extrato' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/Cabeçalho do extrato inválido/);
  });

  it('resolve a pendência com ação e motivo', async () => {
    const servico = montar();
    fireEvent.click(await screen.findByRole('button', { name: 'Resolver TX-77' }));
    fireEvent.submit(screen.getByRole('form', { name: 'Resolver pendência' }));
    expect(screen.getByRole('alert').textContent).toMatch(/motivo/);
    expect(screen.queryByRole('option', { name: 'Estornada fora do sistema' })).toBeNull();
    preencher('Motivo', 'Cliente pediu estorno no app do banco');
    fireEvent.submit(screen.getByRole('form', { name: 'Resolver pendência' }));
    await screen.findByText(/Pendência TX-77 resolvida/);
    expect(servico.resolver).toHaveBeenCalledWith('t1', 'ACEITAR_DIVERGENCIA', 'Cliente pediu estorno no app do banco');
  });

  it('estorno fora do sistema só é oferecido para transação sem registro no PDV', async () => {
    montar(true, { transacoes: vi.fn(async () => [pendente, semRegistro]) });
    fireEvent.click(await screen.findByRole('button', { name: 'Resolver TX-77' }));
    expect(screen.queryByRole('option', { name: 'Estornada fora do sistema' })).toBeNull();
    expect(screen.getByText(/só vale para transação sem registro/)).toBeTruthy();
    cleanup();
    const servico = montar(true, { transacoes: vi.fn(async () => [semRegistro]) });
    fireEvent.click(await screen.findByRole('button', { name: 'Resolver TX-99' }));
    expect(screen.getByRole('option', { name: 'Estornada fora do sistema' })).toBeTruthy();
    preencher('Decisão', 'ESTORNADA_EXTERNAMENTE');
    preencher('Motivo', 'Estornada no app do banco');
    fireEvent.submit(screen.getByRole('form', { name: 'Resolver pendência' }));
    await waitFor(() => expect(servico.resolver).toHaveBeenCalledWith('t3', 'ESTORNADA_EXTERNAMENTE', 'Estornada no app do banco'));
  });

  it('reprocessa as pendências', async () => {
    const servico = montar();
    await screen.findByText('TX-77 · 10/12/2026');
    fireEvent.click(screen.getByRole('button', { name: 'Reprocessar pendências' }));
    await screen.findByText(/1 avaliada\(s\), 1 conciliada\(s\), 0 ainda pendente\(s\)/);
    await waitFor(() => expect(vi.mocked(servico.resumo).mock.calls.length).toBeGreaterThan(1));
  });

  it('quem só consulta vê os dados sem importar, reprocessar nem resolver', async () => {
    montar(false);
    await screen.findByText('TX-77 · 10/12/2026');
    expect(screen.queryByRole('button', { name: 'Importar extrato' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Reprocessar pendências' })).toBeNull();
    expect(screen.queryByRole('button', { name: /Resolver/ })).toBeNull();
  });

  it('mostra o erro de carregamento', async () => {
    montar(true, { resumo: vi.fn(async () => { throw new ErroApi(403, 'ACESSO_NEGADO', 'Sem permissão.'); }) });
    expect((await screen.findByRole('alert')).textContent).toMatch(/Sem permissão/);
  });
});
