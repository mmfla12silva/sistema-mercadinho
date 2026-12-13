import { ErroApi, type Produto, type Promocao, type TurnoCaixa, type VendaRegistrada } from '@mercadinho/contracts';
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Pdv, type ContingenciaPdv, type ServicoVendasPdv } from './Pdv';

afterEach(cleanup);

const arroz: Produto = { id: 'p1', sku: 'ARROZ5', descricao: 'Arroz 5kg', unidade: 'UN', preco: 10, ativo: true, codigos: [{ id: 'c1', codigo: '7891000100103' }] };
const turno = { id: 't1', terminal: 'CAIXA-01', operadorId: 'u1', status: 'ABERTO' } as TurnoCaixa;
const catalogo = {
  porCodigo: vi.fn(async (c: string) => {
    if (c === arroz.codigos[0]!.codigo) return arroz;
    throw new ErroApi(404, 'PRODUTO_NAO_ENCONTRADO', 'x');
  }),
  buscar: vi.fn(async () => [arroz]),
};

const agora = Date.now();
const iso = (deslocamentoMs: number) => new Date(agora + deslocamentoMs).toISOString();
const promocao = (extra: Partial<Promocao> = {}): Promocao => ({
  id: 'promo-1', nome: 'Arroz 10%', tipo: 'PERCENTUAL', valor: 10, quantidadeMinima: 1, prioridade: 1, acumulavel: false,
  inicio: iso(-3_600_000), fim: iso(3_600_000), situacao: 'VIGENTE', produtoIds: ['p1'], criadaPor: 'u', criadaEm: iso(-86_400_000), ...extra,
});

const registrada = (total: number, desconto: number): VendaRegistrada => ({
  id: 'v1', numero: 4, turnoId: 't1', operadorId: 'u1', status: 'CONCLUIDA', subtotal: total + desconto, descontoTotal: desconto, descontoPromocional: desconto,
  descontoAprovadorId: null, total, totalPago: total, troco: 0, criadoEm: '2026-12-15T15:00:00Z', origem: 'ONLINE', realizadaEm: null, clienteId: null, fiado: 0,
  itens: [{ id: 'i1', produtoId: 'p1', sku: 'ARROZ5', descricao: 'Arroz 5kg', unidade: 'UN', quantidade: 1, precoUnitario: 10, desconto, descontoPromocional: desconto, total, promocoes: [] }],
  pagamentos: [{ id: 'g1', meio: 'DINHEIRO', valor: total, referenciaExterna: null }],
});

const campo = () => screen.getByLabelText(/Código de barras/) as HTMLInputElement;
async function ler() {
  fireEvent.change(campo(), { target: { value: '7891000100103' } });
  await act(async () => {
    fireEvent.keyDown(campo(), { key: 'Enter' });
  });
}
const painel = () => screen.getByRole('dialog').firstElementChild!;
function abrirRecebimentoDinheiro() {
  fireEvent.keyDown(campo(), { key: 'F2' });
  fireEvent.keyDown(painel(), { key: '1' });
  fireEvent.keyDown(painel(), { key: 'Enter' });
}
async function confirmar() {
  await act(async () => {
    fireEvent.keyDown(painel(), { key: 'Enter' });
  });
}

describe('PDV: promoções (CAT-03)', () => {
  it('mostra o preço promocional e a origem, e o total já vem descontado', async () => {
    render(<Pdv catalogo={catalogo} loja="Loja" operador="Ana" promocoes={{ lista: [promocao()] }} />);
    await ler();
    expect(screen.getByTestId('total').textContent).toMatch(/9,00/);
    expect(screen.getByTestId('promocao-ARROZ5').textContent).toMatch(/Arroz 10%.*1,00/);
    expect(screen.getByTestId('desconto-promocional').textContent).toMatch(/1,00/);
  });

  it('promoção expirada ou futura não muda o preço', async () => {
    const lista = [promocao({ nome: 'Expirada', fim: iso(-1000) }), promocao({ id: 'p2', nome: 'Futura', inicio: iso(3_600_000), fim: iso(7_200_000) })];
    render(<Pdv catalogo={catalogo} loja="Loja" operador="Ana" promocoes={{ lista }} />);
    await ler();
    expect(screen.getByTestId('total').textContent).toMatch(/10,00/);
    expect(screen.queryByTestId('desconto-promocional')).toBeNull();
  });

  it('a venda envia o desconto promocional exibido como esperado e o preço de tabela', async () => {
    const vendas: ServicoVendasPdv = { finalizar: vi.fn(async () => registrada(9, 1)), localizarPorReferencia: vi.fn(async () => null), ultimaDoTurno: vi.fn(async () => null) };
    render(<Pdv catalogo={catalogo} loja="Loja" operador="Ana" turno={turno} vendas={vendas} promocoes={{ lista: [promocao()] }} />);
    await ler();
    abrirRecebimentoDinheiro();
    fireEvent.change(screen.getByLabelText(/Valor recebido/), { target: { value: '9' } });
    await confirmar();
    expect(vendas.finalizar).toHaveBeenCalledTimes(1);
    expect(vi.mocked(vendas.finalizar).mock.calls[0]![0].itens).toEqual([{ produtoId: 'p1', quantidade: 1, precoEsperado: 10, descontoPromocionalEsperado: 1 }]);
  });

  it('promoção desatualizada: a API recusa, a venda não é registrada, o carrinho fica e a lista é recarregada', async () => {
    const aoDesatualizar = vi.fn();
    const vendas: ServicoVendasPdv = {
      finalizar: vi.fn(async () => { throw new ErroApi(409, 'PROMOCAO_ALTERADA', 'A promoção de ARROZ5 não é mais a que o PDV aplicou.'); }),
      localizarPorReferencia: vi.fn(async () => null),
      ultimaDoTurno: vi.fn(async () => null),
    };
    render(<Pdv catalogo={catalogo} loja="Loja" operador="Ana" turno={turno} vendas={vendas} promocoes={{ lista: [promocao()], aoDesatualizar }} />);
    await ler();
    abrirRecebimentoDinheiro();
    fireEvent.change(screen.getByLabelText(/Valor recebido/), { target: { value: '9' } });
    await confirmar();
    expect(aoDesatualizar).toHaveBeenCalledTimes(1);
    expect(screen.getByRole('alert').textContent).toMatch(/promoções foram atualizadas/i);
    expect(screen.getByTestId('total').textContent).toMatch(/9,00/); // carrinho mantido
  });

  it('sem rede, a contingência guarda a venda com o preço promocional e o horário do cálculo', async () => {
    const guardar = vi.fn(async () => ({ numeroLocal: 1 }));
    const contingencia: ContingenciaPdv = { motivoBloqueio: null, aceitaCartaoPix: false, versaoPolitica: 3, situacao: '', guardar };
    const vendas: ServicoVendasPdv = { finalizar: vi.fn(), localizarPorReferencia: vi.fn(async () => null), ultimaDoTurno: vi.fn(async () => null) };
    render(<Pdv catalogo={catalogo} loja="Loja" operador="Ana" turno={turno} vendas={vendas} online={false} contingencia={contingencia} promocoes={{ lista: [promocao()], atualizadoEmLocal: iso(-60_000) }} />);
    await ler();
    abrirRecebimentoDinheiro();
    fireEvent.change(screen.getByLabelText(/Valor recebido/), { target: { value: '9' } });
    await confirmar();
    expect(vendas.finalizar).not.toHaveBeenCalled();
    expect(guardar).toHaveBeenCalledTimes(1);
    const [venda, info] = guardar.mock.calls[0]! as unknown as [import('@mercadinho/contracts').NovaVenda, { totalCentavos: number }];
    expect(info.totalCentavos).toBe(900);
    expect(venda.itens).toEqual([{ produtoId: 'p1', quantidade: 1, precoEsperado: 10, descontoPromocionalEsperado: 1 }]);
    expect(Number.isNaN(Date.parse(venda.contingencia!.realizadaEm))).toBe(false);
  });
});
