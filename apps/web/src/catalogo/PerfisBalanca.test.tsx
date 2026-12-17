import { ErroApi, type LeituraEtiqueta, type PerfilBalanca, type Produto } from '@mercadinho/contracts';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { PerfisBalanca, type ServicoBalanca } from './PerfisBalanca';

afterEach(cleanup);

const perfil = (extra: Partial<PerfilBalanca> = {}): PerfilBalanca => ({
  id: 'b1', nome: 'Balança do açougue', equipamento: 'Toledo Prix 3', prefixo: '2', tamanhoCodigo: 5, tamanhoValor: 6, tipoValor: 'PESO', unidadePeso: 'G', casasValor: 0, digitoEan: true, ativo: true, ...extra,
});
const leitura: LeituraEtiqueta = {
  perfilId: 'b1', equipamento: 'Toledo Prix 3', produto: { id: 'p1', sku: 'ALC1', descricao: 'Alcatra', unidade: 'KG' } as Produto,
  quantidade: 1.25, precoUnitario: 40, total: 50, totalEtiqueta: 50, diferencaCentavos: 0, saldo: 8, saldoSuficiente: true,
};

function montar(extra: Partial<ServicoBalanca> = {}, podeEditar = true, lista: PerfilBalanca[] = [perfil()]) {
  const servico: ServicoBalanca = {
    perfis: vi.fn(async () => lista),
    criarPerfil: vi.fn(async (p) => perfil({ ...p, id: 'b2' } as Partial<PerfilBalanca>)),
    alterarPerfil: vi.fn(async (_id, p) => perfil({ ...p } as Partial<PerfilBalanca>)),
    interpretarEtiqueta: vi.fn(async () => leitura),
    ...extra,
  };
  render(<PerfisBalanca servico={servico} podeEditar={podeEditar} />);
  return servico;
}
const preencher = (rotulo: RegExp | string, valor: string) => fireEvent.change(screen.getByLabelText(rotulo), { target: { value: valor } });

describe('Perfis de balança', () => {
  it('lista o layout de cada equipamento', async () => {
    montar();
    expect(await screen.findByText('Balança do açougue')).toBeTruthy();
    expect(screen.getByText(/Prefixo 2 · código 5 · valor 6 \(peso em G, 0 casas\) · com dígito/)).toBeTruthy();
  });

  it('avisa quando não há perfil', async () => {
    montar({}, true, []);
    expect(await screen.findByText(/Nenhum perfil cadastrado/)).toBeTruthy();
  });

  it('confere as 13 posições antes de chamar a API e cadastra o perfil', async () => {
    const servico = montar();
    await screen.findByText('Balança do açougue');
    preencher('Nome do perfil', 'Balança do caixa');
    preencher('Equipamento homologado', 'Filizola');
    preencher(/Dígitos do valor/, '5');
    fireEvent.submit(screen.getByRole('form', { name: 'Novo perfil' }));
    expect(screen.getByRole('alert').textContent).toMatch(/somam 12; devem somar 13/);
    preencher(/Dígitos do valor/, '6');
    fireEvent.submit(screen.getByRole('form', { name: 'Novo perfil' }));
    await screen.findByText(/Perfil Balança do caixa cadastrado/);
    expect(servico.criarPerfil).toHaveBeenCalledWith(expect.objectContaining({ nome: 'Balança do caixa', equipamento: 'Filizola', prefixo: '2', tamanhoCodigo: 5, tamanhoValor: 6, tipoValor: 'PESO', unidadePeso: 'G', digitoEan: true }));
  });

  it('perfil de total não envia unidade de peso', async () => {
    const servico = montar();
    await screen.findByText('Balança do açougue');
    preencher('Nome do perfil', 'Etiqueta de total');
    preencher('Equipamento homologado', 'Toledo');
    preencher(/O valor da etiqueta é/, 'TOTAL');
    expect(screen.queryByLabelText('Unidade do peso')).toBeNull();
    fireEvent.submit(screen.getByRole('form', { name: 'Novo perfil' }));
    await waitFor(() => expect(servico.criarPerfil).toHaveBeenCalledWith(expect.objectContaining({ tipoValor: 'TOTAL', unidadePeso: null })));
  });

  it('edita e inativa um perfil', async () => {
    const servico = montar();
    fireEvent.click(await screen.findByRole('button', { name: 'Editar Balança do açougue' }));
    fireEvent.click(screen.getByLabelText('Perfil ativo'));
    fireEvent.submit(screen.getByRole('form', { name: 'Editar perfil' }));
    await screen.findByText(/Perfil Balança do açougue atualizado/);
    expect(servico.alterarPerfil).toHaveBeenCalledWith('b1', expect.objectContaining({ ativo: false }));
  });

  it('mostra o erro da API ao salvar', async () => {
    montar({ criarPerfil: vi.fn().mockRejectedValue(new ErroApi(409, 'PERFIL_BALANCA_DUPLICADO', 'Já existe perfil com este prefixo.')) });
    await screen.findByText('Balança do açougue');
    preencher('Nome do perfil', 'X');
    preencher('Equipamento homologado', 'Y');
    fireEvent.submit(screen.getByRole('form', { name: 'Novo perfil' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/Já existe perfil com este prefixo/);
  });

  it('testa uma etiqueta e mostra produto, quantidade, total e a conferência com o impresso', async () => {
    const servico = montar();
    await screen.findByText('Balança do açougue');
    preencher(/Código da etiqueta/, '2123450012508');
    fireEvent.submit(screen.getByRole('form', { name: 'Testar etiqueta' }));
    const resultado = await screen.findByLabelText('Resultado da leitura');
    expect(resultado.textContent).toMatch(/Alcatra/);
    expect(resultado.textContent).toMatch(/Quantidade 1,25 KG/);
    expect(resultado.textContent).toMatch(/R\$\s50,00 · confere com o calculado/);
    expect(servico.interpretarEtiqueta).toHaveBeenCalledWith('2123450012508');
  });

  it('recusa código que não tem 13 dígitos e mostra etiqueta não reconhecida', async () => {
    const servico = montar({ interpretarEtiqueta: vi.fn().mockRejectedValue(new ErroApi(404, 'ETIQUETA_NAO_RECONHECIDA', 'O código não é de etiqueta de balança.')) });
    await screen.findByText('Balança do açougue');
    preencher(/Código da etiqueta/, '123');
    fireEvent.submit(screen.getByRole('form', { name: 'Testar etiqueta' }));
    expect(screen.getByRole('alert').textContent).toMatch(/13 dígitos/);
    expect(servico.interpretarEtiqueta).not.toHaveBeenCalled();
    preencher(/Código da etiqueta/, '7891234567890');
    fireEvent.submit(screen.getByRole('form', { name: 'Testar etiqueta' }));
    await waitFor(() => expect(screen.getByRole('alert').textContent).toMatch(/não é de etiqueta/));
  });

  it('sem permissão só consulta', async () => {
    montar({}, false);
    await screen.findByText('Balança do açougue');
    expect(screen.queryByRole('form', { name: 'Novo perfil' })).toBeNull();
    expect(screen.queryByRole('button', { name: /Editar/ })).toBeNull();
    expect(screen.getByRole('form', { name: 'Testar etiqueta' })).toBeTruthy();
  });
});
