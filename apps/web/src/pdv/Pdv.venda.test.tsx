import { ErroApi, type Produto, type TurnoCaixa, type VendaRegistrada } from '@mercadinho/contracts';
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Pdv, type ImpressaoPdv, type ServicoVendasPdv } from './Pdv';

afterEach(cleanup);

const arroz: Produto = { id: 'p1', sku: 'ARROZ5', descricao: 'Arroz 5kg', unidade: 'UN', preco: 24.9, ativo: true, codigos: [{ id: 'c1', codigo: '7891000100103' }] };
const turno = { id: 't1', terminal: 'CAIXA-01', operadorId: 'u1', status: 'ABERTO' } as TurnoCaixa;
const catalogo = {
  porCodigo: vi.fn(async (c: string) => {
    if (c === arroz.codigos[0]!.codigo) return arroz;
    throw new ErroApi(404, 'PRODUTO_NAO_ENCONTRADO', 'x');
  }),
  buscar: vi.fn(async () => [arroz]),
};

const registrada = (meio: 'DINHEIRO' | 'PIX', valor: number, referencia: string | null = null): VendaRegistrada => ({
  id: 'v1', numero: 9, turnoId: 't1', operadorId: 'u1', status: 'CONCLUIDA', subtotal: 24.9, descontoTotal: 0, descontoAprovadorId: null,
  total: 24.9, totalPago: valor, troco: Math.round((valor - 24.9) * 100) / 100, criadoEm: '2026-12-12T15:00:00Z', origem: 'ONLINE', realizadaEm: null, clienteId: null, fiado: 0,
  itens: [{ id: 'i1', produtoId: 'p1', sku: 'ARROZ5', descricao: 'Arroz 5kg', unidade: 'UN', quantidade: 1, precoUnitario: 24.9, desconto: 0, total: 24.9 }],
  pagamentos: [{ id: 'g1', meio, valor, referenciaExterna: referencia }],
});

function montar(sobrescrever: Partial<ServicoVendasPdv> = {}, imp?: Partial<ImpressaoPdv>) {
  const vendas: ServicoVendasPdv = {
    finalizar: vi.fn(async () => registrada('DINHEIRO', 50)),
    localizarPorReferencia: vi.fn(async () => null),
    ultimaDoTurno: vi.fn(async () => null),
    ...sobrescrever,
  };
  const impressao: ImpressaoPdv = { imprimir: vi.fn(async () => ({ ok: true as const })), ...imp };
  render(<Pdv catalogo={catalogo} loja="Loja" operador="Ana" turno={turno} vendas={vendas} impressao={impressao} />);
  return { vendas, impressao };
}

const campo = () => screen.getByLabelText(/Código de barras/) as HTMLInputElement;
async function ler() {
  fireEvent.change(campo(), { target: { value: '7891000100103' } });
  await act(async () => {
    fireEvent.keyDown(campo(), { key: 'Enter' });
  });
}
const painel = () => screen.getByRole('dialog').firstElementChild!;
/** F2, escolhe a forma pela tecla e confirma com Enter: abre o recebimento. */
function abrirRecebimento(tecla: '1' | '4') {
  fireEvent.keyDown(campo(), { key: 'F2' });
  fireEvent.keyDown(painel(), { key: tecla });
  fireEvent.keyDown(painel(), { key: 'Enter' });
}
async function confirmar() {
  await act(async () => {
    fireEvent.keyDown(painel(), { key: 'Enter' });
  });
}

describe('PDV: conclusão da venda (DESK-02)', () => {
  it('dinheiro: envia a venda com chave, calcula o troco, imprime com gaveta e limpa o carrinho', async () => {
    const { vendas, impressao } = montar();
    await ler();
    abrirRecebimento('1');
    fireEvent.change(screen.getByLabelText(/Valor recebido/), { target: { value: '50' } });
    expect(screen.getByTestId('troco').textContent).toMatch(/25,10/);
    await confirmar();
    expect(vendas.finalizar).toHaveBeenCalledTimes(1);
    const corpo = vi.mocked(vendas.finalizar).mock.calls[0]![0];
    expect(corpo).toMatchObject({ turnoId: 't1', itens: [{ produtoId: 'p1', quantidade: 1, precoEsperado: 24.9 }], pagamentos: [{ meio: 'DINHEIRO', valor: 50 }] });
    expect(corpo.chaveOperacao.length).toBeGreaterThan(8);
    expect(await screen.findByText(/Venda 9 registrada/)).toBeTruthy();
    await waitFor(() => expect(screen.getByText(/Comprovante impresso/)).toBeTruthy());
    expect(impressao.imprimir).toHaveBeenCalledWith(expect.objectContaining({ numero: 9, terminal: 'CAIXA-01' }), { reimpressao: false, abrirGaveta: true });
    fireEvent.keyDown(painel(), { key: 'Enter' });
    expect(screen.getByTestId('total').textContent).toMatch(/0,00/);
  });

  it('dinheiro menor que o total é recusado sem chamar a API', async () => {
    const { vendas } = montar();
    await ler();
    abrirRecebimento('1');
    fireEvent.change(screen.getByLabelText(/Valor recebido/), { target: { value: '10' } });
    await confirmar();
    expect(screen.getByRole('alert').textContent).toMatch(/menor que o total/);
    expect(vendas.finalizar).not.toHaveBeenCalled();
  });

  it('impressora com falha mantém a venda registrada; reimprimir não chama a venda de novo nem abre a gaveta', async () => {
    const imprimir = vi
      .fn()
      .mockResolvedValueOnce({ ok: false, codigo: 'INDISPONIVEL', mensagem: 'Impressora indisponível (ECONNREFUSED).' })
      .mockResolvedValue({ ok: true });
    const { vendas } = montar({}, { imprimir });
    await ler();
    abrirRecebimento('1');
    await confirmar();
    await waitFor(() => expect(screen.getByText(/Venda registrada, mas o comprovante não foi impresso/)).toBeTruthy());
    await act(async () => {
      fireEvent.keyDown(painel(), { key: 'F9' });
    });
    await waitFor(() => expect(screen.getByText(/Comprovante impresso/)).toBeTruthy());
    expect(imprimir).toHaveBeenLastCalledWith(expect.objectContaining({ numero: 9 }), { reimpressao: true, abrirGaveta: false });
    expect(vendas.finalizar).toHaveBeenCalledTimes(1);
  });

  it('F9 na tela de venda reimprime a última venda do turno buscada na API', async () => {
    const { vendas, impressao } = montar({ ultimaDoTurno: vi.fn(async () => registrada('PIX', 24.9, 'TX1')) });
    fireEvent.keyDown(campo(), { key: 'F9' });
    await waitFor(() => expect(impressao.imprimir).toHaveBeenCalled());
    expect(vendas.ultimaDoTurno).toHaveBeenCalledWith('t1');
    expect(impressao.imprimir).toHaveBeenCalledWith(expect.objectContaining({ numero: 9 }), { reimpressao: true, abrirGaveta: false });
    expect(vendas.finalizar).not.toHaveBeenCalled();
  });

  it('Pix com timeout: trava o carrinho, consulta pela referência e reenvia com a mesma chave', async () => {
    const finalizar = vi.fn().mockRejectedValueOnce(new TypeError('Failed to fetch')).mockResolvedValue(registrada('PIX', 24.9, 'TX-123'));
    const { vendas } = montar({ finalizar });
    await ler();
    abrirRecebimento('4');
    fireEvent.change(screen.getByLabelText(/Referência da operação/), { target: { value: 'TX-123' } });
    await confirmar();
    expect(screen.getByRole('alert').textContent).toMatch(/Sem confirmação do servidor/);
    const chave = finalizar.mock.calls[0]![0].chaveOperacao;
    fireEvent.keyDown(painel(), { key: 'Escape' });
    // carrinho travado enquanto a venda está incerta
    fireEvent.keyDown(campo(), { key: 'Delete' });
    expect(screen.getByRole('status').textContent).toMatch(/sem confirmação/);
    expect(screen.getByTestId('total').textContent).toMatch(/24,90/);
    fireEvent.keyDown(campo(), { key: 'F2' });
    await confirmar();
    expect(vendas.localizarPorReferencia).toHaveBeenCalledWith('TX-123');
    expect(finalizar).toHaveBeenCalledTimes(2);
    expect(finalizar.mock.calls[1]![0].chaveOperacao).toBe(chave);
    expect(await screen.findByText(/Venda 9 registrada/)).toBeTruthy();
  });

  it('Pix confirmado no servidor depois do timeout: não reenvia a venda', async () => {
    const finalizar = vi.fn().mockRejectedValue(new TypeError('timeout'));
    const { vendas } = montar({ finalizar, localizarPorReferencia: vi.fn(async () => registrada('PIX', 24.9, 'TX-9')) });
    await ler();
    abrirRecebimento('4');
    fireEvent.change(screen.getByLabelText(/Referência da operação/), { target: { value: 'TX-9' } });
    await confirmar();
    await confirmar();
    expect(vendas.localizarPorReferencia).toHaveBeenCalledWith('TX-9');
    expect(finalizar).toHaveBeenCalledTimes(1);
    expect(await screen.findByText(/Venda 9 registrada/)).toBeTruthy();
  });

  it('recusa da API (estoque) mantém o carrinho e libera para nova tentativa', async () => {
    const finalizar = vi.fn().mockRejectedValue(new ErroApi(409, 'ESTOQUE_INSUFICIENTE', 'Estoque insuficiente para Arroz 5kg.'));
    montar({ finalizar });
    await ler();
    abrirRecebimento('1');
    await confirmar();
    expect(screen.getByRole('alert').textContent).toMatch(/Venda não registrada: Estoque insuficiente.*carrinho foi mantido/);
    fireEvent.keyDown(painel(), { key: 'Escape' });
    expect(screen.getByTestId('total').textContent).toMatch(/24,90/);
    fireEvent.keyDown(campo(), { key: 'Delete' }); // não está travado
    expect(screen.getByTestId('total').textContent).toMatch(/0,00/);
  });

  it('sem turno aberto, não abre o pagamento', async () => {
    const vendas: ServicoVendasPdv = { finalizar: vi.fn(), localizarPorReferencia: vi.fn(), ultimaDoTurno: vi.fn() };
    render(<Pdv catalogo={catalogo} loja="L" operador="O" turno={null} vendas={vendas} />);
    await ler();
    fireEvent.keyDown(campo(), { key: 'F2' });
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(screen.getByRole('status').textContent).toMatch(/Abra o caixa/);
  });

  it('F6 lê o peso da balança e prepara a quantidade; falha da balança avisa e não trava o PDV', async () => {
    const pesar = vi.fn().mockResolvedValueOnce({ ok: true, valor: 0.35 }).mockResolvedValueOnce({ ok: false, codigo: 'INDISPONIVEL', mensagem: 'Balança indisponível.' });
    render(<Pdv catalogo={catalogo} loja="L" operador="O" turno={turno} pesar={pesar} />);
    await act(async () => {
      fireEvent.keyDown(campo(), { key: 'F6' });
    });
    expect(campo().value).toBe('0,350*');
    await act(async () => {
      fireEvent.keyDown(campo(), { key: 'F6' });
    });
    expect(screen.getByRole('status').textContent).toMatch(/Balança indisponível.*Digite a quantidade/);
  });
});
