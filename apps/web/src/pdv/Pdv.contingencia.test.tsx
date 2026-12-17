import type { NovaVenda, Produto, TurnoCaixa } from '@mercadinho/contracts';
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Pdv, type ContingenciaPdv, type ServicoVendasPdv } from './Pdv';

afterEach(cleanup);

const arroz: Produto = { id: 'p1', sku: 'ARROZ5', descricao: 'Arroz 5kg', unidade: 'UN', preco: 24.9, ativo: true, codigos: [{ id: 'c1', codigo: '7891000100103' }] };
const turno = { id: 't1', terminal: 'PDV-1', operadorId: 'u1', status: 'ABERTO' } as TurnoCaixa;
const catalogo = {
  porCodigo: vi.fn(async () => arroz),
  buscar: vi.fn(async () => [arroz]),
};

const campo = () => screen.getByLabelText(/Código de barras/) as HTMLInputElement;
const painel = () => screen.getByRole('dialog').firstElementChild!;
async function ler() {
  fireEvent.change(campo(), { target: { value: '7891000100103' } });
  await act(async () => {
    fireEvent.keyDown(campo(), { key: 'Enter' });
  });
}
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

type Guardar = ContingenciaPdv['guardar'];
function montar(opcoes: { online?: boolean; contingencia?: Partial<ContingenciaPdv> | null; bloqueioFechamento?: string | null; aoFecharTurno?: () => void } = {}) {
  const vendas: ServicoVendasPdv = { finalizar: vi.fn(), localizarPorReferencia: vi.fn(async () => null), ultimaDoTurno: vi.fn(async () => null) };
  const guardar = vi.fn<Guardar>(async () => ({ numeroLocal: 3 }));
  const contingencia: ContingenciaPdv | undefined =
    opcoes.contingencia === null
      ? undefined
      : { motivoBloqueio: null, aceitaCartaoPix: false, versaoPolitica: 2, situacao: '', guardar, ...opcoes.contingencia };
  render(
    <Pdv
      catalogo={catalogo}
      loja="Loja"
      operador="Ana"
      turno={turno}
      online={opcoes.online ?? false}
      vendas={vendas}
      contingencia={contingencia}
      bloqueioFechamento={opcoes.bloqueioFechamento}
      aoFecharTurno={opcoes.aoFecharTurno}
    />,
  );
  return { vendas, guardar };
}

describe('PDV sem rede: contingência do caixa (PDV-04)', () => {
  it('venda em dinheiro permitida: guarda no aparelho com a chave e o horário, não chama a API e limpa o carrinho', async () => {
    const { vendas, guardar } = montar();
    await ler();
    abrirRecebimento('1');
    fireEvent.change(screen.getByLabelText(/Valor recebido/), { target: { value: '50' } });
    await confirmar();

    expect(vendas.finalizar).not.toHaveBeenCalled();
    expect(guardar).toHaveBeenCalledTimes(1);
    const [venda, info] = guardar.mock.calls[0]!;
    const corpo = venda as NovaVenda;
    expect(corpo).toMatchObject({ turnoId: 't1', pagamentos: [{ meio: 'DINHEIRO', valor: 50 }], itens: [{ produtoId: 'p1', quantidade: 1, precoEsperado: 24.9 }] });
    expect(corpo.chaveOperacao.length).toBeGreaterThan(8);
    expect(Date.parse(corpo.contingencia!.realizadaEm)).not.toBeNaN();
    expect(info).toMatchObject({ totalCentavos: 2490, meios: ['DINHEIRO'], terminal: 'PDV-1', versaoPolitica: 2 });

    expect(await screen.findByText(/Venda guardada · contingência nº 3/)).toBeTruthy();
    expect(screen.getByTestId('troco-final').textContent).toMatch(/25,10/);
    expect(screen.getByText(/só vale depois de enviada/)).toBeTruthy();
    fireEvent.click(screen.getByText(/Nova venda/));
    expect(screen.getByTestId('total').textContent).toMatch(/0,00/);
  });

  it('sem contingência configurada o comportamento antigo se mantém: recusa e mantém o carrinho', async () => {
    const { vendas } = montar({ contingencia: null });
    await ler();
    abrirRecebimento('1');
    await confirmar();
    expect(screen.getByRole('alert').textContent).toMatch(/só é registrada com a rede/);
    expect(vendas.finalizar).not.toHaveBeenCalled();
    expect(screen.queryByText(/Venda guardada/)).toBeNull();
  });

  it('política da loja bloqueando: mostra o motivo, não guarda e mantém o carrinho', async () => {
    const { guardar } = montar({ contingencia: { motivoBloqueio: 'A loja não permite vender sem rede.' } });
    await ler();
    abrirRecebimento('1');
    await confirmar();
    expect(screen.getByRole('alert').textContent).toMatch(/A loja não permite vender sem rede/);
    expect(guardar).not.toHaveBeenCalled();
    fireEvent.keyDown(painel(), { key: 'Escape' });
    expect(screen.getAllByText(/Arroz 5kg/).length).toBeGreaterThan(0);
  });

  it('loja só com dinheiro: cartão e Pix nem podem ser escolhidos sem rede, e a venda não é guardada', async () => {
    const { guardar } = montar({ contingencia: { aceitaCartaoPix: false } });
    await ler();
    fireEvent.keyDown(campo(), { key: 'F2' });
    for (const nome of [/2 · Cartão de débito/, /3 · Cartão de crédito/, /4 · Pix/]) {
      expect((screen.getByLabelText(nome) as HTMLInputElement).disabled).toBe(true);
    }
    expect((screen.getByLabelText(/1 · Dinheiro/) as HTMLInputElement).disabled).toBe(false);
    fireEvent.keyDown(painel(), { key: '4' });
    expect(screen.getByRole('alert').textContent).toMatch(/só aceita dinheiro/);
    expect((screen.getByLabelText(/1 · Dinheiro/) as HTMLInputElement).checked).toBe(true);
    fireEvent.keyDown(painel(), { key: 'Enter' });
    expect(screen.queryByLabelText(/Referência da operação/)).toBeNull();
    expect(guardar).not.toHaveBeenCalled();
  });

  it('com rede ou com a política ligada, cartão e Pix continuam disponíveis', async () => {
    montar({ contingencia: { aceitaCartaoPix: true } });
    await ler();
    fireEvent.keyDown(campo(), { key: 'F2' });
    expect((screen.getByLabelText(/4 · Pix/) as HTMLInputElement).disabled).toBe(false);
    cleanup();
    montar({ online: true, contingencia: { aceitaCartaoPix: false } });
    await ler();
    fireEvent.keyDown(campo(), { key: 'F2' });
    expect((screen.getByLabelText(/4 · Pix/) as HTMLInputElement).disabled).toBe(false);
  });

  it('Pix com a política ligada guarda a referência já confirmada', async () => {
    const { guardar } = montar({ contingencia: { aceitaCartaoPix: true } });
    await ler();
    abrirRecebimento('4');
    fireEvent.change(screen.getByLabelText(/Referência da operação/), { target: { value: 'TX-123' } });
    await confirmar();
    expect(guardar).toHaveBeenCalledTimes(1);
    expect((guardar.mock.calls[0]![0] as NovaVenda).pagamentos[0]).toMatchObject({ meio: 'PIX', referenciaExterna: 'TX-123' });
    expect(guardar.mock.calls[0]![1].meios).toEqual(['PIX']);
  });

  it('falha ao guardar no aparelho não limpa o carrinho e avisa que a venda NÃO foi registrada', async () => {
    const guardar = vi.fn<Guardar>(async () => {
      throw new Error('armazenamento cheio');
    });
    montar({ contingencia: { guardar } });
    await ler();
    abrirRecebimento('1');
    await confirmar();
    expect(screen.getByRole('alert').textContent).toMatch(/NÃO foi registrada/);
    expect(screen.getByRole('alert').textContent).toMatch(/armazenamento cheio/);
  });

  it('fiado continua indisponível e o aviso de contingência aparece no cabeçalho e no pagamento', async () => {
    montar({ contingencia: { situacao: 'Contingência: 2 venda(s) aguardando envio (R$ 50,00) e 0 com problema (R$ 0,00). Veja a aba Contingência.' } });
    expect(screen.getByTestId('situacao-contingencia').textContent).toMatch(/2 venda\(s\) aguardando envio/);
    expect(screen.getByText(/vendas avulsas seguem em contingência/)).toBeTruthy();
    await ler();
    fireEvent.keyDown(campo(), { key: 'F2' });
    expect(screen.getByText(/contingência\. A venda fica guardada neste aparelho/)).toBeTruthy();
    expect(screen.getByText(/Fiado — indisponível/)).toBeTruthy();
  });

  it('com rede, a venda continua indo à API e nada é guardado', async () => {
    const { vendas, guardar } = montar({ online: true });
    vi.mocked(vendas.finalizar).mockRejectedValue(new TypeError('Failed to fetch'));
    await ler();
    abrirRecebimento('1');
    await confirmar();
    expect(vendas.finalizar).toHaveBeenCalledTimes(1);
    expect(guardar).not.toHaveBeenCalled();
    expect(screen.getByRole('alert').textContent).toMatch(/Sem confirmação do servidor/);
  });

  it('turno com venda de contingência por enviar não fecha: mostra o motivo no lugar de fechar (botão e F10)', async () => {
    const aoFecharTurno = vi.fn();
    montar({ bloqueioFechamento: 'Há 2 venda(s) de contingência sem confirmação (R$ 50,00).', aoFecharTurno });
    fireEvent.click(screen.getByText(/Fechar turno/));
    expect(screen.getByText(/Há 2 venda\(s\) de contingência/).textContent).toMatch(/sem confirmação/);
    fireEvent.keyDown(campo(), { key: 'F10' });
    expect(aoFecharTurno).not.toHaveBeenCalled();
  });

  it('sem bloqueio, fechar o turno segue o fluxo normal', async () => {
    const aoFecharTurno = vi.fn();
    montar({ online: true, bloqueioFechamento: null, aoFecharTurno });
    fireEvent.click(screen.getByText(/Fechar turno/));
    await waitFor(() => expect(aoFecharTurno).toHaveBeenCalledTimes(1));
  });
});
