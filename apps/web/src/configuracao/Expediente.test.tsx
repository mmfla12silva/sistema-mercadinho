import { ErroApi, type CalendarioExpedienteLoja } from '@mercadinho/contracts';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Expediente, lerValor, type ServicoExpediente } from './Expediente';

afterEach(cleanup);

function montar(opcoes: { calendario?: CalendarioExpedienteLoja; valorMinimo?: number | null; podeEditar?: boolean; online?: boolean } & Partial<ServicoExpediente> = {}) {
  const { calendario = { datas: [], diasSemana: [] }, valorMinimo = null, podeEditar = true, online = true, ...resto } = opcoes;
  const servico: ServicoExpediente = {
    calendarioExpediente: vi.fn(async () => calendario),
    gravarCalendarioExpediente: vi.fn(async (c) => c),
    politicaIdentificacao: vi.fn(async () => ({ valorMinimo })),
    gravarPoliticaIdentificacao: vi.fn(async (v) => ({ valorMinimo: v })),
    ...resto,
  };
  render(<Expediente servico={servico} podeEditar={podeEditar} online={online} />);
  return servico;
}

describe('lerValor', () => {
  it('aceita formatos brasileiros e recusa o resto', () => {
    expect(lerValor('50')).toBe(50);
    expect(lerValor('50,5')).toBe(50.5);
    expect(lerValor('1.250,00')).toBe(1250);
    expect(lerValor('abc')).toBeNull();
    expect(lerValor('10,999')).toBeNull();
    expect(lerValor('-5')).toBeNull();
  });
});

describe('Expediente e identificação', () => {
  it('mostra o que a loja já cadastrou', async () => {
    montar({ calendario: { datas: [{ data: '2026-12-18', descricao: 'Aniversário da cidade' }], diasSemana: [1] }, valorMinimo: 150 });
    expect(await screen.findByText('18/12/2026')).toBeTruthy();
    expect(screen.getByText('Aniversário da cidade')).toBeTruthy();
    expect((screen.getByLabelText('Segunda-feira') as HTMLInputElement).checked).toBe(true);
    expect((screen.getByLabelText('Terça-feira') as HTMLInputElement).checked).toBe(false);
    expect((screen.getByLabelText(/Valor mínimo da venda/) as HTMLInputElement).value).toBe('150,00');
  });

  it('adiciona data e dia da semana e grava o calendário inteiro', async () => {
    const servico = montar();
    fireEvent.click(await screen.findByLabelText('Segunda-feira'));
    fireEvent.change(screen.getByLabelText(/Data \(feriado/), { target: { value: '2026-12-18' } });
    fireEvent.change(screen.getByLabelText('Descrição'), { target: { value: 'Feriado municipal' } });
    fireEvent.click(screen.getByRole('button', { name: 'Adicionar data' }));
    expect(screen.getByText('18/12/2026')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Salvar expediente' }));
    await screen.findByText(/Expediente salvo/);
    expect(servico.gravarCalendarioExpediente).toHaveBeenCalledWith({ datas: [{ data: '2026-12-18', descricao: 'Feriado municipal' }], diasSemana: [1] });
  });

  it('não adiciona data sem descrição nem repetida', async () => {
    montar({ calendario: { datas: [{ data: '2026-12-18', descricao: 'A' }], diasSemana: [] } });
    await screen.findByText('18/12/2026');
    fireEvent.change(screen.getByLabelText(/Data \(feriado/), { target: { value: '2026-12-19' } });
    fireEvent.click(screen.getByRole('button', { name: 'Adicionar data' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/Informe a data e a descrição/);
    fireEvent.change(screen.getByLabelText(/Data \(feriado/), { target: { value: '2026-12-18' } });
    fireEvent.change(screen.getByLabelText('Descrição'), { target: { value: 'B' } });
    fireEvent.click(screen.getByRole('button', { name: 'Adicionar data' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/já está na lista/);
  });

  it('remove uma data da lista antes de salvar', async () => {
    const servico = montar({ calendario: { datas: [{ data: '2026-12-18', descricao: 'A' }], diasSemana: [] } });
    fireEvent.click(await screen.findByRole('button', { name: 'Remover 18/12/2026' }));
    fireEvent.click(screen.getByRole('button', { name: 'Salvar expediente' }));
    await waitFor(() => expect(servico.gravarCalendarioExpediente).toHaveBeenCalledWith({ datas: [], diasSemana: [] }));
  });

  it('mostra o erro da API ao salvar o calendário', async () => {
    montar({ gravarCalendarioExpediente: vi.fn(async () => { throw new ErroApi(400, 'CALENDARIO_INVALIDO', 'A loja precisa manter ao menos um dia da semana com expediente.'); }) });
    fireEvent.click(await screen.findByRole('button', { name: 'Salvar expediente' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/ao menos um dia da semana/);
  });

  it('grava o valor mínimo de identificação e confirma o efeito', async () => {
    const servico = montar();
    fireEvent.click(await screen.findByLabelText(/Exigir cliente identificado/));
    fireEvent.change(screen.getByLabelText(/Valor mínimo da venda/), { target: { value: '200,50' } });
    fireEvent.click(screen.getByRole('button', { name: 'Salvar identificação' }));
    await screen.findByText(/exigem cliente identificado\. Vale para as próximas vendas/);
    expect(servico.gravarPoliticaIdentificacao).toHaveBeenCalledWith(200.5);
  });

  it('recusa valor zero ou inválido sem chamar a API', async () => {
    const servico = montar({ valorMinimo: 50 });
    const campo = await screen.findByLabelText(/Valor mínimo da venda/);
    fireEvent.change(campo, { target: { value: '0' } });
    fireEvent.click(screen.getByRole('button', { name: 'Salvar identificação' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/maior que zero/);
    expect(servico.gravarPoliticaIdentificacao).not.toHaveBeenCalled();
  });

  it('desmarcar volta a identificação para opcional (valor nulo)', async () => {
    const servico = montar({ valorMinimo: 50 });
    fireEvent.click(await screen.findByLabelText(/Exigir cliente identificado/));
    fireEvent.click(screen.getByRole('button', { name: 'Salvar identificação' }));
    await screen.findByText(/Identificação opcional fora do fiado/);
    expect(servico.gravarPoliticaIdentificacao).toHaveBeenCalledWith(null);
  });

  it('só consulta sem permissão ou sem rede', async () => {
    montar({ podeEditar: false });
    expect((await screen.findByRole('button', { name: 'Salvar expediente' })).hasAttribute('disabled')).toBe(true);
    expect(screen.getByRole('button', { name: 'Salvar identificação' }).hasAttribute('disabled')).toBe(true);
    cleanup();
    montar({ online: false });
    expect(await screen.findByText(/Sem conexão/)).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Salvar expediente' }).hasAttribute('disabled')).toBe(true);
  });
});
