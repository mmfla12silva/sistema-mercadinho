import { ErroApi, type AjusteEstoque } from '@mercadinho/contracts';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AprovacaoAjustes, type ServicoAjustes } from './AprovacaoAjustes';

afterEach(cleanup);

const ajuste = (extra: Partial<AjusteEstoque> = {}): AjusteEstoque => ({
  id: 'a1', chaveOperacao: 'k1', tipo: 'CONTAGEM', status: 'PENDENTE', produtoId: 'p1', sku: 'CAFE500', descricao: 'Café torrado 500 g', unidade: 'UN',
  saldoSistema: 10, quantidadeContada: 7, variacao: -3, saldoAtual: 10, motivo: 'Contagem do corredor 2', solicitanteId: 'u1', criadoEm: '2026-12-16T15:00:00Z', ...extra,
});

function montar(podeDecidir = true, extra: Partial<ServicoAjustes> = {}, lista: AjusteEstoque[] = [ajuste()]) {
  const servico: ServicoAjustes = {
    ajustes: vi.fn(async () => lista),
    aprovarAjuste: vi.fn(async () => ajuste({ status: 'APROVADO', saldoAtual: 7 })),
    rejeitarAjuste: vi.fn(async () => ajuste({ status: 'REJEITADO' })),
    ...extra,
  };
  render(<AprovacaoAjustes servico={servico} podeDecidir={podeDecidir} />);
  return servico;
}
const preencher = (rotulo: RegExp | string, valor: string) => fireEvent.change(screen.getByLabelText(rotulo), { target: { value: valor } });

describe('Aprovação de ajustes de estoque', () => {
  it('lista pendentes por padrão e mostra variação, saldos e o efeito da aprovação', async () => {
    const servico = montar();
    expect(await screen.findByText(/Contagem · Café torrado 500 g/)).toBeTruthy();
    expect(screen.getByText(/Variação -3 UN/)).toBeTruthy();
    expect(screen.getByText(/Saldo no registro 10 · contado 7 · saldo atual 10/)).toBeTruthy();
    expect(screen.getByText(/Aprovando: saldo 10 → 7/)).toBeTruthy();
    expect(servico.ajustes).toHaveBeenCalledWith(expect.objectContaining({ status: 'PENDENTE' }));
  });

  it('avisa quando o saldo mudou desde o registro e quando a aprovação deixa o saldo negativo', async () => {
    montar(true, {}, [ajuste({ saldoAtual: 2 })]);
    expect(await screen.findByText(/O saldo mudou desde o registro/)).toBeTruthy();
    expect(screen.getByText(/Aprovando: saldo 2 → -1 \(ficará negativo\)/)).toBeTruthy();
  });

  it('aprova o ajuste e recarrega a lista', async () => {
    const servico = montar();
    fireEvent.click(await screen.findByRole('button', { name: 'Aprovar CAFE500' }));
    await screen.findByText(/Ajuste de Café torrado 500 g aprovado: saldo 7/);
    expect(servico.aprovarAjuste).toHaveBeenCalledWith('a1');
    await waitFor(() => expect(vi.mocked(servico.ajustes).mock.calls.length).toBeGreaterThan(1));
  });

  it('mostra o erro da API na aprovação (alçada superior) e recarrega', async () => {
    const aprovarAjuste = vi.fn(async () => { throw new ErroApi(403, 'ALCADA_SUPERIOR_NECESSARIA', 'Este ajuste passa da alçada da loja.'); });
    const servico = montar(true, { aprovarAjuste });
    fireEvent.click(await screen.findByRole('button', { name: 'Aprovar CAFE500' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/passa da alçada da loja/);
    await waitFor(() => expect(vi.mocked(servico.ajustes).mock.calls.length).toBeGreaterThan(1));
  });

  it('rejeição exige motivo e não altera o saldo', async () => {
    const servico = montar();
    fireEvent.click(await screen.findByRole('button', { name: 'Rejeitar CAFE500' }));
    fireEvent.submit(screen.getByRole('form', { name: 'Rejeitar ajuste CAFE500' }));
    expect(screen.getByRole('alert').textContent).toMatch(/motivo/);
    expect(servico.rejeitarAjuste).not.toHaveBeenCalled();
    preencher('Motivo da rejeição', 'Contagem feita com a prateleira aberta');
    fireEvent.submit(screen.getByRole('form', { name: 'Rejeitar ajuste CAFE500' }));
    await screen.findByText(/rejeitado. O saldo não foi alterado/);
    expect(servico.rejeitarAjuste).toHaveBeenCalledWith('a1', 'Contagem feita com a prateleira aberta');
  });

  it('filtra por situação e mostra a decisão dos já decididos, sem botões', async () => {
    const servico = montar(true, { ajustes: vi.fn(async (f) => (f?.status === 'REJEITADO' ? [ajuste({ status: 'REJEITADO', decisaoMotivo: 'Contagem errada' })] : [ajuste()])) });
    await screen.findByText(/Contagem · Café/);
    preencher('Situação', 'REJEITADO');
    await screen.findByText(/Decisão: Contagem errada/);
    expect(servico.ajustes).toHaveBeenLastCalledWith(expect.objectContaining({ status: 'REJEITADO' }));
    expect(screen.queryByRole('button', { name: /Aprovar/ })).toBeNull();
  });

  it('mostra o nome do solicitante e, sem nome, avisa que não foi identificado', async () => {
    montar(true, {}, [ajuste({ solicitanteNome: 'Maria Estoquista' }), ajuste({ id: 'a2', solicitanteNome: null })]);
    expect(await screen.findByText(/por Maria Estoquista/)).toBeTruthy();
    expect(screen.getByText(/solicitante não identificado/)).toBeTruthy();
  });

  it('ajuste acima da alçada: sem ALCADA_SUPERIOR bloqueia Aprovar (mantém Rejeitar); com ela, libera', async () => {
    const servico = montar(true, {}, [ajuste({ exigeAlcadaSuperior: true })]);
    expect(await screen.findByText('Exige alçada superior')).toBeTruthy();
    expect(screen.getByText(/Só quem tem alçada superior pode aprová-lo/)).toBeTruthy();
    expect((screen.getByRole('button', { name: 'Aprovar CAFE500' }) as HTMLButtonElement).disabled).toBe(true);
    expect((screen.getByRole('button', { name: 'Rejeitar CAFE500' }) as HTMLButtonElement).disabled).toBe(false);
    cleanup();
    render(<AprovacaoAjustes servico={servico} podeDecidir podeAlcadaSuperior />);
    const botao = (await screen.findByRole('button', { name: 'Aprovar CAFE500' })) as HTMLButtonElement;
    expect(botao.disabled).toBe(false);
    expect(screen.queryByText(/Só quem tem alçada superior/)).toBeNull();
  });

  it('quem pediu o ajuste não o aprova (só com alçada superior), mas pode rejeitar', async () => {
    const servico = montar(true, {}, [ajuste({ solicitanteId: 'eu' })]);
    cleanup();
    render(<AprovacaoAjustes servico={servico} podeDecidir usuarioId="eu" />);
    expect(await screen.findByText(/Você pediu este ajuste: outra pessoa precisa aprová-lo/)).toBeTruthy();
    expect((screen.getByRole('button', { name: 'Aprovar CAFE500' }) as HTMLButtonElement).disabled).toBe(true);
    expect((screen.getByRole('button', { name: 'Rejeitar CAFE500' }) as HTMLButtonElement).disabled).toBe(false);
    cleanup();
    render(<AprovacaoAjustes servico={servico} podeDecidir usuarioId="eu" podeAlcadaSuperior />);
    expect(((await screen.findByRole('button', { name: 'Aprovar CAFE500' })) as HTMLButtonElement).disabled).toBe(false);
    cleanup();
    render(<AprovacaoAjustes servico={servico} podeDecidir usuarioId="outro" />);
    expect(((await screen.findByRole('button', { name: 'Aprovar CAFE500' })) as HTMLButtonElement).disabled).toBe(false);
  });

  it('quem não decide vê os ajustes sem aprovar nem rejeitar', async () => {
    montar(false);
    await screen.findByText(/Contagem · Café/);
    expect(screen.queryByRole('button', { name: /Aprovar/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /Rejeitar/ })).toBeNull();
  });

  it('mostra o erro de carregamento e a lista vazia', async () => {
    montar(true, { ajustes: vi.fn(async () => { throw new ErroApi(403, 'ACESSO_NEGADO', 'Sem permissão.'); }) });
    expect((await screen.findByRole('alert')).textContent).toMatch(/Sem permissão/);
    cleanup();
    montar(true, {}, []);
    expect(await screen.findByText('Nenhum ajuste encontrado.')).toBeTruthy();
  });
});
