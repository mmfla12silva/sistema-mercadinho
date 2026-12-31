import { ErroApi, type Cliente, type HistoricoCliente, type SituacaoFiadoCliente } from '@mercadinho/contracts';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Clientes, type PermissoesClientes, type ServicoClientes } from './Clientes';

afterEach(cleanup);

const maria: Cliente = {
  id: 'c1',
  nome: 'Maria da Silva',
  documento: '52998224725',
  documentoMascarado: false,
  telefone: '11999990000',
  email: null,
  ativo: true,
  criadoEm: '2026-12-10T12:00:00Z',
  atualizadoEm: null,
};
const livre: SituacaoFiadoCliente = { clienteId: 'c1', saldoEmAberto: 0, saldoVencido: 0, titulosEmAberto: 0, proximoVencimento: null, bloqueado: false };
const devendo: SituacaoFiadoCliente = { clienteId: 'c1', saldoEmAberto: 16.9, saldoVencido: 0, titulosEmAberto: 1, proximoVencimento: '2026-12-31', bloqueado: true };
const historico: HistoricoCliente = {
  clienteId: 'c1',
  fiado: devendo,
  vendas: [{ id: 'v1', numero: 2, criadoEm: '2026-12-16T15:21:00Z', total: 16.9, status: 'CONCLUIDA', fiado: 16.9 }],
  titulos: [{ id: 't1', numero: 1, vendaId: 'v1', valor: 16.9, saldo: 16.9, vencimento: '2026-12-31', prazoDias: 15, criadoEm: '2026-12-16T15:21:00Z' }],
};

const gerente: PermissoesClientes = { gerenciar: true, historico: true };
const caixa: PermissoesClientes = { gerenciar: false, historico: false };

function montar(permissoes: PermissoesClientes = gerente, extra: Partial<ServicoClientes> = {}) {
  const servico: ServicoClientes = {
    buscar: vi.fn(async () => [maria]),
    cadastrar: vi.fn(async (c) => ({ ...maria, id: 'c2', nome: c.nome, documento: c.documento })),
    alterar: vi.fn(async (_id, a) => ({ ...maria, ...a })),
    fiado: vi.fn(async () => livre),
    historico: vi.fn(async () => historico),
    ...extra,
  };
  render(<Clientes servico={servico} permissoes={permissoes} />);
  return servico;
}
const preencher = (rotulo: RegExp | string, valor: string) => fireEvent.change(screen.getByLabelText(rotulo), { target: { value: valor } });

describe('Clientes: aviso de privacidade', () => {
  it('o cadastro mostra o aviso e o contato do encarregado configurados pela loja', async () => {
    const aviso = vi.fn(async () => ({ versao: 2, encarregadoNome: 'Ana', encarregadoContato: 'dados@loja.test', avisoPrivacidade: 'Usamos seus dados para o fiado.' }));
    montar(gerente, { aviso });
    fireEvent.click(await screen.findByRole('button', { name: /Novo cliente/ }));
    const nota = await screen.findByRole('note', { name: 'Aviso de privacidade' });
    expect(nota.textContent).toMatch(/Usamos seus dados para o fiado/);
    expect(nota.textContent).toMatch(/Ana · dados@loja.test/);
  });

  it('sem aviso configurado o cadastro não mostra nada', async () => {
    montar(gerente, { aviso: vi.fn(async () => ({ versao: 0, encarregadoNome: null, encarregadoContato: null, avisoPrivacidade: null })) });
    fireEvent.click(await screen.findByRole('button', { name: /Novo cliente/ }));
    await screen.findByLabelText(/CPF ou CNPJ/);
    expect(screen.queryByRole('note', { name: 'Aviso de privacidade' })).toBeNull();
  });
});

describe('Clientes', () => {
  it('lista e busca por nome, documento ou telefone; inativos só para quem gerencia', async () => {
    const servico = montar();
    expect(await screen.findByText('Maria da Silva')).toBeTruthy();
    fireEvent.click(screen.getByLabelText(/Mostrar inativos/));
    preencher(/Buscar/, 'maria');
    await waitFor(() => expect(servico.buscar).toHaveBeenLastCalledWith('maria', { incluirInativos: true, limite: 51, deslocamento: 0 }));
  });

  it('quem só cadastra não vê "Mostrar inativos" nem o histórico', async () => {
    const servico = montar(caixa);
    fireEvent.click(await screen.findByText('Maria da Silva'));
    await screen.findByText(/Liberado para vender a prazo/);
    expect(screen.queryByLabelText(/Mostrar inativos/)).toBeNull();
    expect(screen.queryByLabelText('Histórico do cliente')).toBeNull();
    expect(screen.queryByLabelText(/CPF ou CNPJ/)).toBeNull();
    expect(screen.queryByRole('button', { name: /Inativar cliente/ })).toBeNull();
    expect(servico.historico).not.toHaveBeenCalled();
  });

  it('cadastra cliente, valida o obrigatório antes da API e só envia contato preenchido', async () => {
    const servico = montar();
    await screen.findByText('Maria da Silva');
    fireEvent.click(screen.getByRole('button', { name: 'Novo cliente' }));
    fireEvent.submit(screen.getByRole('form', { name: 'Novo cliente' }));
    expect(screen.getByRole('alert').textContent).toMatch(/Informe o nome/);
    preencher('Nome', ' João Souza ');
    fireEvent.submit(screen.getByRole('form', { name: 'Novo cliente' }));
    expect(screen.getByRole('alert').textContent).toMatch(/CPF ou CNPJ/);
    preencher(/CPF ou CNPJ/, '529.982.247-25');
    fireEvent.submit(screen.getByRole('form', { name: 'Novo cliente' }));
    await screen.findByText(/Cliente João Souza cadastrado/);
    expect(servico.cadastrar).toHaveBeenCalledWith({ nome: 'João Souza', documento: '529.982.247-25' });
  });

  it('mostra o erro da API no cadastro duplicado e não fecha o formulário', async () => {
    const servico = montar(gerente, {
      cadastrar: vi.fn(async () => {
        throw new ErroApi(409, 'CLIENTE_DUPLICADO', 'Já existe cliente com este documento: Maria da Silva.');
      }),
    });
    await screen.findByText('Maria da Silva');
    fireEvent.click(screen.getByRole('button', { name: 'Novo cliente' }));
    preencher('Nome', 'Maria');
    preencher(/CPF ou CNPJ/, '52998224725');
    fireEvent.submit(screen.getByRole('form', { name: 'Novo cliente' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/Já existe cliente com este documento/);
    expect(screen.getByRole('form', { name: 'Novo cliente' })).toBeTruthy();
    expect(servico.cadastrar).toHaveBeenCalledTimes(1);
  });

  it('mostra o bloqueio do fiado com saldo, vencimento sem mudar de dia e o histórico', async () => {
    montar(gerente, { fiado: vi.fn(async () => devendo) });
    fireEvent.click(await screen.findByText('Maria da Silva'));
    const situacao = await screen.findByTestId('situacao-fiado');
    expect(situacao.textContent).toMatch(/Bloqueado para novas vendas/);
    expect(situacao.textContent).toMatch(/saldo em aberto R\$\s16,90/);
    expect(screen.getByText(/próximo vencimento 31\/12\/2026/)).toBeTruthy();
    expect(screen.getByText(/quitação integral/)).toBeTruthy();
    expect((await screen.findByLabelText('Vendas do cliente')).textContent).toMatch(/Venda 2.*a prazo R\$\s16,90/);
    expect(screen.getByLabelText('Títulos do cliente').textContent).toMatch(/vence em 31\/12\/2026 \(prazo de 15 dias\)/);
  });

  it('cliente sem fiado aparece como liberado', async () => {
    montar();
    fireEvent.click(await screen.findByText('Maria da Silva'));
    expect((await screen.findByTestId('situacao-fiado')).textContent).toMatch(/Liberado para vender a prazo: sem fiado em aberto/);
  });

  it('altera só o contato que mudou e inativa o cliente', async () => {
    const servico = montar();
    fireEvent.click(await screen.findByText('Maria da Silva'));
    await screen.findByTestId('situacao-fiado');
    preencher('E-mail', 'maria@exemplo.test');
    fireEvent.submit(screen.getByRole('form', { name: 'Dados do cliente' }));
    await screen.findByText(/Dados do cliente salvos/);
    expect(servico.alterar).toHaveBeenCalledWith('c1', { nome: 'Maria da Silva', email: 'maria@exemplo.test' });
    fireEvent.click(screen.getByRole('button', { name: 'Inativar cliente' }));
    await waitFor(() => expect(servico.alterar).toHaveBeenLastCalledWith('c1', { ativo: false }));
  });

  it('inativar cliente com fiado em aberto mostra o motivo da API', async () => {
    montar(gerente, {
      alterar: vi.fn(async () => {
        throw new ErroApi(409, 'CLIENTE_COM_FIADO_ABERTO', 'Cliente com fiado em aberto não pode ser inativado.');
      }),
    });
    fireEvent.click(await screen.findByText('Maria da Silva'));
    await screen.findByTestId('situacao-fiado');
    fireEvent.click(screen.getByRole('button', { name: 'Inativar cliente' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/fiado em aberto/);
  });
});

describe('Clientes: lista maior que uma página', () => {
  const todos = Array.from({ length: 133 }, (_, i) => ({ ...maria, id: `n${i}`, nome: `Cliente ${String(i + 1).padStart(3, '0')}` }));
  const cartoes = () => screen.getByRole('list', { name: 'Lista de clientes' }).children.length;

  it('avisa que a lista é parcial e alcança todos os registros mantendo busca e filtro', async () => {
    // Como a API: no máximo 100 por chamada, a partir do deslocamento.
    const buscar = vi.fn<ServicoClientes['buscar']>(async (_q, { limite = 30, deslocamento = 0 } = {}) => todos.slice(deslocamento, deslocamento + Math.min(limite, 100)));
    montar(gerente, { buscar });
    fireEvent.click(screen.getByLabelText(/Mostrar inativos/));
    preencher(/Buscar/, 'cli');
    await waitFor(() => expect(buscar).toHaveBeenLastCalledWith('cli', { incluirInativos: true, limite: 51, deslocamento: 0 }));
    await waitFor(() => expect(screen.getByText(/Lista parcial: mostrando 50 clientes/)).toBeTruthy());
    for (const esperados of [100, 133]) {
      fireEvent.click(screen.getByRole('button', { name: 'Carregar mais' }));
      await waitFor(() => expect(cartoes()).toBe(esperados));
    }
    expect(buscar).toHaveBeenLastCalledWith('cli', { incluirInativos: true, limite: 51, deslocamento: 100 });
    expect(screen.getByText('Cliente 133')).toBeTruthy();
    expect(screen.queryByText(/Lista parcial/)).toBeNull();
    expect(screen.queryByRole('button', { name: 'Carregar mais' })).toBeNull();
  });
});
