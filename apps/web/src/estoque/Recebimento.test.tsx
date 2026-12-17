import { ErroApi, type Fornecedor, type Produto, type Recebimento as Registrado } from '@mercadinho/contracts';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { lerCusto, Recebimento, type ServicoRecebimento } from './Recebimento';

afterEach(cleanup);

const refri = {
  id: 'p1', sku: 'REFRI', descricao: 'Refrigerante 2L', unidade: 'UN', preco: 9, ativo: true, codigos: [],
  embalagens: [
    { id: 'e1', nome: 'Caixa com 6', tipo: 'CX', fator: 6, ativo: true },
    { id: 'e2', nome: 'Caixa antiga', tipo: 'CX', fator: 4, ativo: false },
  ],
} as Produto;
const arroz = { id: 'p2', sku: 'ARROZ', descricao: 'Arroz 5kg', unidade: 'UN', preco: 25, ativo: true, codigos: [], embalagens: [] } as Produto;
const alcatra = { id: 'p3', sku: 'ALCATRA', descricao: 'Alcatra', unidade: 'KG', preco: 40, ativo: true, codigos: [], embalagens: [] } as Produto;
const fornecedor = { id: 'f1', nome: 'Distribuidora Sul', ativo: true } as Fornecedor;
const registrado = (extra: Partial<Registrado> = {}): Registrado => ({
  id: 'r1', chaveOperacao: 'k', operadorId: 'u', confirmadoEm: '2026-12-16T15:00:00Z',
  itens: [{ id: 'i1', produtoId: 'p1', sku: 'REFRI', descricao: 'Refrigerante 2L', quantidade: 72, custoUnitario: 5, embalagem: { embalagemId: 'e1', nome: 'Caixa com 6', tipo: 'CX', quantidadeEmbalagens: 12, fator: 6, custoEmbalagem: 30, quantidadeBase: 72 } }],
  ...extra,
});

function montar(extra: Partial<ServicoRecebimento> = {}, chaves: string[] = ['chave-1', 'chave-2', 'chave-3']) {
  const servico: ServicoRecebimento = {
    buscarProdutos: vi.fn(async ({ q }) => [refri, arroz, alcatra].filter((p) => !q || p.descricao.toLowerCase().includes(q.toLowerCase()))),
    fornecedores: vi.fn(async () => [fornecedor]),
    receber: vi.fn(async () => registrado()),
    recebimentos: vi.fn(async () => []),
    ...extra,
  };
  let n = 0;
  render(<Recebimento servico={servico} gerarChave={() => chaves[n++] ?? `extra-${n}`} />);
  return servico;
}
const preencher = (rotulo: RegExp | string, valor: string) => fireEvent.change(screen.getByLabelText(rotulo), { target: { value: valor } });
async function escolherProduto(termo: string, nome: RegExp) {
  preencher(/Produto \(SKU/, termo);
  fireEvent.submit(screen.getByRole('form', { name: 'Buscar produto' }));
  fireEvent.click(await screen.findByRole('button', { name: nome }));
}

describe('lerCusto', () => {
  it('aceita até 4 casas e recusa zero e lixo', () => {
    expect(lerCusto('5')).toBe(5);
    expect(lerCusto('5,25')).toBe(5.25);
    expect(lerCusto('5.2575')).toBe(5.2575);
    expect(lerCusto('0')).toBeNull();
    expect(lerCusto('5,12345')).toBeNull();
    expect(lerCusto('abc')).toBeNull();
  });
});

describe('Recebimento de mercadoria', () => {
  it('recebe por caixa: mostra a conversão antes de incluir e envia embalagem, quantidade e custo da caixa', async () => {
    const servico = montar();
    await escolherProduto('refri', /REFRI/);
    expect(screen.getByRole('option', { name: /Caixa com 6 · caixa com 6 UN/ })).toBeTruthy();
    expect(screen.queryByRole('option', { name: /Caixa antiga/ })).toBeNull();
    preencher('Receber em', 'e1');
    preencher(/Quantidade de caixas/, '12');
    preencher(/Custo de uma caixa/, '30');
    expect(screen.getByRole('note').textContent).toMatch(/12 × 6 = 72 UN · custo R\$\s5,0000 por UN/);
    fireEvent.submit(screen.getByRole('form', { name: 'Incluir item' }));
    const lista = await screen.findByRole('list', { name: 'Itens do recebimento' });
    expect(lista.textContent).toMatch(/12 cx \(Caixa com 6\) × fator 6 = 72 UN/);
    expect(lista.textContent).toMatch(/R\$\s30,00 por caixa → R\$\s5,0000 por UN/);
    preencher('Fornecedor (opcional)', 'f1');
    preencher(/Documento/, 'NF 123');
    fireEvent.click(screen.getByRole('button', { name: 'Confirmar recebimento' }));
    await screen.findByText(/Recebimento confirmado: 1 item entrou/);
    expect(servico.receber).toHaveBeenCalledWith({
      chaveOperacao: 'chave-1', fornecedorId: 'f1', documentoRef: 'NF 123',
      itens: [{ produtoId: 'p1', quantidade: 12, custoUnitario: 30, embalagemId: 'e1' }],
    });
    expect(screen.getByText('Nenhum item no recebimento.')).toBeTruthy();
  });

  it('recebe pela unidade de venda, com lote e validade, sem embalagemId', async () => {
    const servico = montar();
    await escolherProduto('arroz', /ARROZ/);
    expect(screen.getByText(/não tem caixa ou pacote ativo/)).toBeTruthy();
    preencher(/Quantidade \(UN\)/, '10');
    preencher(/Custo por UN/, '18,5');
    preencher(/Lote/, 'L7');
    preencher(/Validade/, '2027-03-01');
    fireEvent.submit(screen.getByRole('form', { name: 'Incluir item' }));
    await screen.findByText(/Lote L7 · Validade 01\/03\/2027/);
    fireEvent.click(screen.getByRole('button', { name: 'Confirmar recebimento' }));
    await waitFor(() => expect(servico.receber).toHaveBeenCalled());
    expect(vi.mocked(servico.receber).mock.calls[0]![0].itens).toEqual([{ produtoId: 'p2', quantidade: 10, custoUnitario: 18.5, lote: 'L7', validade: '2027-03-01' }]);
  });

  it('valida quantidade e custo antes de incluir', async () => {
    montar();
    await escolherProduto('arroz', /ARROZ/);
    fireEvent.submit(screen.getByRole('form', { name: 'Incluir item' }));
    expect(screen.getByRole('alert').textContent).toMatch(/Custo inválido/);
    preencher(/Custo por UN/, '5');
    preencher(/Quantidade \(UN\)/, '2,5');
    fireEvent.submit(screen.getByRole('form', { name: 'Incluir item' }));
    expect(screen.getByRole('alert').textContent).toMatch(/Quantidade inválida para UN \(número inteiro\)/);
    cleanup();
    montar();
    await escolherProduto('refri', /REFRI/);
    preencher('Receber em', 'e1');
    preencher(/Custo de uma caixa/, '30');
    preencher(/Quantidade de caixas/, '1,5');
    fireEvent.submit(screen.getByRole('form', { name: 'Incluir item' }));
    expect(screen.getByRole('alert').textContent).toMatch(/número inteiro/);
  });

  it('produto por peso aceita 3 casas', async () => {
    const servico = montar();
    await escolherProduto('alcatra', /ALCATRA/);
    preencher(/Quantidade \(KG\)/, '12,5');
    preencher(/Custo por KG/, '31,9');
    fireEvent.submit(screen.getByRole('form', { name: 'Incluir item' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Confirmar recebimento' }));
    await waitFor(() => expect(servico.receber).toHaveBeenCalled());
    expect(vi.mocked(servico.receber).mock.calls[0]![0].itens[0]).toMatchObject({ quantidade: 12.5, custoUnitario: 31.9 });
  });

  it('não confirma sem itens e remove um item incluído', async () => {
    const servico = montar();
    expect(screen.getByRole('button', { name: 'Confirmar recebimento' }).hasAttribute('disabled')).toBe(true);
    await escolherProduto('arroz', /ARROZ/);
    preencher(/Quantidade \(UN\)/, '1');
    preencher(/Custo por UN/, '1');
    fireEvent.submit(screen.getByRole('form', { name: 'Incluir item' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Remover ARROZ' }));
    expect(screen.getByText('Nenhum item no recebimento.')).toBeTruthy();
    expect(servico.receber).not.toHaveBeenCalled();
  });

  it('sem resposta do servidor reenvia a mesma chave; alterar o conteúdo gera chave nova', async () => {
    const receber = vi.fn()
      .mockRejectedValueOnce(new TypeError('Failed to fetch'))
      .mockRejectedValueOnce(new TypeError('Failed to fetch'))
      .mockResolvedValue(registrado());
    montar({ receber });
    await escolherProduto('arroz', /ARROZ/);
    preencher(/Quantidade \(UN\)/, '3');
    preencher(/Custo por UN/, '4');
    fireEvent.submit(screen.getByRole('form', { name: 'Incluir item' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Confirmar recebimento' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/Sem confirmação do servidor/);
    fireEvent.click(screen.getByRole('button', { name: 'Confirmar recebimento' }));
    await waitFor(() => expect(receber).toHaveBeenCalledTimes(2));
    expect(receber.mock.calls[0]![0].chaveOperacao).toBe('chave-1');
    expect(receber.mock.calls[1]![0].chaveOperacao).toBe('chave-1');
    // mudou o documento: já é outra operação
    await screen.findByRole('alert');
    preencher(/Documento/, 'NF 9');
    fireEvent.click(screen.getByRole('button', { name: 'Confirmar recebimento' }));
    await waitFor(() => expect(receber).toHaveBeenCalledTimes(3));
    expect(receber.mock.calls[2]![0].chaveOperacao).toBe('chave-2');
  });

  it('mostra o erro da API e mantém os itens para corrigir', async () => {
    montar({ receber: vi.fn().mockRejectedValue(new ErroApi(400, 'CUSTO_INVALIDO', 'Custo acima do limite.')) });
    await escolherProduto('arroz', /ARROZ/);
    preencher(/Quantidade \(UN\)/, '3');
    preencher(/Custo por UN/, '4');
    fireEvent.submit(screen.getByRole('form', { name: 'Incluir item' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Confirmar recebimento' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/Custo acima do limite/);
    expect(screen.getByRole('list', { name: 'Itens do recebimento' })).toBeTruthy();
  });

  it('mostra no histórico a conversão gravada em cada recebimento', async () => {
    montar({ recebimentos: vi.fn(async () => [registrado({ fornecedorNome: 'Distribuidora Sul', documentoRef: 'NF 55' })]) });
    const historico = await screen.findByRole('list', { name: 'Últimos recebimentos' });
    expect(historico.textContent).toMatch(/Distribuidora Sul · NF 55/);
    expect(historico.textContent).toMatch(/12 × Caixa com 6 \(fator 6\) = 72 na unidade de venda/);
  });
});
