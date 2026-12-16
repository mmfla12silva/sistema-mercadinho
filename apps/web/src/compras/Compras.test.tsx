import { ErroApi, type Fornecedor, type PedidoCompra, type Produto, type ResumoPedidoCompra } from '@mercadinho/contracts';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Compras, type PermissoesCompras, type ServicoCompras } from './Compras';

afterEach(cleanup);

const TUDO: PermissoesCompras = { gerenciar: true, aprovar: true, receber: true };
const fornecedor = (extra: Partial<Fornecedor> = {}): Fornecedor => ({ id: 'f1', nome: 'Distribuidora Sul', ativo: true, ...extra });
const resumo = (extra: Partial<ResumoPedidoCompra> = {}): ResumoPedidoCompra => ({
  id: 'p1', numero: 12, fornecedorId: 'f1', fornecedorNome: 'Distribuidora Sul', status: 'RASCUNHO', valorTotal: 100, criadoEm: '2026-12-01T10:00:00Z', ...extra,
});
const pedido = (extra: Partial<PedidoCompra> = {}): PedidoCompra => ({
  id: 'p1', numero: 12, fornecedorId: 'f1', fornecedorNome: 'Distribuidora Sul', status: 'RASCUNHO', valorTotal: 100, criadoPor: 'u1', criadoEm: '2026-12-01T10:00:00Z',
  itens: [{ id: 'i1', produtoId: 'pr1', sku: 'ARROZ5', descricao: 'Arroz 5 kg', unidade: 'UN', quantidade: 10, custoUnitario: 10, quantidadeRecebida: 0, quantidadeCancelada: 0, quantidadePendente: 10 }],
  recebimentos: [], ...extra,
});
const produto: Produto = { id: 'pr1', sku: 'ARROZ5', descricao: 'Arroz 5 kg', unidade: 'UN', preco: 25, ativo: true, codigos: [] };

function montar(perm: PermissoesCompras = TUDO, extra: Partial<ServicoCompras> = {}, lista: ResumoPedidoCompra[] = [resumo()], detalhe: PedidoCompra = pedido()) {
  const servico: ServicoCompras = {
    pedidos: vi.fn(async () => lista),
    pedido: vi.fn(async () => detalhe),
    criarPedido: vi.fn(async () => pedido()),
    atualizarPedido: vi.fn(async () => pedido()),
    aprovarPedido: vi.fn(async () => pedido({ status: 'APROVADO' })),
    cancelarPedido: vi.fn(async () => pedido({ status: 'CANCELADO' })),
    receber: vi.fn(async () => ({ id: 'r1', chaveOperacao: 'k', operadorId: 'u1', confirmadoEm: '2026-12-02T10:00:00Z', itens: [] })),
    fornecedores: vi.fn(async () => [fornecedor(), fornecedor({ id: 'f2', nome: 'Atacado Velho', ativo: false })]),
    criarFornecedor: vi.fn(async (d) => fornecedor({ nome: d.nome })),
    atualizarFornecedor: vi.fn(async (_id, d) => fornecedor({ nome: d.nome })),
    produtos: vi.fn(async () => [produto]),
    ...extra,
  };
  render(<Compras servico={servico} permissoes={perm} />);
  return servico;
}
const preencher = (rotulo: RegExp | string, valor: string) => fireEvent.change(screen.getByLabelText(rotulo), { target: { value: valor } });
const abrirPedido = async () => fireEvent.click(await screen.findByRole('button', { name: /Pedido 12/ }));
const aprovadoCom = (qtdRecebida = 0): PedidoCompra =>
  pedido({ status: 'APROVADO', itens: [{ ...pedido().itens[0]!, quantidadeRecebida: qtdRecebida, quantidadePendente: 10 - qtdRecebida }] });

describe('Compras: pedidos', () => {
  it('lista os pedidos com fornecedor, total e situação', async () => {
    montar();
    expect(await screen.findByText('Pedido 12')).toBeTruthy();
    expect(screen.getByText('Distribuidora Sul')).toBeTruthy();
    expect(screen.getAllByText('Rascunho').length).toBeGreaterThan(0);
  });

  it('cria um pedido: busca o produto, calcula o total e envia custo com casas decimais', async () => {
    const servico = montar();
    fireEvent.click(await screen.findByRole('button', { name: 'Novo pedido' }));
    await waitFor(() => expect(servico.fornecedores).toHaveBeenCalled());
    await screen.findByRole('option', { name: 'Distribuidora Sul' });
    expect(screen.queryByRole('option', { name: 'Atacado Velho' })).toBeNull();
    preencher('Fornecedor', 'f1');
    preencher('Buscar produto', 'arroz');
    fireEvent.click(screen.getByRole('button', { name: 'Procurar' }));
    fireEvent.click(await screen.findByRole('button', { name: /Adicionar Arroz 5 kg/ }));
    preencher('Quantidade de Arroz 5 kg', '10');
    preencher('Custo unitário de Arroz 5 kg', '12,5');
    expect(screen.getByTestId('total-pedido').textContent).toMatch(/125,00/);
    fireEvent.submit(screen.getByRole('form', { name: 'Pedido de compra' }));
    await screen.findByText(/Pedido 12 salvo como rascunho/);
    expect(servico.criarPedido).toHaveBeenCalledWith({ fornecedorId: 'f1', itens: [{ produtoId: 'pr1', quantidade: 10, custoUnitario: 12.5 }] });
  });

  it('valida o pedido: fornecedor, itens e quantidade inteira para UN', async () => {
    const servico = montar();
    fireEvent.click(await screen.findByRole('button', { name: 'Novo pedido' }));
    fireEvent.submit(screen.getByRole('form', { name: 'Pedido de compra' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/Escolha o fornecedor/);
    await screen.findByRole('option', { name: 'Distribuidora Sul' });
    preencher('Fornecedor', 'f1');
    fireEvent.submit(screen.getByRole('form', { name: 'Pedido de compra' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/ao menos um item/);
    preencher('Buscar produto', 'arroz');
    fireEvent.click(screen.getByRole('button', { name: 'Procurar' }));
    fireEvent.click(await screen.findByRole('button', { name: /Adicionar Arroz 5 kg/ }));
    preencher('Quantidade de Arroz 5 kg', '2,5');
    preencher('Custo unitário de Arroz 5 kg', '10');
    fireEvent.submit(screen.getByRole('form', { name: 'Pedido de compra' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/só número inteiro/);
    expect(servico.criarPedido).not.toHaveBeenCalled();
  });

  it('aprova um rascunho; sem COMPRA_APROVAR avisa e não oferece o botão', async () => {
    const servico = montar();
    await abrirPedido();
    fireEvent.click(await screen.findByRole('button', { name: 'Aprovar pedido' }));
    await screen.findByText(/Pedido 12 aprovado\./);
    expect(servico.aprovarPedido).toHaveBeenCalledWith('p1');
    cleanup();
    montar({ gerenciar: true, aprovar: false, receber: true });
    await abrirPedido();
    expect(await screen.findByText(/permissão de aprovar compras/)).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Aprovar pedido' })).toBeNull();
  });

  it('recebe a entrega parcial com custo e lote e uma chave de operação', async () => {
    const servico = montar(TUDO, {}, [resumo({ status: 'APROVADO' })], aprovadoCom());
    await abrirPedido();
    fireEvent.click(await screen.findByRole('button', { name: 'Receber entrega' }));
    preencher('Quantidade recebida de Arroz 5 kg', '4');
    preencher('Lote de Arroz 5 kg', 'L-77');
    preencher('Documento (nota ou romaneio)', 'NF 123');
    fireEvent.submit(screen.getByRole('form', { name: 'Receber entrega' }));
    await screen.findByText(/Entrega do pedido 12 recebida/);
    const [id, entrega] = vi.mocked(servico.receber).mock.calls[0]!;
    expect(id).toBe('p1');
    expect(entrega.documentoRef).toBe('NF 123');
    expect(entrega.chaveOperacao).toBeTruthy();
    expect(entrega.itens).toEqual([{ pedidoItemId: 'i1', quantidade: 4, custoUnitario: 10, lote: 'L-77' }]);
  });

  it('exige justificativa quando a quantidade passa do pendente ou o custo difere', async () => {
    const servico = montar(TUDO, {}, [resumo({ status: 'APROVADO' })], aprovadoCom());
    await abrirPedido();
    fireEvent.click(await screen.findByRole('button', { name: 'Receber entrega' }));
    preencher('Quantidade recebida de Arroz 5 kg', '12');
    fireEvent.submit(screen.getByRole('form', { name: 'Receber entrega' }));
    expect((await screen.findAllByRole('alert'))[0]!.textContent).toMatch(/Justifique a divergência/);
    expect(servico.receber).not.toHaveBeenCalled();
    preencher('Justificativa da divergência de Arroz 5 kg', 'Bonificação do fornecedor');
    fireEvent.submit(screen.getByRole('form', { name: 'Receber entrega' }));
    await screen.findByText(/Entrega do pedido 12 recebida/);
    expect(vi.mocked(servico.receber).mock.calls[0]![1].itens[0]!.justificativa).toBe('Bonificação do fornecedor');
  });

  it('mostra o erro da API no recebimento e não aceita entrega vazia', async () => {
    const receber = vi.fn(async () => { throw new ErroApi(409, 'PEDIDO_NAO_RECEBIVEL', 'O pedido não está aprovado.'); });
    montar(TUDO, { receber }, [resumo({ status: 'APROVADO' })], aprovadoCom());
    await abrirPedido();
    fireEvent.click(await screen.findByRole('button', { name: 'Receber entrega' }));
    preencher('Quantidade recebida de Arroz 5 kg', '');
    fireEvent.submit(screen.getByRole('form', { name: 'Receber entrega' }));
    expect((await screen.findAllByRole('alert'))[0]!.textContent).toMatch(/ao menos um item/);
    preencher('Quantidade recebida de Arroz 5 kg', '3');
    fireEvent.submit(screen.getByRole('form', { name: 'Receber entrega' }));
    await waitFor(() => expect(screen.getAllByRole('alert').map((a) => a.textContent).join()).toMatch(/não está aprovado/));
  });

  it('cancela o pedido com motivo', async () => {
    const servico = montar(TUDO, {}, [resumo({ status: 'APROVADO' })], aprovadoCom());
    await abrirPedido();
    fireEvent.click(await screen.findByRole('button', { name: 'Cancelar pedido' }));
    fireEvent.submit(screen.getByRole('form', { name: 'Cancelar pedido' }));
    expect((await screen.findAllByRole('alert'))[0]!.textContent).toMatch(/motivo/);
    preencher('Motivo do cancelamento', 'Fornecedor sem estoque');
    fireEvent.submit(screen.getByRole('form', { name: 'Cancelar pedido' }));
    await screen.findByText(/Pedido 12 cancelado/);
    expect(servico.cancelarPedido).toHaveBeenCalledWith('p1', 'Fornecedor sem estoque');
  });

  it('quem só consulta vê o pedido sem nenhuma ação', async () => {
    montar({ gerenciar: false, aprovar: false, receber: false });
    expect(screen.queryByRole('button', { name: 'Novo pedido' })).toBeNull();
    await abrirPedido();
    await screen.findByText(/Total R\$/);
    for (const nome of ['Aprovar pedido', 'Editar rascunho', 'Receber entrega', 'Cancelar pedido']) {
      expect(screen.queryByRole('button', { name: nome })).toBeNull();
    }
  });
});

describe('Compras: fornecedores', () => {
  it('lista, cadastra e inativa fornecedor', async () => {
    const servico = montar();
    fireEvent.click(await screen.findByRole('tab', { name: 'Fornecedores' }));
    expect(await screen.findByText('Atacado Velho')).toBeTruthy();
    expect(screen.getByText('Inativo')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Novo fornecedor' }));
    fireEvent.submit(screen.getByRole('form', { name: 'Fornecedor' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/nome do fornecedor/);
    preencher('Nome', 'Padaria Central');
    preencher('Telefone', '(11) 5555-0000');
    fireEvent.submit(screen.getByRole('form', { name: 'Fornecedor' }));
    await screen.findByText(/Fornecedor Padaria Central salvo/);
    expect(servico.criarFornecedor).toHaveBeenCalledWith({ nome: 'Padaria Central', telefone: '(11) 5555-0000' });
    fireEvent.click(screen.getByRole('button', { name: 'Editar Distribuidora Sul' }));
    fireEvent.click(screen.getByLabelText(/Ativo/));
    fireEvent.submit(screen.getByRole('form', { name: 'Fornecedor' }));
    await waitFor(() => expect(servico.atualizarFornecedor).toHaveBeenCalledWith('f1', expect.objectContaining({ ativo: false })));
  });

  it('mostra o erro da API (nome duplicado) e sem COMPRA_GERENCIAR não oferece cadastro', async () => {
    montar(TUDO, { criarFornecedor: vi.fn(async () => { throw new ErroApi(409, 'FORNECEDOR_DUPLICADO', 'Já existe um fornecedor com este nome.'); }) });
    fireEvent.click(await screen.findByRole('tab', { name: 'Fornecedores' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Novo fornecedor' }));
    preencher('Nome', 'Distribuidora Sul');
    fireEvent.submit(screen.getByRole('form', { name: 'Fornecedor' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/Já existe um fornecedor/);
    cleanup();
    montar({ gerenciar: false, aprovar: false, receber: false });
    fireEvent.click(await screen.findByRole('tab', { name: 'Fornecedores' }));
    await screen.findByText('Distribuidora Sul');
    expect(screen.queryByRole('button', { name: 'Novo fornecedor' })).toBeNull();
    expect(screen.queryByRole('button', { name: /Editar/ })).toBeNull();
  });
});
