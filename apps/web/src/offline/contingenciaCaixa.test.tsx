import { ErroApi, type NovaVenda, type SituacaoContingencia, type TurnoCaixa, type VendaRegistrada } from '@mercadinho/contracts';
import { act, cleanup, fireEvent, render, renderHook, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { armazenamentoMemoria } from './armazenamento';
import { PainelContingencia } from './PainelContingencia';
import { guardarPolitica, guardarTurno, lerPoliticaGuardada } from './contingencia';
import { useContingenciaCaixa } from './contingenciaCaixa';
import type { ApiEnvioVendas } from './filaVendas';

afterEach(cleanup);

const escopo = { lojaId: 'loja-1', usuarioId: 'u-1' };
const politica: SituacaoContingencia = { versao: 3, terminal: 'PDV-1', permitida: true, terminalPermitido: true, vendaAvulsa: true, cartaoPix: false, fechamento: 'MANTER_TURNO_ABERTO' };
const turno = { id: 't1', terminal: 'PDV-1' } as TurnoCaixa;

const venda = (chave: string): NovaVenda => ({
  chaveOperacao: chave,
  turnoId: 't1',
  itens: [{ produtoId: 'p1', quantidade: 1, precoEsperado: 10 }],
  pagamentos: [{ meio: 'DINHEIRO', valor: 10 }],
  contingencia: { realizadaEm: '2026-12-12T10:00:00.000Z' },
});
const info = { totalCentavos: 1000, resumo: '1 linha(s)', meios: ['DINHEIRO'], terminal: 'PDV-1', versaoPolitica: 3 };
const ok = (id: string): VendaRegistrada => ({ id, numero: 12, turnoId: 't1', total: 10, troco: 0, totalPago: 10, criadoEm: '2026-12-12T10:05:00Z' }) as VendaRegistrada;

function clientes(sobrescrever: Partial<ApiEnvioVendas> = {}, sessao: () => Promise<unknown> = async () => ({})) {
  const envio = { finalizar: vi.fn(async (v: NovaVenda) => ok(`v-${v.chaveOperacao}`)), localizarPorReferencia: vi.fn(async () => null), ...sobrescrever } as ApiEnvioVendas & {
    finalizar: ReturnType<typeof vi.fn>;
  };
  return { sessao: vi.fn(sessao), situacao: vi.fn(async () => politica), envio };
}

function usar(arm = armazenamentoMemoria(), online = false, c = clientes()) {
  const r = renderHook(({ on }) => useContingenciaCaixa({ arm, escopo, token: 'tok', apiUrl: '', online: on, clientes: c }), { initialProps: { on: online } });
  return { ...r, arm, c };
}

describe('contingência do caixa: queda, reinício e reconexão', () => {
  it('venda feita sem rede sobrevive ao reinício e é enviada uma única vez ao reconectar, com a mesma chave', async () => {
    const arm = armazenamentoMemoria();
    await guardarTurno(arm, escopo, turno);
    const sem = clientes();
    const a = usar(arm, false, sem);
    await waitFor(() => expect(a.result.current).not.toBeNull());
    await act(async () => {
      await a.result.current!.fila.enfileirar({ venda: venda('k1'), ...info });
    });
    expect(sem.envio.finalizar).not.toHaveBeenCalled(); // offline: nada enviado
    expect(a.result.current!.resumo.pendentes).toBe(1);
    a.unmount();

    // "reinício": novo hook sobre o mesmo armazenamento, ainda sem rede
    const b = usar(arm, false, sem);
    await waitFor(() => expect(b.result.current).not.toBeNull());
    expect(b.result.current!.vendas.map((v) => [v.chaveOperacao, v.estado])).toEqual([['k1', 'PENDENTE']]);
    expect(sem.envio.finalizar).not.toHaveBeenCalled();

    // a rede volta: valida a sessão, atualiza a política do terminal do turno e envia
    b.rerender({ on: true });
    await waitFor(() => expect(sem.envio.finalizar).toHaveBeenCalledTimes(1));
    await waitFor(() => expect(b.result.current!.resumo.enviadas).toBe(1));
    expect(sem.sessao).toHaveBeenCalled();
    expect(sem.situacao).toHaveBeenCalledWith('PDV-1');
    expect(sem.envio.finalizar.mock.calls[0]![0].chaveOperacao).toBe('k1');
    expect((await lerPoliticaGuardada(arm, escopo))?.situacao.versao).toBe(3);

    // novas oscilações de rede não reenviam o que já foi enviado
    b.rerender({ on: false });
    b.rerender({ on: true });
    await waitFor(() => expect(sem.sessao.mock.calls.length).toBeGreaterThan(1));
    expect(sem.envio.finalizar).toHaveBeenCalledTimes(1);
  });

  it('sessão revogada na reconexão: nada é enviado e a venda continua guardada', async () => {
    const arm = armazenamentoMemoria();
    const c = clientes({}, async () => {
      throw new ErroApi(401, 'NAO_AUTENTICADO', 'sessão revogada');
    });
    const a = usar(arm, false, c);
    await waitFor(() => expect(a.result.current).not.toBeNull());
    await act(async () => {
      await a.result.current!.fila.enfileirar({ venda: venda('k1'), ...info });
    });
    a.rerender({ on: true });
    await waitFor(() => expect(a.result.current!.sessaoInvalida).toBe(true));
    expect(c.envio.finalizar).not.toHaveBeenCalled();
    expect(a.result.current!.resumo.pendentes).toBe(1);
    expect(a.result.current!.aviso).toMatch(/Sessão encerrada ou revogada/);
  });

  it('API fora do ar na reconexão mantém tudo pendente e avisa', async () => {
    const aoFalharRede = vi.fn();
    const arm = armazenamentoMemoria();
    const c = clientes({}, async () => {
      throw new TypeError('Failed to fetch');
    });
    const r = renderHook(() => useContingenciaCaixa({ arm, escopo, token: 'tok', apiUrl: '', online: true, aoFalharRede, clientes: c }));
    await waitFor(() => expect(r.result.current?.aviso).toMatch(/Sem conexão com o servidor/));
    expect(aoFalharRede).toHaveBeenCalled();
    expect(c.envio.finalizar).not.toHaveBeenCalled();
  });

  it('conflito de estoque na reconexão vira pendência para decisão, aparece no painel e permite tentar de novo', async () => {
    const arm = armazenamentoMemoria();
    await guardarTurno(arm, escopo, turno);
    const finalizar = vi
      .fn()
      .mockRejectedValueOnce(new ErroApi(409, 'ESTOQUE_INSUFICIENTE', 'Estoque insuficiente de ARROZ5: disponível 0, pedido 1.'))
      .mockImplementation(async (v: NovaVenda) => ok(`v-${v.chaveOperacao}`));
    const c = clientes({ finalizar: finalizar as never });
    const a = usar(arm, false, c);
    await waitFor(() => expect(a.result.current).not.toBeNull());
    await act(async () => {
      await a.result.current!.fila.enfileirar({ venda: venda('k1'), ...info });
    });
    a.rerender({ on: true });
    await waitFor(() => expect(a.result.current!.resumo.comProblema).toBe(1));

    const { rerender } = render(<PainelContingencia contingencia={a.result.current!} online turnoAberto podeDescartar />);
    expect(screen.getByText(/Conflito: precisa de decisão/)).toBeTruthy();
    expect(screen.getByText(/Estoque insuficiente de ARROZ5/)).toBeTruthy();
    expect(screen.getByText(/Conferir o estoque físico/)).toBeTruthy();
    expect(screen.getByTestId('resumo-contingencia').textContent).toMatch(/1 com problema \(R\$\s?10,00\)/);

    await act(async () => {
      fireEvent.click(screen.getByText('Tentar de novo'));
    });
    await waitFor(() => expect(a.result.current!.resumo.enviadas).toBe(1));
    expect(finalizar).toHaveBeenCalledTimes(2);
    expect(finalizar.mock.calls[0]![0].chaveOperacao).toBe(finalizar.mock.calls[1]![0].chaveOperacao);
    rerender(<PainelContingencia contingencia={a.result.current!} online turnoAberto podeDescartar />);
    expect(screen.getByText(/Nenhuma venda guardada ou pendente de tratamento/)).toBeTruthy();
  });
});

describe('painel de contingência', () => {
  async function comPainel(online: boolean, podeDescartar = true) {
    const arm = armazenamentoMemoria();
    await guardarTurno(arm, escopo, turno);
    await guardarPolitica(arm, escopo, politica); // recebida na última conexão
    const c = clientes({ finalizar: vi.fn(async () => { throw new ErroApi(409, 'TURNO_FECHADO', 'O turno está fechado.'); }) as never });
    const h = usar(arm, false, c);
    await waitFor(() => expect(h.result.current).not.toBeNull());
    await act(async () => {
      await h.result.current!.fila.enfileirar({ venda: venda('k1'), ...info });
    });
    if (online) {
      h.rerender({ on: true });
      await waitFor(() => expect(h.result.current!.resumo.comProblema).toBe(1));
    }
    render(<PainelContingencia contingencia={h.result.current!} online={online} turnoAberto podeDescartar={podeDescartar} />);
    return h;
  }

  it('sem rede mostra o que é permitido, bloqueado e pendente, com texto além de cor', async () => {
    await comPainel(false);
    const lista = screen.getByRole('list', { name: 'Operações do caixa' });
    expect(lista.textContent).toMatch(/Venda avulsa em dinheiro — ✔ Permitida/);
    expect(lista.textContent).toMatch(/Venda com cartão ou Pix — ✖ Bloqueada/);
    expect(lista.textContent).toMatch(/Venda fiada ou para cliente identificado — ✖ Bloqueada/);
    expect(lista.textContent).toMatch(/Fechar turno — ✖ Bloqueada/);
    expect(lista.textContent).toMatch(/Vendas aguardando envio — ⏳ Pendente/);
    expect(screen.getByText(/Sem conexão com o servidor/)).toBeTruthy();
    expect(screen.getByText(/Aguardando envio/)).toBeTruthy();
    expect(screen.queryByText('Enviar agora')).toBeNull();
  });

  it('turno fechado na API: a venda fica guardada com a orientação e só o gerente descarta, com motivo', async () => {
    const h = await comPainel(true);
    expect(screen.getByText(/Conflito: precisa de decisão/)).toBeTruthy();
    expect(screen.getByText(/aparece como diferença do turno original/)).toBeTruthy();

    fireEvent.click(screen.getByText('Descartar com motivo'));
    fireEvent.change(screen.getByLabelText(/Motivo do descarte/), { target: { value: 'ok' } });
    await act(async () => {
      fireEvent.click(screen.getByText('Confirmar descarte'));
    });
    expect(screen.getByRole('alert').textContent).toMatch(/ao menos 5 caracteres/);
    expect(h.result.current!.resumo.descartadas).toBe(0);

    fireEvent.change(screen.getByLabelText(/Motivo do descarte/), { target: { value: 'Gerente conferiu o caixa físico' } });
    await act(async () => {
      fireEvent.click(screen.getByText('Confirmar descarte'));
    });
    expect(h.result.current!.resumo).toMatchObject({ descartadas: 1, valorDescartado: 1000 });
  });

  it('operador sem permissão de gerente só pode tentar de novo', async () => {
    await comPainel(true, false);
    expect(screen.getByText('Tentar de novo')).toBeTruthy();
    expect(screen.queryByText('Descartar com motivo')).toBeNull();
  });
});
