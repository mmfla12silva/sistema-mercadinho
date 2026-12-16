import { ErroApi, type ConciliacaoTurno, type FechamentoTurno, type TurnoCaixa } from '@mercadinho/contracts';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AbrirTurno, FecharTurno } from './Turno';

afterEach(cleanup);
const turno = { id: 't1', terminal: 'CAIXA-01', status: 'ABERTO' } as TurnoCaixa;

describe('AbrirTurno', () => {
  it('reenvia com a mesma chave depois de falha de rede e muda a chave se os dados mudarem', async () => {
    const abrir = vi.fn().mockRejectedValueOnce(new Error('rede')).mockResolvedValue(turno);
    const aoAbrir = vi.fn();
    render(<AbrirTurno abrir={abrir} terminalInicial="CAIXA-01" aoAbrir={aoAbrir} />);
    fireEvent.change(screen.getByLabelText('Fundo inicial (R$)'), { target: { value: '100,00' } });
    fireEvent.submit(screen.getByRole('form', { name: 'Abrir caixa' }));
    await waitFor(() => expect(screen.getByRole('alert').textContent).toMatch(/não é duplicada/));
    fireEvent.submit(screen.getByRole('form', { name: 'Abrir caixa' }));
    await waitFor(() => expect(aoAbrir).toHaveBeenCalledWith(turno));
    expect(abrir.mock.calls[1]![0].chaveOperacao).toBe(abrir.mock.calls[0]![0].chaveOperacao);
    expect(abrir.mock.calls[0]![0]).toMatchObject({ terminal: 'CAIXA-01', fundoInicial: 100 });
  });
  it('mostra o erro da API e recusa fundo inválido', async () => {
    const abrir = vi.fn().mockRejectedValue(new ErroApi(409, 'TERMINAL_COM_TURNO_ABERTO', 'Terminal com turno aberto.'));
    render(<AbrirTurno abrir={abrir} terminalInicial="CAIXA-01" aoAbrir={vi.fn()} />);
    fireEvent.change(screen.getByLabelText('Fundo inicial (R$)'), { target: { value: 'abc' } });
    fireEvent.submit(screen.getByRole('form', { name: 'Abrir caixa' }));
    expect(screen.getByRole('alert').textContent).toMatch(/inválido/);
    expect(abrir).not.toHaveBeenCalled();
    fireEvent.change(screen.getByLabelText('Fundo inicial (R$)'), { target: { value: '0' } });
    fireEvent.submit(screen.getByRole('form', { name: 'Abrir caixa' }));
    await waitFor(() => expect(screen.getByRole('alert').textContent).toMatch(/Terminal com turno aberto/));
  });
});

const conc = { turnoId: 't1', status: 'ABERTO', fundoInicial: 100, totalVendas: 80, totalSuprimentos: 0, totalSangrias: 0, totalDevolucoes: 0, totalRecebimentos: 0, esperado: 180, sangriasPendentes: 0, totalCartaoDebito: 0, totalCartaoCredito: 0, totalPix: 0, toleranciaDiferenca: 0 } as ConciliacaoTurno;
const fech = { esperado: 180, contado: 175, diferenca: -5, totalCartaoDebito: 10, totalCartaoCredito: 0, totalPix: 20 } as FechamentoTurno;

describe('FecharTurno', () => {
  it('fecha às cegas (campo vazio, esperado oculto), pede justificativa quando a API exige e exibe o esperado e a diferença depois', async () => {
    const fecharTurno = vi.fn().mockRejectedValueOnce(new ErroApi(422, 'JUSTIFICATIVA_OBRIGATORIA', 'x')).mockResolvedValue(fech);
    const aoFechar = vi.fn();
    render(<FecharTurno turno={turno} caixa={{ conciliacao: vi.fn(async () => conc), fecharTurno }} aoFechar={aoFechar} aoVoltar={vi.fn()} />);
    await waitFor(() => expect((screen.getByRole('button', { name: 'Fechar turno' }) as HTMLButtonElement).disabled).toBe(false));
    expect((screen.getByLabelText('Valor contado no caixa (R$)') as HTMLInputElement).value).toBe('');
    expect(screen.queryByText(/Dinheiro esperado/)).toBeNull();
    expect(screen.queryByText(/180,00/)).toBeNull();
    fireEvent.change(screen.getByLabelText('Valor contado no caixa (R$)'), { target: { value: '175' } });
    fireEvent.submit(screen.getByRole('form', { name: 'Fechar turno' }));
    await waitFor(() => expect(screen.getByRole('alert').textContent).toMatch(/exige justificativa/));
    fireEvent.change(screen.getByLabelText(/Justificativa/), { target: { value: 'troco errado' } });
    fireEvent.submit(screen.getByRole('form', { name: 'Fechar turno' }));
    expect((await screen.findByTestId('diferenca')).textContent).toMatch(/-R\$\s5,00/);
    expect(fecharTurno.mock.calls[1]![1]).toMatchObject({ valorContado: 175, justificativa: 'troco errado' });
    expect(fecharTurno.mock.calls[1]![1].chaveOperacao).not.toBe(fecharTurno.mock.calls[0]![1].chaveOperacao);
    expect(screen.getByText(/Esperado R\$\s180,00/)).toBeTruthy();
    fireEvent.click(screen.getByText('Concluir'));
    expect(aoFechar).toHaveBeenCalled();
  });
});
