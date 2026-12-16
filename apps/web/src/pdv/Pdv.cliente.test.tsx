import { ErroApi, type Cliente, type Produto, type SituacaoFiadoCliente, type TurnoCaixa, type VendaRegistrada } from '@mercadinho/contracts';
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Pdv, type ServicoClientesPdv, type ServicoVendasPdv } from './Pdv';

afterEach(cleanup);

const arroz: Produto = { id: 'p1', sku: 'ARROZ5', descricao: 'Arroz 5kg', unidade: 'UN', preco: 24.9, ativo: true, codigos: [{ id: 'c1', codigo: '7891000100103' }] };
const turno = { id: 't1', terminal: 'CAIXA-01', operadorId: 'u1', status: 'ABERTO' } as TurnoCaixa;
const catalogo = {
  porCodigo: vi.fn(async () => arroz),
  buscar: vi.fn(async () => [arroz]),
};

const maria: Cliente = {
  id: 'cli-1', nome: 'Maria da Silva', documento: '***.***.***-25', documentoMascarado: true, telefone: null, email: null,
  ativo: true, criadoEm: '2026-12-01T10:00:00Z', atualizadoEm: null,
};
const livre: SituacaoFiadoCliente = { clienteId: 'cli-1', saldoEmAberto: 0, saldoVencido: 0, titulosEmAberto: 0, proximoVencimento: null, bloqueado: false };
const devedor: SituacaoFiadoCliente = { clienteId: 'cli-1', saldoEmAberto: 50, saldoVencido: 0, titulosEmAberto: 1, proximoVencimento: '2026-12-20', bloqueado: true };

const registrada = (fiado: number): VendaRegistrada => ({
  id: 'v1', numero: 12, turnoId: 't1', operadorId: 'u1', status: 'CONCLUIDA', subtotal: 24.9, descontoTotal: 0, descontoAprovadorId: null,
  total: 24.9, totalPago: 24.9, troco: 0, criadoEm: '2026-12-12T15:00:00Z', origem: 'ONLINE', realizadaEm: null, clienteId: 'cli-1', fiado,
  itens: [{ id: 'i1', produtoId: 'p1', sku: 'ARROZ5', descricao: 'Arroz 5kg', unidade: 'UN', quantidade: 1, precoUnitario: 24.9, desconto: 0, total: 24.9 }],
  pagamentos: fiado > 0 ? [] : [{ id: 'g1', meio: 'DINHEIRO', valor: 24.9, referenciaExterna: null }],
});

function montar(saldo: SituacaoFiadoCliente = livre, opcoes: { online?: boolean; finalizar?: ServicoVendasPdv['finalizar'] } = {}) {
  const vendas: ServicoVendasPdv = {
    finalizar: opcoes.finalizar ?? vi.fn(async () => registrada(24.9)),
    localizarPorReferencia: vi.fn(async () => null),
    ultimaDoTurno: vi.fn(async () => null),
  };
  const clientes: ServicoClientesPdv = {
    buscar: vi.fn(async () => [maria]),
    fiado: vi.fn(async () => saldo),
  };
  const imprimir = vi.fn(async () => ({ ok: true as const }));
  render(<Pdv catalogo={catalogo} loja="Loja" operador="Ana" turno={turno} vendas={vendas} clientes={clientes} impressao={{ imprimir }} online={opcoes.online ?? true} />);
  return { vendas, clientes, imprimir };
}

const campo = () => screen.getByLabelText(/Código de barras/) as HTMLInputElement;
async function ler() {
  fireEvent.change(campo(), { target: { value: '7891000100103' } });
  await act(async () => {
    fireEvent.keyDown(campo(), { key: 'Enter' });
  });
}
const painel = () => screen.getByRole('dialog').firstElementChild!;
async function identificar() {
  fireEvent.change(screen.getByLabelText(/Buscar cliente/), { target: { value: 'maria' } });
  await act(async () => {
    fireEvent.keyDown(screen.getByLabelText(/Buscar cliente/), { key: 'Enter' });
  });
  await act(async () => {
    fireEvent.click(await screen.findByRole('button', { name: /Maria da Silva/ }));
  });
}

describe('PDV: cliente identificado e fiado (CLI-01)', () => {
  it('mantém o foco no painel ao escolher e ao remover o cliente, para Esc e as teclas 1–5 seguirem valendo', async () => {
    montar(livre);
    await ler();
    fireEvent.keyDown(campo(), { key: 'F2' });
    await identificar();
    expect(document.activeElement).toBe(painel());
    // com o cliente escolhido o título deixa de dizer "opcional"
    expect(screen.getByText('Cliente identificado')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: /Remover cliente/ }));
    expect(screen.getByText('Identificar cliente (opcional)')).toBeTruthy();
    expect(document.activeElement).toBe(painel());
  });

  it('venda a prazo: identifica o cliente cadastrado, escolhe o prazo e envia só o fiado, sem pagamento', async () => {
    const { vendas, clientes, imprimir } = montar(livre, { finalizar: vi.fn(async () => registrada(24.9)) });
    await ler();
    fireEvent.keyDown(campo(), { key: 'F2' });
    // sem cliente o fiado não pode ser escolhido
    expect((screen.getByLabelText(/5 · Fiado/) as HTMLInputElement).disabled).toBe(true);
    await identificar();
    expect(clientes.buscar).toHaveBeenCalledWith('maria');
    expect(clientes.fiado).toHaveBeenCalledWith('cli-1');
    expect(screen.getByTestId('saldo-cliente').textContent).toMatch(/Sem fiado em aberto/);
    // o documento aparece mascarado para o operador
    expect(screen.getByText(/\*\*\*\.\*\*\*\.\*\*\*-25/)).toBeTruthy();
    fireEvent.keyDown(painel(), { key: '5' });
    fireEvent.keyDown(painel(), { key: 'Enter' });
    expect(screen.getByTestId('resumo-fiado').textContent).toMatch(/Maria da Silva/);
    fireEvent.click(screen.getByLabelText('30 dias'));
    await act(async () => {
      fireEvent.keyDown(painel(), { key: 'Enter' });
    });
    expect(vendas.finalizar).toHaveBeenCalledTimes(1);
    const corpo = vi.mocked(vendas.finalizar).mock.calls[0]![0];
    expect(corpo.pagamentos).toEqual([]);
    expect(corpo).toMatchObject({ clienteId: 'cli-1', fiado: { valor: 24.9, prazoDias: 30 } });
    expect(await screen.findByText(/Venda 12 registrada/)).toBeTruthy();
    // venda toda a prazo: nada foi pago agora; o comprovante mostra a parte a prazo
    expect(screen.getByText(/Total R\$\s24,90 · Pago R\$\s0,00 · A prazo \(fiado\) R\$\s24,90/)).toBeTruthy();
    // o comprovante leva o fiado e o nome do cliente
    await waitFor(() => expect(imprimir).toHaveBeenCalled());
    expect(imprimir).toHaveBeenCalledWith(expect.objectContaining({ pagamentos: [], fiado: { valor: 24.9, cliente: 'Maria da Silva' } }), expect.anything());
  });

  it('cliente com fiado em aberto bloqueia a venda, em qualquer meio, antes de chamar a API', async () => {
    const { vendas } = montar(devedor);
    await ler();
    fireEvent.keyDown(campo(), { key: 'F2' });
    await identificar();
    expect(screen.getByTestId('saldo-cliente').textContent).toMatch(/Venda bloqueada até a quitação integral/);
    expect(screen.getByTestId('saldo-cliente').textContent).toMatch(/50,00/);
    fireEvent.keyDown(painel(), { key: '5' });
    expect(screen.getByRole('alert').textContent).toMatch(/identifique um cliente cadastrado e sem fiado em aberto/);
    // dinheiro à vista também fica bloqueado para o cliente identificado
    fireEvent.keyDown(painel(), { key: '1' });
    fireEvent.keyDown(painel(), { key: 'Enter' });
    expect(screen.getByRole('alert').textContent).toMatch(/fica bloqueada até a quitação integral/);
    expect(vendas.finalizar).not.toHaveBeenCalled();
    // remover o cliente segue como venda avulsa (a regra de identificação obrigatória é decisão da loja)
    fireEvent.click(screen.getByRole('button', { name: 'Remover cliente' }));
    fireEvent.keyDown(painel(), { key: 'Enter' });
    expect(screen.getByLabelText(/Valor recebido/)).toBeTruthy();
  });

  it('a API recusa por saldo aberto na finalização: o PDV mostra o motivo, remove o cliente e mantém o carrinho', async () => {
    const finalizar = vi.fn<ServicoVendasPdv['finalizar']>(async () => {
      throw new ErroApi(409, 'CLIENTE_BLOQUEADO_FIADO', 'O cliente tem fiado em aberto (50.00).');
    });
    montar(livre, { finalizar });
    await ler();
    fireEvent.keyDown(campo(), { key: 'F2' });
    await identificar();
    fireEvent.keyDown(painel(), { key: 'Enter' });
    await act(async () => {
      fireEvent.keyDown(painel(), { key: 'Enter' });
    });
    expect(finalizar).toHaveBeenCalledTimes(1);
    expect(finalizar.mock.calls[0]![0]).toMatchObject({ clienteId: 'cli-1' });
    expect(screen.getByRole('alert').textContent).toMatch(/fiado em aberto/);
    expect(screen.getByRole('alert').textContent).toMatch(/carrinho foi mantido/);
  });

  it('sem rede não identifica cliente nem vende a prazo', async () => {
    const { vendas, clientes } = montar(livre, { online: false });
    await ler();
    fireEvent.keyDown(campo(), { key: 'F2' });
    expect((screen.getByLabelText(/Buscar cliente/) as HTMLInputElement).disabled).toBe(true);
    expect((screen.getByLabelText(/5 · Fiado/) as HTMLInputElement).disabled).toBe(true);
    fireEvent.keyDown(painel(), { key: '5' });
    expect(screen.getByRole('alert').textContent).toMatch(/com a rede disponível/);
    expect(clientes.buscar).not.toHaveBeenCalled();
    expect(vendas.finalizar).not.toHaveBeenCalled();
  });
});
