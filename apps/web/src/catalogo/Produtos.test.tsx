import { ErroApi, type Produto } from '@mercadinho/contracts';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Produtos, type ServicoProdutos } from './Produtos';

afterEach(cleanup);

const arroz = { id: 'p1', sku: 'ARR1', descricao: 'Arroz 5kg', unidade: 'UN', preco: 25.9, ativo: true, codigos: [{ id: 'c1', codigo: '7891' }] } as Produto;

function montar(extra: Partial<ServicoProdutos> = {}) {
  const servico: ServicoProdutos = {
    buscar: vi.fn(async () => [arroz]),
    resumo: vi.fn(async () => ({ total: 1 })),
    categorias: vi.fn(async () => ['Bebidas', 'Mercearia']),
    saldos: vi.fn(async () => [{ produtoId: 'p1', sku: 'ARR1', descricao: 'Arroz 5kg', unidade: 'UN' as const, quantidade: 2, estoqueMinimo: 5 }]),
    criar: vi.fn(async (p) => ({ ...arroz, id: 'p2', sku: p.sku, descricao: p.descricao })),
    atualizar: vi.fn(async (_id, d) => ({ ...arroz, ...d })),
    alterarPreco: vi.fn(async (_id, preco) => ({ ...arroz, preco })),
    historicoPrecos: vi.fn(async () => []),
    adicionarCodigo: vi.fn(async () => arroz),
    removerCodigo: vi.fn(async () => ({ ...arroz, codigos: [] })),
    adicionarEmbalagem: vi.fn(async () => arroz),
    alterarEmbalagem: vi.fn(async () => arroz),
    ...extra,
  };
  render(<Produtos servico={servico} />);
  return servico;
}
const preencher = (rotulo: RegExp | string, valor: string) => fireEvent.change(screen.getByLabelText(rotulo), { target: { value: valor } });

describe('Produtos', () => {
  // MERC-REV-023 (#93): listagem em tabela com código, saldo, mínimo e situação por texto.
  it('mostra em tabela o código, o saldo, o mínimo, a situação e o total de produtos', async () => {
    const servico = montar();
    const tabela = await screen.findByRole('table', { name: 'Lista de produtos' });
    await waitFor(() => expect(tabela.textContent).toMatch(/Abaixo do mínimo/));
    const linha = screen.getByRole('button', { name: 'Arroz 5kg' }).closest('tr')!;
    expect([...linha.cells].map((c) => c.textContent!.replace(/\u00a0/g, ' '))).toEqual(['Arroz 5kgARR1 · 7891', '2 UN', '5', 'R$ 25,90', '⚠ Abaixo do mínimo']);
    expect(screen.getByText('1 produto')).toBeTruthy();
    expect(servico.saldos).toHaveBeenCalledWith(['p1']);
  });

  it('filtra por situação do estoque e ordena', async () => {
    const servico = montar();
    await screen.findByRole('table', { name: 'Lista de produtos' });
    preencher('Estoque', 'BAIXO');
    preencher('Ordenar por', 'SALDO');
    await waitFor(() => expect(servico.buscar).toHaveBeenLastCalledWith({ q: undefined, incluirInativos: false, estoque: 'BAIXO', ordem: 'SALDO', limite: 51, deslocamento: 0 }));
    expect(servico.resumo).toHaveBeenLastCalledWith({ q: undefined, incluirInativos: false, estoque: 'BAIXO' });
  });

  it('mostra a categoria, filtra por ela e a envia no cadastro', async () => {
    const servico = montar({ buscar: vi.fn(async () => [{ ...arroz, categoria: 'Mercearia' }]) });
    await screen.findByRole('option', { name: 'Bebidas' });
    expect(screen.getByRole('button', { name: 'Arroz 5kg' }).closest('td')!.textContent).toMatch(/Mercearia/);
    preencher('Categoria', 'Bebidas');
    await waitFor(() => expect(servico.buscar).toHaveBeenLastCalledWith({ q: undefined, incluirInativos: false, categoria: 'Bebidas', limite: 51, deslocamento: 0 }));
    expect(servico.resumo).toHaveBeenLastCalledWith({ q: undefined, incluirInativos: false, categoria: 'Bebidas' });

    fireEvent.click(screen.getByRole('button', { name: 'Novo produto' }));
    preencher('SKU', 'SUC1');
    preencher('Descrição', 'Suco');
    preencher(/Preço/, '5,00');
    preencher('Categoria (opcional)', 'Bebidas');
    fireEvent.submit(screen.getByRole('form', { name: 'Novo produto' }));
    await waitFor(() => expect(servico.criar).toHaveBeenCalledWith({ sku: 'SUC1', descricao: 'Suco', unidade: 'UN', preco: 5, categoria: 'Bebidas' }));
  });

  it('saldo indisponível não esconde a lista nem finge estoque zero', async () => {
    montar({ saldos: vi.fn().mockRejectedValue(new Error('rede')) });
    await waitFor(() => expect(screen.getByRole('alert').textContent).toMatch(/saldo/i));
    const linha = screen.getByRole('button', { name: 'Arroz 5kg' }).closest('tr')!;
    expect(linha.textContent).not.toMatch(/Esgotado/);
    expect(linha.cells[1]!.textContent).toBe('—');
  });

  it('lista os produtos e busca por texto incluindo inativos', async () => {
    const servico = montar();
    expect(await screen.findByText('Arroz 5kg')).toBeTruthy();
    expect(screen.getByText('R$ 25,90')).toBeTruthy();
    fireEvent.click(screen.getByLabelText(/Mostrar inativos/));
    preencher(/Buscar/, 'arroz');
    await waitFor(() => expect(servico.buscar).toHaveBeenLastCalledWith({ q: 'arroz', incluirInativos: true, limite: 51, deslocamento: 0 }));
  });

  it('cadastra produto com códigos e valida antes de chamar a API', async () => {
    const servico = montar();
    await screen.findByText('Arroz 5kg');
    fireEvent.click(screen.getByRole('button', { name: 'Novo produto' }));
    fireEvent.submit(screen.getByRole('form', { name: 'Novo produto' }));
    expect(screen.getByRole('alert').textContent).toMatch(/SKU/);
    preencher('SKU', 'FEI1');
    preencher('Descrição', 'Feijão 1kg');
    preencher('Preço (R$)', 'abc');
    fireEvent.submit(screen.getByRole('form', { name: 'Novo produto' }));
    expect(screen.getByRole('alert').textContent).toMatch(/Preço inválido/);
    preencher('Preço (R$)', '8,50');
    preencher(/Códigos de barras/, '111, 222 111');
    fireEvent.submit(screen.getByRole('form', { name: 'Novo produto' }));
    await waitFor(() => expect(screen.getByRole('status').textContent).toMatch(/FEI1 cadastrado/));
    expect(servico.criar).toHaveBeenCalledWith({ sku: 'FEI1', descricao: 'Feijão 1kg', unidade: 'UN', preco: 8.5, codigos: ['111', '222'] });
  });

  it('mostra o erro da API, como SKU duplicado, e mantém o formulário', async () => {
    montar({ criar: vi.fn().mockRejectedValue(new ErroApi(409, 'SKU_DUPLICADO', 'Já existe produto com este SKU.')) });
    await screen.findByText('Arroz 5kg');
    fireEvent.click(screen.getByRole('button', { name: 'Novo produto' }));
    preencher('SKU', 'ARR1');
    preencher('Descrição', 'x');
    preencher('Preço (R$)', '1');
    fireEvent.submit(screen.getByRole('form', { name: 'Novo produto' }));
    await waitFor(() => expect(screen.getByRole('alert').textContent).toMatch(/Já existe produto com este SKU/));
    expect(screen.getByRole('form', { name: 'Novo produto' })).toBeTruthy();
  });

  it('altera o preço com motivo, recusa preço igual e gerencia códigos', async () => {
    const servico = montar();
    fireEvent.click(await screen.findByRole('button', { name: /Arroz 5kg/ }));
    fireEvent.submit(screen.getByRole('form', { name: 'Preço do produto' }));
    expect(screen.getByRole('alert').textContent).toMatch(/preço vigente/);
    preencher('Novo preço (R$)', '27,00');
    preencher(/Motivo/, 'reajuste do fornecedor');
    fireEvent.submit(screen.getByRole('form', { name: 'Preço do produto' }));
    await waitFor(() => expect(servico.alterarPreco).toHaveBeenCalledWith('p1', 27, 'reajuste do fornecedor'));
    fireEvent.click(await screen.findByRole('button', { name: 'Remover código 7891' }));
    await waitFor(() => expect(servico.removerCodigo).toHaveBeenCalledWith('p1', 'c1'));
    preencher('Adicionar código', '999');
    fireEvent.submit(screen.getByRole('form', { name: 'Novo código' }));
    await waitFor(() => expect(servico.adicionarCodigo).toHaveBeenCalledWith('p1', '999'));
  });

  it('inativa o produto pelos dados', async () => {
    const servico = montar();
    fireEvent.click(await screen.findByRole('button', { name: /Arroz 5kg/ }));
    fireEvent.click(screen.getByLabelText(/Ativo/));
    fireEvent.submit(screen.getByRole('form', { name: 'Dados do produto' }));
    await waitFor(() => expect(servico.atualizar).toHaveBeenCalledWith('p1', { descricao: 'Arroz 5kg', unidade: 'UN', ativo: false, pesavel: false, categoria: '' }));
  });

  describe('embalagens', () => {
    const comCaixa = { ...arroz, embalagens: [{ id: 'e1', nome: 'Caixa com 12', tipo: 'CX', fator: 12, ativo: true }] } as Produto;
    const abrir = async (extra: Partial<ServicoProdutos> = {}, produto: Produto = comCaixa) => {
      const servico = montar({ buscar: vi.fn(async () => [produto]), alterarEmbalagem: vi.fn(async () => produto), ...extra });
      fireEvent.click(await screen.findByRole('button', { name: /Arroz 5kg/ }));
      return servico;
    };

    it('lista as embalagens com o fator e avisa que o novo fator vale para o futuro', async () => {
      await abrir();
      expect(screen.getByText(/Caixa com 12 \(caixa\) · fator 12 UN · ativa/)).toBeTruthy();
      expect(screen.getByText(/vale só para recebimentos futuros/)).toBeTruthy();
    });

    it('valida o fator antes de chamar a API e adiciona a embalagem', async () => {
      const servico = await abrir({}, arroz);
      expect(screen.getByText('Nenhuma embalagem cadastrada.')).toBeTruthy();
      fireEvent.submit(screen.getByRole('form', { name: 'Nova embalagem' }));
      expect(screen.getByRole('alert').textContent).toMatch(/nome da embalagem/);
      preencher('Nome da embalagem', 'Pacote com 6');
      preencher('Tipo', 'PCT');
      preencher(/Fator/, '0');
      fireEvent.submit(screen.getByRole('form', { name: 'Nova embalagem' }));
      expect(screen.getByRole('alert').textContent).toMatch(/Fator inválido/);
      preencher(/Fator/, '6');
      fireEvent.submit(screen.getByRole('form', { name: 'Nova embalagem' }));
      await waitFor(() => expect(screen.getByRole('status').textContent).toMatch(/Embalagem Pacote com 6 adicionada/));
      expect(servico.adicionarEmbalagem).toHaveBeenCalledWith('p1', { nome: 'Pacote com 6', tipo: 'PCT', fator: 6 });
    });

    it('edita o fator mantendo a situação e inativa a embalagem', async () => {
      const servico = await abrir();
      fireEvent.click(screen.getByRole('button', { name: 'Editar embalagem Caixa com 12' }));
      preencher(/Fator/, '24');
      fireEvent.submit(screen.getByRole('form', { name: 'Editar embalagem' }));
      await waitFor(() => expect(servico.alterarEmbalagem).toHaveBeenCalledWith('p1', 'e1', { nome: 'Caixa com 12', tipo: 'CX', fator: 24, ativo: true }));
      await screen.findByText(/novo fator vale para recebimentos futuros/);
      fireEvent.click(screen.getByRole('button', { name: 'Inativar embalagem Caixa com 12' }));
      await waitFor(() => expect(servico.alterarEmbalagem).toHaveBeenLastCalledWith('p1', 'e1', { nome: 'Caixa com 12', tipo: 'CX', fator: 12, ativo: false }));
    });

    it('mostra o erro da API, como fator incompatível com a unidade', async () => {
      await abrir({ adicionarEmbalagem: vi.fn().mockRejectedValue(new ErroApi(400, 'FATOR_INVALIDO', 'Produto em unidade inteira só aceita fator inteiro.')) }, arroz);
      preencher('Nome da embalagem', 'Caixa');
      preencher(/Fator/, '1,5');
      fireEvent.submit(screen.getByRole('form', { name: 'Nova embalagem' }));
      await waitFor(() => expect(screen.getByRole('alert').textContent).toMatch(/só aceita fator inteiro/));
      // no erro o que foi digitado fica para corrigir
      expect((screen.getByLabelText('Nome da embalagem') as HTMLInputElement).value).toBe('Caixa');
      expect((screen.getByLabelText(/Fator/) as HTMLInputElement).value).toBe('1,5');
    });
  });
});

describe('Produtos: lista maior que uma página', () => {
  const todos = Array.from({ length: 133 }, (_, i) => ({ ...arroz, id: `n${i}`, sku: `S${i}`, descricao: `Produto ${String(i + 1).padStart(3, '0')}` }));
  // Como a API: corta no limite pedido (máximo 200) a partir do deslocamento.
  const paginada = () => vi.fn<ServicoProdutos['buscar']>(async ({ limite = 50, deslocamento = 0 }) => todos.slice(deslocamento, deslocamento + Math.min(limite, 200)));
  const cartoes = () => screen.getByRole('table', { name: 'Lista de produtos' }).querySelectorAll('tbody tr').length;
  const carregarMais = async (esperados: number) => {
    fireEvent.click(await screen.findByRole('button', { name: 'Carregar mais' }));
    await waitFor(() => expect(cartoes()).toBe(esperados));
  };

  it('avisa que a lista é parcial e alcança todos os registros com "Carregar mais"', async () => {
    montar({ buscar: paginada() });
    await screen.findByText('Produto 001');
    expect(cartoes()).toBe(50);
    expect(screen.getByText(/Lista parcial: mostrando 50 produtos/)).toBeTruthy();
    await carregarMais(100);
    await carregarMais(133);
    expect(screen.getByText('Produto 133')).toBeTruthy();
    expect(screen.queryByText(/Lista parcial/)).toBeNull();
    expect(screen.queryByRole('button', { name: 'Carregar mais' })).toBeNull();
  });

  it('com exatamente uma página não avisa nem oferece mais', async () => {
    montar({ buscar: vi.fn(async () => todos.slice(0, 50)) });
    await screen.findByText('Produto 050');
    expect(screen.queryByText(/Lista parcial/)).toBeNull();
    expect(screen.queryByRole('button', { name: 'Carregar mais' })).toBeNull();
  });

  it('a página seguinte mantém busca e filtro, e mudar a busca volta à primeira', async () => {
    const buscar = paginada();
    montar({ buscar });
    fireEvent.click(await screen.findByLabelText(/Mostrar inativos/));
    preencher(/Buscar/, 'prod');
    await waitFor(() => expect(buscar).toHaveBeenLastCalledWith({ q: 'prod', incluirInativos: true, limite: 51, deslocamento: 0 }));
    await carregarMais(100);
    expect(buscar).toHaveBeenLastCalledWith({ q: 'prod', incluirInativos: true, limite: 51, deslocamento: 50 });
    preencher(/Buscar/, 'produ');
    await waitFor(() => expect(cartoes()).toBe(50));
    expect(buscar).toHaveBeenLastCalledWith({ q: 'produ', incluirInativos: true, limite: 51, deslocamento: 0 });
  });

  it('salvar mantém as páginas já carregadas', async () => {
    const buscar = paginada();
    montar({ buscar });
    await screen.findByText('Produto 001');
    await carregarMais(100);
    buscar.mockClear();
    fireEvent.click(screen.getByRole('button', { name: 'Novo produto' }));
    preencher('SKU', 'FEI1');
    preencher('Descrição', 'Feijão 1kg');
    preencher('Preço (R$)', '8,50');
    fireEvent.submit(screen.getByRole('form', { name: 'Novo produto' }));
    await waitFor(() => expect(buscar).toHaveBeenCalledTimes(2));
    expect(cartoes()).toBe(100);
  });

  it('falha ao carregar mais mantém a lista e permite tentar de novo', async () => {
    const buscar = paginada();
    montar({ buscar });
    await screen.findByText('Produto 001');
    buscar.mockRejectedValueOnce(new Error('rede'));
    fireEvent.click(screen.getByRole('button', { name: 'Carregar mais' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/Não foi possível concluir/);
    expect(cartoes()).toBe(50);
    await carregarMais(100);
    expect(screen.queryByRole('alert')).toBeNull();
  });
});
