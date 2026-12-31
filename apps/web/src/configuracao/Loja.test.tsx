import { ErroApi, type ConfiguracaoLoja } from '@mercadinho/contracts';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Loja, type ServicoLoja } from './Loja';

afterEach(cleanup);

const config: ConfiguracaoLoja = {
  loja: { id: 'l', nome: 'Mercadinho', fuso: 'America/Cuiaba' },
  politica: {
    versao: 2, descontoLimitePercentual: 5, sangriaLimite: 300, estornoLimite: null, ajusteLimite: 50,
    fiadoPrazoDias: 30, exigirTerminalCadastrado: false, atualizadaEm: null, atualizadaPor: null,
  },
  meiosPagamento: [{ meio: 'DINHEIRO', ativo: true }, { meio: 'PIX', ativo: true }],
  terminais: [{ id: 't1', codigo: 'CAIXA-01', nome: 'Frente', ativo: true, criadoEm: '2026-01-01T00:00:00Z' }],
};

function montar(extra: Partial<ServicoLoja> = {}) {
  const servico: ServicoLoja = {
    obter: vi.fn(async () => config),
    renomearLoja: vi.fn(async (nome) => ({ id: 'l', nome, fuso: 'America/Cuiaba' })),
    definirFuso: vi.fn(async (fuso) => ({ id: 'l', nome: 'Mercadinho', fuso })),
    gravarPolitica: vi.fn(async (p) => ({ ...config.politica, ...p, versao: p.versao + 1 })),
    definirMeioPagamento: vi.fn(async (meio, ativo) => config.meiosPagamento.map((m) => (m.meio === meio ? { meio, ativo } : m))),
    criarTerminal: vi.fn(async (codigo, nome) => ({ id: 't2', codigo, nome, ativo: true, criadoEm: '' })),
    atualizarTerminal: vi.fn(async (id, nome, ativo) => ({ ...config.terminais[0]!, id, nome, ativo })),
    ...extra,
  };
  const aoRenomear = vi.fn();
  render(<Loja servico={servico} aoRenomear={aoRenomear} />);
  return { servico, aoRenomear };
}
const preencher = (rotulo: RegExp, valor: string) => fireEvent.change(screen.getByLabelText(rotulo), { target: { value: valor } });
const clicar = (nome: RegExp | string) => fireEvent.click(screen.getByRole('button', { name: nome }));
const avisado = (texto: string) => waitFor(() => expect(screen.getByRole('status').textContent).toContain(texto));

describe('Loja', () => {
  it('salva o nome e avisa o aplicativo', async () => {
    const { servico, aoRenomear } = montar();
    await screen.findByDisplayValue('Mercadinho');
    fireEvent.change(screen.getByRole('textbox', { name: 'Nome da loja' }), { target: { value: '  Mercado São João  ' } });
    clicar('Salvar nome');
    await avisado('Nome da loja salvo');
    expect(servico.renomearLoja).toHaveBeenCalledWith('Mercado São João');
    expect(aoRenomear).toHaveBeenCalled();
  });

  it('mostra o fuso da loja, salva outro e avisa o aplicativo', async () => {
    const { servico, aoRenomear } = montar();
    const campo = await screen.findByRole('combobox', { name: 'Fuso horário da loja' });
    expect((campo as HTMLSelectElement).value).toBe('America/Cuiaba');
    fireEvent.change(campo, { target: { value: 'America/Sao_Paulo' } });
    clicar('Salvar fuso');
    await avisado('Fuso horário salvo');
    expect(servico.definirFuso).toHaveBeenCalledWith('America/Sao_Paulo');
    expect(aoRenomear).toHaveBeenCalled();
  });

  it('grava as alçadas com a versão lida e usa a nova versão na gravação seguinte', async () => {
    const { servico } = montar();
    await screen.findByDisplayValue('Mercadinho');
    preencher(/^Desconto sem aprovação/, '7,5');
    preencher(/^Estorno/, '1.250,00');
    preencher(/^Ajuste/, '');
    preencher(/^Prazo do fiado/, '15');
    clicar('Salvar alçadas');
    await avisado('Alçadas e fiado salvos');
    expect(servico.gravarPolitica).toHaveBeenCalledWith({
      versao: 2, descontoLimitePercentual: 7.5, sangriaLimite: 300, estornoLimite: 1250, ajusteLimite: null,
      fiadoPrazoDias: 15, exigirTerminalCadastrado: false,
    });
    clicar('Salvar alçadas');
    await waitFor(() => expect(servico.gravarPolitica).toHaveBeenLastCalledWith(expect.objectContaining({ versao: 3 })));
  });

  it('não envia percentual fora da faixa', async () => {
    const { servico } = montar();
    await screen.findByDisplayValue('Mercadinho');
    preencher(/^Desconto sem aprovação/, '120');
    clicar('Salvar alçadas');
    expect(screen.getByRole('alert').textContent).toContain('0 a 100');
    expect(servico.gravarPolitica).not.toHaveBeenCalled();
  });

  it('altera meio de pagamento e terminais', async () => {
    const { servico } = montar();
    await screen.findByDisplayValue('Mercadinho');
    fireEvent.click(screen.getByLabelText('Pix'));
    await avisado('Pix desabilitado');
    expect(servico.definirMeioPagamento).toHaveBeenCalledWith('PIX', false);
    clicar('Desativar terminal CAIXA-01');
    await avisado('Terminal CAIXA-01 desativado');
    expect(servico.atualizarTerminal).toHaveBeenCalledWith('t1', 'Frente', false);
    preencher(/^Código/, 'CAIXA-02');
    preencher(/^Nome do terminal/, 'Fundos');
    clicar('Cadastrar terminal');
    await avisado('Terminal cadastrado');
    expect(screen.getByText('CAIXA-02')).toBeTruthy();
  });

  it('mostra a recusa da API e mantém o estado anterior', async () => {
    montar({ definirMeioPagamento: async () => { throw new ErroApi(409, 'ULTIMO_MEIO_ATIVO', 'Mantenha um meio habilitado.'); } });
    await screen.findByDisplayValue('Mercadinho');
    fireEvent.click(screen.getByLabelText('Pix'));
    await waitFor(() => expect(screen.getByRole('alert').textContent).toContain('Mantenha um meio'));
    expect((screen.getByLabelText('Pix') as HTMLInputElement).checked).toBe(true);
  });
});
