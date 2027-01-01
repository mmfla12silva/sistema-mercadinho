import { ErroApi, type Produto } from '@mercadinho/contracts';
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Pdv, type BalancaPdv, type CatalogoPdv } from './Pdv';

afterEach(cleanup);

const produtos: Produto[] = [
  { id: 'p1', sku: 'ARROZ5', descricao: 'Arroz 5kg', unidade: 'UN', preco: 24.9, ativo: true, codigos: [{ id: 'c1', codigo: '7891000100103' }] },
  { id: 'p2', sku: 'FEIJAO1', descricao: 'Feijão 1kg', unidade: 'UN', preco: 8.5, ativo: true, codigos: [{ id: 'c2', codigo: '7891000200202' }] },
  { id: 'p3', sku: 'QUEIJO', descricao: 'Queijo prato', unidade: 'KG', preco: 39.99, ativo: true, codigos: [{ id: 'c3', codigo: '7891000300301' }] },
];

function catalogoFalso(): CatalogoPdv & { porCodigo: ReturnType<typeof vi.fn>; buscar: ReturnType<typeof vi.fn> } {
  return {
    porCodigo: vi.fn(async (codigo: string) => {
      const p = produtos.find((x) => x.sku.toLowerCase() === codigo.toLowerCase() || x.codigos.some((c) => c.codigo === codigo));
      if (!p) throw new ErroApi(404, 'PRODUTO_NAO_ENCONTRADO', 'Produto não encontrado');
      return p;
    }),
    buscar: vi.fn(async ({ q = '' } = {}) => produtos.filter((p) => p.descricao.toLowerCase().includes(q.toLowerCase()))),
  };
}

const campo = () => screen.getByLabelText(/Código de barras/) as HTMLInputElement;
const total = () => screen.getByTestId('total').textContent?.replace(/\s/g, ' ');

/** Simula o leitor: digita o código e tecla Enter. */
async function ler(codigo: string) {
  fireEvent.change(campo(), { target: { value: codigo } });
  await act(async () => {
    fireEvent.keyDown(campo(), { key: 'Enter' });
  });
}

describe('PDV: carrinho por teclado', () => {
  it('lê códigos, soma o total e junta o mesmo produto', async () => {
    render(<Pdv catalogo={catalogoFalso()} loja="Loja Centro" operador="Ana" turno={null} />);
    await ler('7891000100103');
    await ler('7891000200202');
    await ler('2*7891000100103');
    await waitFor(() => expect(screen.getAllByRole('row')).toHaveLength(3));
    expect(total()).toBe('R$ 83,20'); // 3×24,90 + 8,50
    expect(campo().value).toBe('');
    expect(screen.getByText(/Nenhum turno aberto/)).toBeTruthy();
  });

  // MERC-REV-016: com colunas demais a tabela alargava o carrinho e cortava o total e os botões.
  it('carrinho junta o preço unitário ao produto e guarda o nome completo', async () => {
    render(<Pdv catalogo={catalogoFalso()} loja="L" operador="O" turno={null} />);
    await ler('7891000100103');
    const tabela = within(screen.getByRole('table'));
    expect(tabela.getAllByRole('columnheader').map((c) => c.textContent)).toEqual(['Produto', 'Qtd.', 'Total', 'Remover']);
    const produto = within(tabela.getAllByRole('row')[1]!).getAllByRole('cell')[0]!;
    expect(produto.textContent?.replace(/\s/g, ' ')).toContain('ARROZ5 · R$ 24,90 / UN');
    expect(within(produto).getByTitle('Arroz 5kg').textContent).toBe('Arroz 5kg');
  });

  // MERC-REV-021: cartão compacto, só com o que decide a venda.
  it('cartão de produto mostra nome, preço e unidade, e toque adiciona ao carrinho', async () => {
    render(<Pdv catalogo={catalogoFalso()} loja="L" operador="O" turno={null} />);
    const grade = within(await screen.findByRole('region', { name: 'Produtos para toque' }));
    const cartao = grade.getAllByRole('button')[0]!;
    expect(cartao.textContent?.replace(/\s/g, ' ')).toBe('Arroz 5kgR$ 24,90 / UN');
    fireEvent.click(cartao);
    expect(total()).toBe('R$ 24,90');
  });

  // MERC-REV-022: os atalhos ficam recolhidos para o campo de leitura subir.
  it('atalhos do teclado ficam recolhidos, abrem sob demanda e devolvem o foco à leitura', () => {
    render(<Pdv catalogo={catalogoFalso()} loja="L" operador="O" turno={null} />);
    const resumo = screen.getByText('Atalhos do teclado');
    const atalhos = resumo.closest('details')!;
    expect(atalhos.open).toBe(false);
    expect(atalhos.textContent).toMatch(/F2 pagamento/);
    expect(campo().getAttribute('aria-describedby')).toBe('pdv-ajuda');
    resumo.focus();
    atalhos.open = true;
    fireEvent(atalhos, new Event('toggle'));
    expect(document.activeElement).toBe(campo());
  });

  it('código desconhecido avisa, mantém o carrinho e devolve o código para correção', async () => {
    render(<Pdv catalogo={catalogoFalso()} loja="L" operador="O" turno={null} />);
    await ler('7891000100103');
    await ler('9999999999999');
    expect(screen.getByRole('status').textContent).toMatch(/9999999999999 não encontrado.*carrinho foi mantido/);
    expect(campo().value).toBe('9999999999999');
    expect(total()).toBe('R$ 24,90');
    await ler('7891000200202');
    expect(total()).toBe('R$ 33,40');
  });

  it('busca por descrição, escolhe com setas e Enter', async () => {
    render(<Pdv catalogo={catalogoFalso()} loja="L" operador="O" turno={null} />);
    await ler('1kg');
    expect(screen.getAllByRole('option')).toHaveLength(1);
    fireEvent.keyDown(campo(), { key: 'Escape' });
    fireEvent.change(campo(), { target: { value: 'a' } });
    await act(async () => {
      fireEvent.keyDown(campo(), { key: 'Enter' });
    });
    const opcoes = await screen.findAllByRole('option');
    expect(opcoes.length).toBeGreaterThan(1);
    fireEvent.keyDown(campo(), { key: 'ArrowDown' });
    fireEvent.keyDown(campo(), { key: 'Enter' });
    expect(within(screen.getByRole('table')).getAllByRole('row')).toHaveLength(2);
  });

  it('edita quantidade (F4), ajusta com +/−, recusa inválida e remove com Delete', async () => {
    render(<Pdv catalogo={catalogoFalso()} loja="L" operador="O" turno={null} />);
    await ler('7891000100103');
    fireEvent.keyDown(campo(), { key: '+' });
    expect(total()).toBe('R$ 49,80');
    fireEvent.keyDown(campo(), { key: 'F4' });
    const q = screen.getByLabelText(/Quantidade de Arroz/) as HTMLInputElement;
    fireEvent.change(q, { target: { value: '1,5' } });
    fireEvent.keyDown(q, { key: 'Enter' });
    expect(screen.getByRole('status').textContent).toMatch(/inválida/);
    fireEvent.change(q, { target: { value: '4' } });
    fireEvent.keyDown(q, { key: 'Enter' });
    expect(total()).toBe('R$ 99,60');
    fireEvent.keyDown(campo(), { key: 'Delete' });
    expect(total()).toBe('R$ 0,00');
  });

  it('remove um item pelo botão da linha, sem teclado (toque), e mantém os demais', async () => {
    render(<Pdv catalogo={catalogoFalso()} loja="L" operador="O" turno={null} />);
    await ler('7891000100103');
    await ler('7891000200202');
    expect(total()).toBe('R$ 33,40');
    fireEvent.click(screen.getByRole('button', { name: 'Remover Arroz 5kg' }));
    expect(total()).toBe('R$ 8,50');
    expect(screen.queryByRole('button', { name: 'Remover Arroz 5kg' })).toBeNull();
    expect(screen.getByRole('status').textContent).toMatch(/Removido: Arroz 5kg/);
    fireEvent.click(screen.getByRole('button', { name: 'Remover Feijão 1kg' }));
    expect(total()).toBe('R$ 0,00');
    expect(screen.getByText(/Carrinho vazio/)).toBeTruthy();
  });

  it('F2 abre o pagamento por teclado; carrinho vazio não abre; F8 limpa com confirmação', async () => {
    render(<Pdv catalogo={catalogoFalso()} loja="L" operador="O" turno={null} />);
    fireEvent.keyDown(campo(), { key: 'F2' });
    expect(screen.queryByRole('dialog')).toBeNull();
    await ler('7891000100103');
    fireEvent.keyDown(campo(), { key: 'F2' });
    const dialogo = screen.getByRole('dialog');
    fireEvent.keyDown(dialogo.firstElementChild!, { key: '4' });
    fireEvent.keyDown(dialogo.firstElementChild!, { key: 'Enter' });
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(screen.getByText(/Pagamento: Pix/)).toBeTruthy();
    fireEvent.keyDown(campo(), { key: 'F8' });
    fireEvent.keyDown(screen.getByRole('dialog').firstElementChild!, { key: 'Escape' });
    expect(total()).toBe('R$ 24,90');
    fireEvent.keyDown(campo(), { key: 'F8' });
    fireEvent.keyDown(screen.getByRole('dialog').firstElementChild!, { key: 'Enter' });
    expect(total()).toBe('R$ 0,00');
  });

  it('falha de rede não perde o carrinho e permite tentar de novo', async () => {
    const catalogo = catalogoFalso();
    render(<Pdv catalogo={catalogo} loja="L" operador="O" turno={null} />);
    await ler('7891000100103');
    catalogo.porCodigo.mockRejectedValueOnce(new Error('rede'));
    await ler('7891000200202');
    expect(screen.getByRole('status').textContent).toMatch(/rede.*carrinho foi mantido/);
    expect(campo().value).toBe('7891000200202');
    await act(async () => {
      fireEvent.keyDown(campo(), { key: 'Enter' });
    });
    expect(total()).toBe('R$ 33,40');
  });
});

describe('PDV: conexão instável e rascunho (PWA-01)', () => {
  it('indica que a confirmação depende da rede quando está offline', async () => {
    render(<Pdv catalogo={catalogoFalso()} loja="Loja Centro" operador="Ana" turno={null} online={false} catalogoLocalEm="2026-12-12T10:00:00Z" />);
    // um aviso só, que também diz que o carrinho está guardado
    expect(screen.getAllByText(/Sem conexão/)).toHaveLength(1);
    expect(screen.getByText(/venda, pagamento, caixa e fiscal só são confirmados com a rede. O carrinho fica salvo neste aparelho/)).toBeTruthy();
    expect(screen.getByText(/catálogo salvo em/)).toBeTruthy();
    await ler('7891000100103');
    fireEvent.keyDown(campo(), { key: 'F2' });
    expect(await screen.findByText(/confirmação do pagamento e da venda depende da rede/)).toBeTruthy();
  });

  it('não mostra aviso de rede quando online', () => {
    render(<Pdv catalogo={catalogoFalso()} loja="Loja Centro" operador="Ana" turno={null} />);
    expect(screen.queryByText(/Sem conexão/)).toBeNull();
  });

  it('restaura o carrinho do rascunho e grava cada mudança, sem gravar na abertura', async () => {
    const aoMudar = vi.fn();
    const inicial = { itens: [{ produtoId: 'p1', sku: 'ARROZ5', descricao: 'Arroz 5kg', unidade: 'UN' as const, precoCentavos: 2490, quantidadeMilesimos: 2000 }] };
    render(<Pdv catalogo={catalogoFalso()} loja="Loja Centro" operador="Ana" turno={null} rascunho={{ inicial, aoMudar }} />);
    expect(total()).toMatch(/49,80/);
    expect(aoMudar).not.toHaveBeenCalled();
    await ler('7891000200202');
    expect(total()).toMatch(/58,30/);
    expect(aoMudar).toHaveBeenLastCalledWith(expect.objectContaining({ itens: expect.arrayContaining([expect.objectContaining({ produtoId: 'p2' })]) }));
  });
});

describe('PDV: etiqueta de balança (CAT-02)', () => {
  const etiqueta = '2000123003506';
  const queijo = produtos[2] as Produto;

  it('etiqueta de balança entra com a quantidade fracionada lida pela API', async () => {
    const balanca: BalancaPdv = {
      interpretarEtiqueta: vi.fn(async () => ({
        perfilId: 'b', equipamento: 'Balança', produto: queijo, quantidade: 0.35, precoUnitario: 39.99, total: 14,
        saldo: 5, saldoSuficiente: true,
      })),
    };
    render(<Pdv balanca={balanca} catalogo={catalogoFalso()} loja="L" operador="O" turno={null} />);
    await ler(etiqueta);
    expect(balanca.interpretarEtiqueta).toHaveBeenCalledWith(etiqueta);
    expect(total()).toBe('R$ 14,00'); // 0,350 × 39,99 = 13,9965
    expect(screen.getAllByText(/0,35 /).length).toBeGreaterThan(0);
  });

  it('código que não é etiqueta segue como código de barras comum', async () => {
    const balanca: BalancaPdv = {
      interpretarEtiqueta: vi.fn(async () => {
        throw new ErroApi(404, 'ETIQUETA_NAO_RECONHECIDA', 'não é etiqueta');
      }),
    };
    render(<Pdv balanca={balanca} catalogo={catalogoFalso()} loja="L" operador="O" turno={null} />);
    await ler('7891000100103');
    expect(total()).toBe('R$ 24,90');
  });

  it('etiqueta inválida explica o erro e mantém o carrinho', async () => {
    const balanca: BalancaPdv = {
      interpretarEtiqueta: vi.fn(async () => {
        throw new ErroApi(400, 'ETIQUETA_DIGITO_INVALIDO', 'O dígito verificador da etiqueta não confere.');
      }),
    };
    render(<Pdv balanca={balanca} catalogo={catalogoFalso()} loja="L" operador="O" turno={null} />);
    await ler('7891000100103'); // 400 aqui também é de etiqueta, pois o mock responde igual
    expect(screen.getByRole('status').textContent).toMatch(/dígito verificador.*carrinho foi mantido/);
    expect(campo().value).toBe('7891000100103');
  });
});

describe('PDV: foco do leitor (UX-02)', () => {
  it('mantém o foco no campo do leitor após incluir um item e aceita a leitura seguinte sem clique', async () => {
    render(<Pdv catalogo={catalogoFalso()} loja="L" operador="O" turno={null} />);
    await ler('7891000100103');
    expect(document.activeElement).toBe(campo());
    // a leitura seguinte entra direto, sem o operador tocar no campo
    await ler('7891000200202');
    expect(document.activeElement).toBe(campo());
    expect(total()).toBe('R$ 33,40');
  });

  it('a barra de total e pagamento fica na tela com o carrinho cheio', async () => {
    render(<Pdv catalogo={catalogoFalso()} loja="L" operador="O" turno={null} />);
    await ler('7891000100103');
    const barra = screen.getByRole('contentinfo', { name: 'Total e pagamento' });
    expect(barra.textContent).toMatch(/Pagamento \(F2\)/);
  });
});

// MERC-REV-004: com o pagamento aberto, o Tab chegava ao menu e Enter trocava de tela no meio da venda.
describe('PDV: foco preso nas janelas', () => {
  it('pagamento deixa a venda e o que está fora do PDV inertes e libera ao fechar', async () => {
    render(
      <>
        <button type="button">Contagem</button>
        <Pdv catalogo={catalogoFalso()} loja="L" operador="O" turno={null} />
      </>,
    );
    await ler('7891000100103');
    fireEvent.keyDown(campo(), { key: 'F2' });
    const janela = screen.getByRole('dialog');
    expect(screen.getByRole('button', { name: 'Contagem' }).hasAttribute('inert')).toBe(true);
    expect(campo().closest('[inert]')).not.toBeNull();
    expect(janela.closest('[inert]')).toBeNull();
    fireEvent.keyDown(janela.firstElementChild!, { key: 'Escape' });
    expect(document.querySelector('[inert]')).toBeNull();
    expect(document.activeElement).toBe(campo());
  });
});

describe('PDV: estoque no cartão do produto', () => {
  const saldo = (produtoId: string, quantidade: number, estoqueMinimo = 0) =>
    ({ produtoId, sku: 'S', descricao: 'x', unidade: 'UN' as const, quantidade, estoqueMinimo, atualizadoEm: null });
  const cartoes = () => screen.getByRole('region', { name: 'Produtos para toque' });
  // responde conforme a posição do produto no pedido: sem saldo, no mínimo, folgado
  const servico = () => vi.fn(async (ids: string[]) => ids.map((id, i) => saldo(id, [0, 3, 40][i % 3]!, i % 3 === 1 ? 5 : 0)));

  it('diz em texto quando não há saldo ou está baixo', async () => {
    const saldos = servico();
    render(<Pdv catalogo={catalogoFalso()} loja="Loja" operador="Ana" turno={null} saldos={saldos} />);
    await waitFor(() => expect(cartoes().textContent).toContain('Sem estoque'));
    expect(cartoes().textContent).toContain('Estoque baixo: 3 UN');
    expect(saldos).toHaveBeenCalledTimes(1);
  });

  it('sem conexão não mostra saldo, que estaria velho', async () => {
    const saldos = servico();
    render(<Pdv catalogo={catalogoFalso()} loja="Loja" operador="Ana" turno={null} online={false} saldos={saldos} />);
    await screen.findByRole('region', { name: 'Produtos para toque' });
    expect(saldos).not.toHaveBeenCalled();
    expect(cartoes().textContent).not.toMatch(/estoque/i);
  });

  it('se a consulta falhar, o cartão continua vendendo sem o saldo', async () => {
    render(<Pdv catalogo={catalogoFalso()} loja="Loja" operador="Ana" turno={null} saldos={vi.fn(async () => Promise.reject(new Error('403')))} />);
    await screen.findByRole('region', { name: 'Produtos para toque' });
    expect(cartoes().textContent).not.toMatch(/estoque/i);
  });
});
