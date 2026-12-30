import { ErroApi, type DevolucaoRegistrada, type ElegibilidadeDevolucao, type VendaRegistrada } from '@mercadinho/contracts';
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Devolucao, type ServicoDevolucaoPdv } from './Devolucao';

afterEach(cleanup);

const venda = { id: 'v1', numero: 7, total: 100, criadoEm: '2026-12-14T10:00:00Z', fiado: 60 } as VendaRegistrada;
const elegibilidade = (o: Partial<ElegibilidadeDevolucao> = {}): ElegibilidadeDevolucao => ({
  vendaId: 'v1',
  numero: 7,
  situacao: 'CONCLUIDA',
  itens: [{ vendaItemId: 'i1', produtoId: 'p1', sku: 'A', descricao: 'Arroz', unidade: 'UN', quantidade: 10, quantidadeDevolvida: 0, quantidadeElegivel: 10, total: 100, valorDevolvido: 0, valorElegivel: 100 }],
  meios: [{ meio: 'DINHEIRO', pago: 40, restituido: 0, elegivel: 40 }],
  saldoFiadoEmAberto: 60,
  politicaExcedenteFiado: null,
  ...o,
});
const registrada = { numero: 1, valorTotal: 80, valorAbatido: 60, restituicoes: [{ id: 'r', meio: 'DINHEIRO', valor: 20, referenciaExterna: null }] } as unknown as DevolucaoRegistrada;

function montar(el: ElegibilidadeDevolucao, extra: Partial<ServicoDevolucaoPdv> = {}, turnoId: string | null = 't1') {
  const servico: ServicoDevolucaoPdv = {
    vendas: vi.fn(async () => [venda]),
    elegibilidade: vi.fn(async () => el),
    devolver: vi.fn(async () => registrada),
    ...extra,
  };
  render(<Devolucao servico={servico} turnoId={turnoId} />);
  return servico;
}
async function abrirVenda() {
  fireEvent.click(await screen.findByRole('button', { name: /Venda 7/ }));
  await screen.findByRole('form', { name: 'Registrar devolução' });
}
const preencher = (rotulo: RegExp, valor: string) => fireEvent.change(screen.getByLabelText(rotulo), { target: { value: valor } });

describe('Devolucao', () => {
  const antiga = { ...venda, id: 'v-antiga', numero: 3 } as VendaRegistrada;
  const buscar = (numero: string) => {
    preencher(/Número da venda/, numero);
    fireEvent.click(screen.getByRole('button', { name: 'Buscar' }));
  };

  it('acha pelo número uma venda que não está entre as recentes', async () => {
    const vendas = vi.fn(async (filtro?: { numero?: number }) => (filtro?.numero === 3 ? [antiga] : [venda]));
    const servico = montar(elegibilidade(), { vendas });
    await screen.findByRole('button', { name: /Venda 7/ });
    buscar('3');
    fireEvent.click(await screen.findByRole('button', { name: /Venda 3/ }));
    expect(vendas).toHaveBeenCalledWith({ numero: 3 });
    await screen.findByRole('form', { name: 'Registrar devolução' });
    expect(servico.elegibilidade).toHaveBeenCalledWith('v-antiga');
  });

  it('avisa quando o número não existe na loja e volta à lista ao apagar', async () => {
    montar(elegibilidade(), { vendas: vi.fn(async (filtro?: { numero?: number }) => (filtro ? [] : [venda])) });
    await screen.findByRole('button', { name: /Venda 7/ });
    buscar('99');
    expect(await screen.findByText('Venda 99 não encontrada nesta loja.')).toBeTruthy();
    preencher(/Número da venda/, '');
    expect(screen.getByRole('button', { name: /Venda 7/ })).toBeTruthy();
  });

  it('descarta a resposta de um número que o operador já trocou', async () => {
    let responder: (v: VendaRegistrada[]) => void = () => {};
    montar(elegibilidade(), {
      vendas: vi.fn((filtro?: { numero?: number }) =>
        filtro ? new Promise<VendaRegistrada[]>((r) => (responder = r)) : Promise.resolve([venda]),
      ),
    });
    await screen.findByRole('button', { name: /Venda 7/ });
    buscar('3');
    preencher(/Número da venda/, '7');
    await act(async () => responder([antiga]));
    expect(screen.queryByRole('button', { name: /Venda 3/ })).toBeNull();
    expect(screen.getByRole('button', { name: /Venda 7/ })).toBeTruthy();
  });

  it('mostra o abatimento do fiado e bloqueia o excedente enquanto a política não existe', async () => {
    const servico = montar(elegibilidade());
    await abrirVenda();
    preencher(/Devolver \(Arroz\)/, '8');
    expect(screen.getByText(/Valor devolvido: R\$\s80,00/)).toBeTruthy();
    expect(screen.getByText(/abatido nesta devolução: R\$\s60,00/)).toBeTruthy();
    expect(screen.getByRole('alert').textContent).toMatch(/não aprovou a política/);
    expect((screen.getByRole('button', { name: 'Registrar devolução' }) as HTMLButtonElement).disabled).toBe(true);
    expect(servico.devolver).not.toHaveBeenCalled();
  });

  it('com política aprovada, restitui o excedente em dinheiro e mostra o resultado', async () => {
    const servico = montar(elegibilidade({ politicaExcedenteFiado: 'RESTITUIR' }));
    await abrirVenda();
    preencher(/Devolver \(Arroz\)/, '8');
    preencher(/Motivo/, 'embalagem violada');
    expect((screen.getByLabelText(/Dinheiro/) as HTMLInputElement).value).toBe('20,00');
    fireEvent.submit(screen.getByRole('form', { name: 'Registrar devolução' }));
    await waitFor(() => expect(screen.getByRole('status').textContent).toMatch(/Devolução 1 registrada.*abatidos do saldo de fiado/));
    expect(servico.devolver).toHaveBeenCalledWith('v1', expect.objectContaining({
      turnoId: 't1',
      motivo: 'embalagem violada',
      itens: [{ vendaItemId: 'i1', quantidade: 8, destino: 'REVENDA' }],
      restituicoes: [{ meio: 'DINHEIRO', valor: 20 }],
    }));
  });

  it('reenvia com a mesma chave depois de falha de rede', async () => {
    const devolver = vi.fn().mockRejectedValueOnce(new Error('rede')).mockResolvedValue(registrada);
    montar(elegibilidade({ politicaExcedenteFiado: 'RESTITUIR' }), { devolver });
    await abrirVenda();
    preencher(/Devolver \(Arroz\)/, '8');
    preencher(/Motivo/, 'defeito');
    fireEvent.submit(screen.getByRole('form', { name: 'Registrar devolução' }));
    await waitFor(() => expect(screen.getByRole('alert').textContent).toMatch(/não é duplicada/));
    fireEvent.submit(screen.getByRole('form', { name: 'Registrar devolução' }));
    await waitFor(() => expect(devolver).toHaveBeenCalledTimes(2));
    expect(devolver.mock.calls[1]![1].chaveOperacao).toBe(devolver.mock.calls[0]![1].chaveOperacao);
  });

  it('recusa quantidade acima do elegível, motivo vazio e soma divergente sem chamar a API', async () => {
    const servico = montar(elegibilidade({ politicaExcedenteFiado: 'RESTITUIR' }));
    await abrirVenda();
    preencher(/Devolver \(Arroz\)/, '11');
    fireEvent.submit(screen.getByRole('form', { name: 'Registrar devolução' }));
    expect(screen.getByRole('alert').textContent).toMatch(/acima do elegível/);
    preencher(/Devolver \(Arroz\)/, '8');
    fireEvent.submit(screen.getByRole('form', { name: 'Registrar devolução' }));
    expect(screen.getByRole('alert').textContent).toMatch(/motivo/);
    preencher(/Motivo/, 'x');
    preencher(/Dinheiro/, '10');
    fireEvent.submit(screen.getByRole('form', { name: 'Registrar devolução' }));
    expect(screen.getByRole('alert').textContent).toMatch(/somam R\$\s10,00.*R\$\s20,00/);
    expect(servico.devolver).not.toHaveBeenCalled();
  });

  it('mostra o erro da API e avisa quando não há turno aberto', async () => {
    const devolver = vi.fn().mockRejectedValue(new ErroApi(409, 'SALDO_CAIXA_INSUFICIENTE', 'Saldo do caixa insuficiente.'));
    montar(elegibilidade({ saldoFiadoEmAberto: null }), { devolver }, null);
    expect(screen.getByText(/Nenhum turno aberto/)).toBeTruthy();
    await abrirVenda();
    preencher(/Devolver \(Arroz\)/, '1');
    preencher(/Motivo/, 'x');
    fireEvent.submit(screen.getByRole('form', { name: 'Registrar devolução' }));
    expect(screen.getByRole('alert').textContent).toMatch(/Abra o caixa/);
    expect(devolver).not.toHaveBeenCalled();
  });

  it('item vendido em promoção mostra a origem e a prévia usa o total já com desconto, não o preço de tabela', async () => {
    const el = elegibilidade({
      saldoFiadoEmAberto: null,
      politicaExcedenteFiado: null,
      itens: [{
        vendaItemId: 'i1', produtoId: 'p1', sku: 'A', descricao: 'Arroz', unidade: 'UN', quantidade: 2, quantidadeDevolvida: 0,
        quantidadeElegivel: 2, total: 40, valorDevolvido: 0, valorElegivel: 40, precoUnitario: 25, descontoPromocional: 10,
        promocoes: [
          { promocaoId: 'pr1', ordem: 1, nome: 'Arroz 20%', tipo: 'PERCENTUAL', valorRegra: 20, quantidadeMinima: 1, prioridade: 10, acumulavel: true, desconto: 10 },
        ],
      }],
      meios: [{ meio: 'DINHEIRO', pago: 40, restituido: 0, elegivel: 40 }],
    });
    montar(el);
    await abrirVenda();
    const nota = screen.getByRole('note').textContent ?? '';
    expect(nota).toMatch(/Vendido em promoção \(preço de tabela R\$\s25,00\): Arroz 20% −R\$\s10,00/);
    expect(nota).toMatch(/proporcional ao total da linha \(R\$\s40,00\)/);
    preencher(/Devolver \(Arroz\)/, '1');
    expect(screen.getByText(/Valor devolvido: R\$\s20,00/)).toBeTruthy();
  });

  it('item sem promoção não mostra a nota', async () => {
    montar(elegibilidade());
    await abrirVenda();
    expect(screen.queryByRole('note')).toBeNull();
  });
});
