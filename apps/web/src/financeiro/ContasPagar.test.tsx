import { ErroApi, type ContaPagar, type ResumoContaPagar } from '@mercadinho/contracts';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ContasPagar, type PermissoesContasPagar, type ServicoContasPagar } from './ContasPagar';

afterEach(cleanup);

const hojeIso = new Date().toLocaleDateString('sv-SE');
const resumo = (extra: Partial<ResumoContaPagar> = {}): ResumoContaPagar => ({
  id: 'c1', numero: 7, origem: 'COMPRA', fornecedorNome: 'Distribuidora Sul', descricao: 'Compra 12', valorTotal: 300, valorPago: 0, saldo: 300,
  situacao: 'ABERTA', proximoVencimento: '2099-01-10', criadoEm: '2026-12-01T10:00:00Z', ...extra,
});
const conta = (extra: Partial<ContaPagar> = {}): ContaPagar => ({
  id: 'c1', numero: 7, origem: 'COMPRA', fornecedorNome: 'Distribuidora Sul', descricao: 'Compra 12', categoria: 'Mercadorias', valorTotal: 300, valorPago: 0, saldo: 300,
  situacao: 'ABERTA', criadoPor: 'u1', criadoEm: '2026-12-01T10:00:00Z',
  parcelas: [{ id: 'p1', numero: 1, vencimento: '2099-01-10', valor: 300, valorPago: 0, saldo: 300, situacao: 'ABERTA', emAtraso: false }],
  baixas: [], ...extra,
});
const contaPaga = () =>
  conta({
    valorPago: 100, saldo: 200, situacao: 'PARCIAL',
    parcelas: [{ id: 'p1', numero: 1, vencimento: '2099-01-10', valor: 300, valorPago: 100, saldo: 200, situacao: 'PARCIAL', emAtraso: false }],
    baixas: [{ id: 'b1', parcelaId: 'p1', tipo: 'PAGAMENTO', valor: 100, dataEfetiva: hojeIso, meio: 'PIX', operadorId: 'u1', criadoEm: '2026-12-02T10:00:00Z' }],
  });

function montar(perm: PermissoesContasPagar = { gerenciar: true, estornar: true }, extra: Partial<ServicoContasPagar> = {}, lista: ResumoContaPagar[] = [resumo()]) {
  const servico: ServicoContasPagar = {
    contas: vi.fn(async (f) => lista.filter((c) => !f?.situacao || c.situacao === f.situacao)),
    conta: vi.fn(async () => conta()),
    pagar: vi.fn(async () => ({ baixa: contaPaga().baixas[0]!, conta: contaPaga(), repetido: false })),
    estornar: vi.fn(async () => ({ baixa: { ...contaPaga().baixas[0]!, id: 'b2', tipo: 'ESTORNO' as const }, conta: conta(), repetido: false })),
    gerarDespesa: vi.fn(async () => conta({ numero: 8, origem: 'DESPESA', descricao: 'Aluguel', valorTotal: 100, parcelas: [{ id: 'x', numero: 1, vencimento: '2099-02-01', valor: 100, valorPago: 0, saldo: 100, situacao: 'ABERTA', emAtraso: false }] })),
    ...extra,
  };
  render(<ContasPagar servico={servico} permissoes={perm} />);
  return servico;
}
const preencher = (rotulo: RegExp | string, valor: string) => fireEvent.change(screen.getByLabelText(rotulo), { target: { value: valor } });

describe('Contas a pagar', () => {
  it('lista as contas em aberto com total a pagar e vencido', async () => {
    montar({ gerenciar: true, estornar: true }, {}, [resumo(), resumo({ id: 'c2', numero: 8, saldo: 50, proximoVencimento: '2020-01-01', origem: 'DESPESA', fornecedorNome: null, descricao: 'Luz' })]);
    expect(await screen.findByText(/Conta 7 · Compra/)).toBeTruthy();
    expect(screen.getByText(/em atraso/)).toBeTruthy();
    const r = screen.getByTestId('resumo-pagar').textContent ?? '';
    expect(r).toMatch(/350,00/);
    expect(r).toMatch(/vencido: R\$\s*50,00/);
  });

  // MERC-REV-003: com o limite fixo, o total a pagar somava só as primeiras contas.
  it('em aberto soma todas as páginas da API', async () => {
    const todas = Array.from({ length: 230 }, (_, i) => resumo({ id: `c${i}`, numero: i + 1, saldo: 1 }));
    montar(
      { gerenciar: true, estornar: true },
      {
        contas: vi.fn(async (f) => todas.filter((c) => c.situacao === f?.situacao).slice(f?.deslocamento ?? 0, (f?.deslocamento ?? 0) + Math.min(f?.limite ?? 50, 200))),
      },
    );
    await waitFor(() => expect(screen.getByTestId('resumo-pagar').textContent).toMatch(/A pagar: R\$\s*230,00/));
    expect(within(screen.getByRole('list', { name: 'Lista de contas' })).getAllByRole('button')).toHaveLength(230);
  });

  it('histórico vem em páginas e avisa que o total é parcial', async () => {
    const todas = Array.from({ length: 60 }, (_, i) => resumo({ id: `c${i}`, numero: i + 1, saldo: 1 }));
    montar(
      { gerenciar: true, estornar: true },
      { contas: vi.fn(async (f) => (f?.situacao ? [] : todas.slice(f?.deslocamento ?? 0, (f?.deslocamento ?? 0) + (f?.limite ?? 50)))) },
    );
    await screen.findByTestId('resumo-pagar');
    preencher('Situação', 'TODAS');
    fireEvent.click(await screen.findByRole('button', { name: 'Carregar mais' }));
    await waitFor(() => expect(screen.queryByRole('button', { name: 'Carregar mais' })).toBeNull());
    expect(screen.getByTestId('resumo-pagar').textContent).not.toMatch(/só as contas carregadas/);
    expect(within(screen.getByRole('list', { name: 'Lista de contas' })).getAllByRole('button')).toHaveLength(60);
  });

  it('saldo de abertura importado na virada mostra a origem e pode ser filtrado', async () => {
    const servico = montar({ gerenciar: true, estornar: true }, {}, [resumo({ origem: 'ABERTURA', descricao: 'NF 123' })]);
    expect(await screen.findByText(/Conta 7 · Saldo de abertura/)).toBeTruthy();
    preencher('Origem', 'ABERTURA');
    await waitFor(() => expect(servico.contas).toHaveBeenLastCalledWith(expect.objectContaining({ origem: 'ABERTURA' })));
  });

  it('paga parcialmente uma parcela, com chave idempotente, e mostra o saldo novo', async () => {
    const servico = montar();
    fireEvent.click(await screen.findByRole('button', { name: /Conta 7/ }));
    fireEvent.click(await screen.findByRole('button', { name: 'Pagar parcela 1' }));
    preencher('Valor pago (R$)', '100,00');
    fireEvent.submit(screen.getByRole('form', { name: 'Pagamento da parcela 1' }));
    await screen.findByText(/Pagamento de R\$\s*100,00 registrado/);
    const [, , corpo] = vi.mocked(servico.pagar).mock.calls[0]!;
    expect(corpo.valor).toBe(100);
    expect(corpo.meio).toBe('PIX');
    expect(corpo.chaveOperacao).toBeTruthy();
  });

  it('recusa valor acima do saldo e data futura sem chamar a API', async () => {
    const servico = montar();
    fireEvent.click(await screen.findByRole('button', { name: /Conta 7/ }));
    fireEvent.click(await screen.findByRole('button', { name: 'Pagar parcela 1' }));
    preencher('Valor pago (R$)', '300,01');
    fireEvent.submit(screen.getByRole('form', { name: 'Pagamento da parcela 1' }));
    expect((await screen.findAllByRole('alert')).map((a) => a.textContent).join()).toMatch(/passa do saldo/);
    preencher('Valor pago (R$)', '10,00');
    preencher('Data do pagamento', '2099-01-01');
    fireEvent.submit(screen.getByRole('form', { name: 'Pagamento da parcela 1' }));
    expect((await screen.findAllByRole('alert')).map((a) => a.textContent).join()).toMatch(/não pode ser futura/);
    expect(servico.pagar).not.toHaveBeenCalled();
  });

  it('mostra o erro da API no pagamento', async () => {
    montar({ gerenciar: true, estornar: true }, { pagar: vi.fn(async () => { throw new ErroApi(409, 'VALOR_ACIMA_DO_SALDO', 'O valor passa do saldo.'); }) });
    fireEvent.click(await screen.findByRole('button', { name: /Conta 7/ }));
    fireEvent.click(await screen.findByRole('button', { name: 'Pagar parcela 1' }));
    fireEvent.submit(screen.getByRole('form', { name: 'Pagamento da parcela 1' }));
    expect((await screen.findAllByRole('alert')).map((a) => a.textContent).join()).toMatch(/O valor passa do saldo/);
  });

  it('estorna um pagamento com motivo; sem ESTORNO_APROVAR não oferece o botão', async () => {
    const servico = montar({ gerenciar: true, estornar: true }, { conta: vi.fn(async () => contaPaga()) });
    fireEvent.click(await screen.findByRole('button', { name: /Conta 7/ }));
    fireEvent.click(await screen.findByRole('button', { name: /Estornar pagamento de/ }));
    const form = screen.getByRole('form', { name: /Estornar pagamento de/ });
    fireEvent.submit(form);
    expect(within(form).getByRole('alert').textContent).toMatch(/motivo/);
    expect(servico.estornar).not.toHaveBeenCalled();
    preencher('Motivo do estorno', 'Pago em duplicidade');
    fireEvent.submit(form);
    await screen.findByText(/Estorno de R\$\s*100,00 registrado/);
    expect(servico.estornar).toHaveBeenCalledWith('c1', 'b1', expect.objectContaining({ motivo: 'Pago em duplicidade' }));
    cleanup();
    montar({ gerenciar: true, estornar: false }, { conta: vi.fn(async () => contaPaga()) });
    fireEvent.click(await screen.findByRole('button', { name: /Conta 7/ }));
    await screen.findByText(/Pagamento · R\$\s*100,00/);
    expect(screen.queryByRole('button', { name: /Estornar pagamento/ })).toBeNull();
  });

  it('lança despesa parcelada dividindo os centavos e somando o total', async () => {
    const servico = montar();
    fireEvent.click(await screen.findByRole('button', { name: 'Nova despesa' }));
    preencher('Descrição', 'Aluguel');
    preencher('Valor total (R$)', '100,00');
    preencher('Parcelas', '3');
    preencher('Primeiro vencimento', '2099-01-31');
    fireEvent.submit(screen.getByRole('form', { name: 'Nova despesa' }));
    await screen.findByText(/Despesa 8 lançada/);
    const despesa = vi.mocked(servico.gerarDespesa).mock.calls[0]![0];
    expect(despesa.parcelas.map((p) => p.valor)).toEqual([33.34, 33.33, 33.33]);
    expect(despesa.parcelas.map((p) => p.vencimento)).toEqual(['2099-01-31', '2099-02-28', '2099-03-31']);
  });

  it('valida a despesa antes de enviar', async () => {
    const servico = montar();
    fireEvent.click(await screen.findByRole('button', { name: 'Nova despesa' }));
    fireEvent.submit(screen.getByRole('form', { name: 'Nova despesa' }));
    expect((await screen.findAllByRole('alert'))[0]!.textContent).toMatch(/Descreva a despesa/);
    expect(servico.gerarDespesa).not.toHaveBeenCalled();
  });

  it('quem só consulta vê as contas sem pagar nem lançar despesa', async () => {
    montar({ gerenciar: false, estornar: false });
    fireEvent.click(await screen.findByRole('button', { name: /Conta 7/ }));
    await screen.findByText(/Parcela 1/);
    expect(screen.queryByRole('button', { name: /Pagar parcela/ })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Nova despesa' })).toBeNull();
  });

  it('mostra erro de carregamento e lista vazia', async () => {
    montar({ gerenciar: true, estornar: true }, { contas: vi.fn(async () => { throw new ErroApi(403, 'ACESSO_NEGADO', 'Sem permissão.'); }) });
    expect((await screen.findByRole('alert')).textContent).toMatch(/Sem permissão/);
    cleanup();
    montar({ gerenciar: true, estornar: true }, {}, []);
    await waitFor(() => expect(screen.getByText('Nenhuma conta encontrada.')).toBeTruthy());
  });
});
