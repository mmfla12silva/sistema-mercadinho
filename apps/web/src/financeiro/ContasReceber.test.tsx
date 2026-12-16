import { ErroApi, type BaixaContaReceber, type ContaReceber, type FaixasAtrasoReceber, type ResumoContaReceber } from '@mercadinho/contracts';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ContasReceber, type PermissoesContasReceber, type ServicoContasReceber } from './ContasReceber';

afterEach(cleanup);

const resumoAberto: ResumoContaReceber = {
  id: 'cr1', numero: 3, origem: 'FIADO', vendaId: 'v1', clienteId: 'c1', intermediario: null, descricao: 'Fiado venda 2', valorBruto: 16.9, taxaTotal: 0,
  valorLiquido: 16.9, valorRecebido: 0, saldo: 16.9, situacao: 'ABERTA', proximoVencimento: '2026-12-31', parcelasEmAtraso: 0, criadoEm: '2026-12-16T15:00:00Z',
};
const resumoParcial: ResumoContaReceber = { ...resumoAberto, id: 'cr2', numero: 2, clienteId: null, origem: 'CARTAO', intermediario: 'Adquirente X', saldo: 40, situacao: 'PARCIAL', parcelasEmAtraso: 1 };

const parcela = { id: 'p1', numero: 1, vencimento: '2026-12-31', valorBruto: 16.9, taxa: 0, valor: 16.9, valorRecebido: 0, saldo: 16.9, situacao: 'ABERTA' as const, emAtraso: false, diasAtraso: 0 };
const conta = (extra: Partial<ContaReceber> = {}): ContaReceber => ({
  id: 'cr1', numero: 3, origem: 'FIADO', vendaId: 'v1', vendaNumero: 2, vendaPagamentoId: null, clienteId: 'c1', intermediario: null, prazoDias: 15, descricao: 'Fiado venda 2',
  valorBruto: 16.9, taxaTotal: 0, valorLiquido: 16.9, valorRecebido: 0, saldo: 16.9, situacao: 'ABERTA', criadoPor: 'u1', criadoEm: '2026-12-16T15:00:00Z',
  parcelas: [parcela], baixas: [], divergencias: [], ...extra,
});
const baixa = (extra: Partial<BaixaContaReceber> = {}): BaixaContaReceber => ({
  id: 'b1', parcelaId: 'p1', tipo: 'RECEBIMENTO', valor: 10, dataEfetiva: '2026-12-16', meio: 'DINHEIRO', numeroComprovante: 7, referenciaExterna: null, turnoId: 't1',
  caixaMovimentoId: 'm1', conciliacaoTransacaoId: null, observacao: null, baixaOrigemId: null, operadorId: 'u1', criadoEm: '2026-12-16T15:30:00Z', ...extra,
});
const faixas: FaixasAtrasoReceber = {
  hoje: '2026-12-16',
  faixas: [
    { faixa: 'A_VENCER', descricao: 'A vencer', parcelas: 1, saldo: 16.9 },
    { faixa: 'ATRASO_1_30', descricao: 'Atraso de 1 a 30 dias', parcelas: 1, saldo: 40 },
  ],
  saldoTotal: 56.9,
  saldoVencido: 40,
};

const gerente: PermissoesContasReceber = { receber: true, estornar: true };

function montar(permissoes = gerente, turnoId: string | null = 't1', extra: Partial<ServicoContasReceber> = {}) {
  const servico: ServicoContasReceber = {
    contas: vi.fn(async (f) => (f?.situacao === 'PARCIAL' ? [resumoParcial] : f?.situacao === 'ABERTA' || !f?.situacao ? [resumoAberto] : [])),
    conta: vi.fn(async () => conta()),
    comprovante: vi.fn(async () => ({
      numero: 7, tipo: 'RECEBIMENTO' as const, baixaId: 'b1', numeroTitulo: 3, origem: 'FIADO' as const, vendaId: 'v1', vendaNumero: 2, clienteId: 'c1', intermediario: null,
      numeroParcela: 1, valor: 10, meio: 'DINHEIRO' as const, referenciaExterna: null, dataEfetiva: '2026-12-16', operadorId: 'u1', operadorNome: 'Operador', turnoId: 't1',
      observacao: null, saldoAtualDaParcela: 6.9, saldoAtualDoTitulo: 6.9, emitidoEm: '2026-12-16T15:30:00Z',
    })),
    receber: vi.fn(async (_c, _p, r) => ({ baixa: baixa({ valor: r.valor, meio: r.meio }), conta: conta({ saldo: 6.9, situacao: 'PARCIAL' }), repetido: false })),
    estornar: vi.fn(async () => ({ baixa: baixa({ id: 'b2', tipo: 'ESTORNO', numeroComprovante: 8, baixaOrigemId: 'b1' }), conta: conta(), repetido: false })),
    faixasDeAtraso: vi.fn(async () => faixas),
    nomeCliente: vi.fn(async () => 'Maria da Silva'),
    ...extra,
  };
  render(<ContasReceber servico={servico} permissoes={permissoes} turnoId={turnoId} />);
  return servico;
}
const preencher = (rotulo: RegExp | string, valor: string) => fireEvent.change(screen.getByLabelText(rotulo), { target: { value: valor } });
async function abrirTitulo() {
  fireEvent.click(await screen.findByText(/Título 3 · Fiado/));
  await screen.findByLabelText('Parcelas do título');
}

describe('Contas a receber', () => {
  it('em aberto junta abertas e parciais, mostra o resumo por faixa e o nome do cliente', async () => {
    const servico = montar();
    expect(await screen.findByText(/Título 3 · Fiado/)).toBeTruthy();
    expect(screen.getByText(/Título 2 · Cartão/)).toBeTruthy();
    expect(await screen.findByText('Maria da Silva')).toBeTruthy();
    expect(servico.contas).toHaveBeenCalledWith(expect.objectContaining({ situacao: 'ABERTA' }));
    expect(servico.contas).toHaveBeenCalledWith(expect.objectContaining({ situacao: 'PARCIAL' }));
    const resumo = await screen.findByTestId('resumo-receber');
    expect(resumo.textContent).toMatch(/A receber: R\$\s56,90 · vencido: R\$\s40,00/);
    expect(screen.getByText('Atraso de 1 a 30 dias')).toBeTruthy();
  });

  it('filtra por origem e por situação', async () => {
    const servico = montar();
    await screen.findByText(/Título 3 · Fiado/);
    preencher('Origem', 'FIADO');
    await waitFor(() => expect(servico.contas).toHaveBeenLastCalledWith(expect.objectContaining({ origem: 'FIADO', situacao: 'PARCIAL' })));
    preencher('Situação', 'QUITADA');
    await waitFor(() => expect(servico.contas).toHaveBeenLastCalledWith(expect.objectContaining({ origem: 'FIADO', situacao: 'QUITADA' })));
  });

  it('recebimento parcial em dinheiro vai para o turno aberto e mostra o saldo restante', async () => {
    const servico = montar();
    await abrirTitulo();
    fireEvent.click(screen.getByRole('button', { name: 'Receber parcela 1' }));
    preencher('Valor recebido (R$)', '10,00');
    fireEvent.submit(screen.getByRole('form', { name: 'Receber parcela 1' }));
    await screen.findByText(/Recebimento 7 de R\$\s10,00 registrado\. Saldo do título: R\$\s6,90/);
    expect(servico.receber).toHaveBeenCalledWith('cr1', 'p1', expect.objectContaining({ valor: 10, meio: 'DINHEIRO', turnoId: 't1', chaveOperacao: expect.any(String) }));
  });

  it('em dinheiro sem turno aberto não chama a API; em Pix exige referência e não manda turno', async () => {
    const servico = montar(gerente, null);
    await abrirTitulo();
    fireEvent.click(screen.getByRole('button', { name: 'Receber parcela 1' }));
    fireEvent.submit(screen.getByRole('form', { name: 'Receber parcela 1' }));
    expect(screen.getByRole('alert').textContent).toMatch(/abra o caixa/);
    expect(servico.receber).not.toHaveBeenCalled();
    preencher('Meio de recebimento', 'PIX');
    fireEvent.submit(screen.getByRole('form', { name: 'Receber parcela 1' }));
    expect(screen.getByRole('alert').textContent).toMatch(/Informe a referência/);
    preencher(/Referência/, 'E2E123');
    fireEvent.submit(screen.getByRole('form', { name: 'Receber parcela 1' }));
    await waitFor(() => expect(servico.receber).toHaveBeenCalledTimes(1));
    const corpo = vi.mocked(servico.receber).mock.calls[0]![2];
    expect(corpo).toMatchObject({ meio: 'PIX', referenciaExterna: 'E2E123', valor: 16.9 });
    expect(corpo.turnoId).toBeUndefined();
  });

  it('valor acima do saldo é recusado antes da API', async () => {
    const servico = montar();
    await abrirTitulo();
    fireEvent.click(screen.getByRole('button', { name: 'Receber parcela 1' }));
    preencher('Valor recebido (R$)', '20,00');
    fireEvent.submit(screen.getByRole('form', { name: 'Receber parcela 1' }));
    expect(screen.getByRole('alert').textContent).toMatch(/passa do saldo/);
    expect(servico.receber).not.toHaveBeenCalled();
  });

  it('reenvio do mesmo recebimento reaproveita a chave; mudar o valor gera outra', async () => {
    const receber = vi.fn()
      .mockRejectedValueOnce(new TypeError('falha de rede'))
      .mockRejectedValueOnce(new ErroApi(422, 'VALOR_ACIMA_DO_SALDO', 'Valor acima do saldo.'))
      .mockResolvedValue({ baixa: baixa(), conta: conta({ saldo: 0, situacao: 'QUITADA' }), repetido: false });
    montar(gerente, 't1', { receber });
    await abrirTitulo();
    fireEvent.click(screen.getByRole('button', { name: 'Receber parcela 1' }));
    const enviar = () => fireEvent.submit(screen.getByRole('form', { name: 'Receber parcela 1' }));
    enviar();
    await screen.findByRole('alert');
    enviar();
    await waitFor(() => expect(receber).toHaveBeenCalledTimes(2));
    expect(receber.mock.calls[1]![2].chaveOperacao).toBe(receber.mock.calls[0]![2].chaveOperacao);
    await screen.findByText(/Valor acima do saldo/);
    preencher('Valor recebido (R$)', '16,00');
    enviar();
    await waitFor(() => expect(receber).toHaveBeenCalledTimes(3));
    expect(receber.mock.calls[2]![2].chaveOperacao).not.toBe(receber.mock.calls[0]![2].chaveOperacao);
  });

  it('quem só consulta vê o título mas não tem botão de receber nem de estornar', async () => {
    montar({ receber: false, estornar: false }, 't1', { conta: vi.fn(async () => conta({ baixas: [baixa()], valorRecebido: 10, saldo: 6.9, situacao: 'PARCIAL' })) });
    await abrirTitulo();
    await screen.findByLabelText('Baixas do título');
    expect(screen.queryByRole('button', { name: /Receber parcela/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /Estornar/ })).toBeNull();
    expect(screen.getByRole('button', { name: 'Comprovante 7' })).toBeTruthy();
  });

  it('estorno exige motivo, leva o turno em dinheiro e avisa que o fiado volta a bloquear', async () => {
    const servico = montar(gerente, 't1', { conta: vi.fn(async () => conta({ baixas: [baixa()], valorRecebido: 10, saldo: 6.9, situacao: 'PARCIAL' })) });
    await abrirTitulo();
    fireEvent.click(await screen.findByRole('button', { name: 'Estornar 7' }));
    fireEvent.submit(screen.getByRole('form', { name: 'Estornar recebimento 7' }));
    expect(screen.getByRole('alert').textContent).toMatch(/motivo/);
    expect(servico.estornar).not.toHaveBeenCalled();
    preencher('Motivo do estorno', 'Valor lançado em duplicidade');
    fireEvent.submit(screen.getByRole('form', { name: 'Estornar recebimento 7' }));
    await screen.findByText(/Estorno 8 de R\$\s10,00 registrado.*volta a ficar bloqueado/);
    expect(servico.estornar).toHaveBeenCalledWith('cr1', 'b1', { chaveOperacao: expect.any(String), motivo: 'Valor lançado em duplicidade', turnoId: 't1' });
  });

  it('recebimento já estornado não oferece novo estorno', async () => {
    montar(gerente, 't1', {
      conta: vi.fn(async () => conta({ baixas: [baixa(), baixa({ id: 'b2', tipo: 'ESTORNO', numeroComprovante: 8, baixaOrigemId: 'b1' })] })),
    });
    await abrirTitulo();
    await screen.findByLabelText('Baixas do título');
    expect(screen.getByText(/Recebimento 7.*estornado/)).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Estornar 7' })).toBeNull();
  });

  it('mostra o comprovante do recebimento', async () => {
    montar(gerente, 't1', { conta: vi.fn(async () => conta({ baixas: [baixa()], valorRecebido: 10, saldo: 6.9, situacao: 'PARCIAL' })) });
    await abrirTitulo();
    fireEvent.click(await screen.findByRole('button', { name: 'Comprovante 7' }));
    const comp = await screen.findByLabelText('Comprovante');
    expect(comp.textContent).toMatch(/Comprovante de recebimento 7/);
    expect(comp.textContent).toMatch(/saldo do título R\$\s6,90/);
  });

  it('mostra o erro de carregamento da lista', async () => {
    montar(gerente, 't1', { contas: vi.fn(async () => { throw new ErroApi(403, 'ACESSO_NEGADO', 'Sem permissão.'); }) });
    expect((await screen.findByRole('alert')).textContent).toMatch(/Sem permissão/);
  });
});
