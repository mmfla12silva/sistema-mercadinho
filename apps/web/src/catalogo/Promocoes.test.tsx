import { ErroApi, type Produto, type Promocao } from '@mercadinho/contracts';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { definirFusoDaLoja } from '../loja/hoje';
import { Promocoes, type ServicoPromocoes } from './Promocoes';

afterEach(cleanup);

const produto = (id: string, sku: string, descricao: string, preco = 10): Produto =>
  ({ id, sku, descricao, unidade: 'UN', preco, ativo: true, codigos: [] }) as Produto;
const arroz = produto('p1', 'ARROZ5', 'Arroz 5 kg', 25);
const feijao = produto('p2', 'FEIJAO1', 'Feijão carioca 1 kg', 9);

const emUmaHora = new Date(Date.now() + 3_600_000).toISOString();
const emUmDia = new Date(Date.now() + 86_400_000).toISOString();
const ontem = new Date(Date.now() - 86_400_000).toISOString();

const promocao = (extra: Partial<Promocao> = {}): Promocao => ({
  id: 'pr1', nome: 'Semana do arroz', tipo: 'PERCENTUAL', valor: 20, quantidadeMinima: 1, prioridade: 100, acumulavel: false,
  inicio: emUmaHora, fim: emUmDia, situacao: 'AGENDADA', produtoIds: ['p1'], criadaPor: 'u1', criadaEm: ontem, ...extra,
});

function servico(extra: Partial<ServicoPromocoes> = {}): ServicoPromocoes {
  return {
    listar: vi.fn(async () => [promocao()]),
    criar: vi.fn(async (d) => promocao({ ...d, id: 'novo', nome: d.nome })),
    atualizar: vi.fn(async (_id, d) => promocao({ ...d })),
    encerrar: vi.fn(async (id, motivo) => promocao({ id, situacao: 'CANCELADA', motivoEncerramento: motivo })),
    buscarProdutos: vi.fn(async (f) => (f.q ? [arroz] : [arroz, feijao])),
    ...extra,
  };
}

const paraCampo = (iso: string) => {
  const d = new Date(iso);
  const p = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}T${p(d.getHours())}:${p(d.getMinutes())}`;
};
const preencher = (rotulo: string | RegExp, valor: string) => fireEvent.change(screen.getByLabelText(rotulo), { target: { value: valor } });
const form = (nome: string) => screen.getByRole('form', { name: nome });

async function abrirNova(s: ServicoPromocoes) {
  render(<Promocoes servico={s} />);
  await screen.findByRole('list', { name: 'Lista de promoções' });
  fireEvent.click(screen.getByRole('button', { name: 'Nova promoção' }));
  return form('Nova promoção');
}

async function incluirArroz() {
  preencher(/Buscar produto/, 'arroz');
  fireEvent.click(screen.getByRole('button', { name: 'Buscar' }));
  fireEvent.click(await screen.findByRole('button', { name: 'Adicionar Arroz 5 kg' }));
}

describe('Promoções: lista', () => {
  it('mostra regra, vigência, prioridade, acúmulo e os produtos pelo nome', async () => {
    render(<Promocoes servico={servico()} />);
    const lista = await screen.findByRole('list', { name: 'Lista de promoções' });
    await waitFor(() => expect(lista.textContent).toMatch(/ARROZ5 · Arroz 5 kg/));
    expect(lista.textContent).toMatch(/Agendada/);
    expect(lista.textContent).toMatch(/Semana do arroz/);
    expect(lista.textContent).toMatch(/20% de desconto/);
    expect(lista.textContent).toMatch(/Prioridade 100 · não acumula/);
  });

  it('filtra por situação, avisa quando não há promoção e recupera de erro', async () => {
    const listar = vi.fn().mockRejectedValueOnce(new ErroApi(403, 'ACESSO_NEGADO', 'Sem permissão para promoções.')).mockResolvedValue([]);
    render(<Promocoes servico={servico({ listar })} />);
    expect((await screen.findByRole('alert')).textContent).toMatch(/Sem permissão para promoções/);
    fireEvent.click(screen.getByRole('button', { name: 'Tentar de novo' }));
    await screen.findByText('Nenhuma promoção.');
    fireEvent.change(screen.getByLabelText('Situação'), { target: { value: 'VIGENTE' } });
    await screen.findByText('Nenhuma promoção vigente.');
    expect(listar).toHaveBeenLastCalledWith({ situacao: 'VIGENTE', limite: 51, deslocamento: 0 });
  });

  it('editar só vale para agendada e encerrar só para agendada ou vigente', async () => {
    const listar = vi.fn(async () => [
      promocao({ id: 'a', nome: 'Agendada A', situacao: 'AGENDADA' }),
      promocao({ id: 'v', nome: 'Vigente V', situacao: 'VIGENTE', inicio: ontem }),
      promocao({ id: 'e', nome: 'Encerrada E', situacao: 'ENCERRADA', inicio: ontem, encerradaEm: ontem, motivoEncerramento: 'Fim do estoque' }),
    ]);
    render(<Promocoes servico={servico({ listar })} />);
    await screen.findByRole('list', { name: 'Lista de promoções' });
    expect(screen.getByRole('button', { name: 'Editar Agendada A' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Editar Vigente V' })).toBeNull();
    expect(screen.getByRole('button', { name: 'Encerrar Vigente V' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Cancelar Agendada A' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: /Encerrada E/ })).toBeNull();
    expect(screen.getByText(/Motivo: Fim do estoque/)).toBeTruthy();
  });
});

describe('Promoções: cadastro', () => {
  it('valida nome, valor, vigência e produtos antes de chamar a API', async () => {
    const s = servico();
    await abrirNova(s);
    const f = () => within(form('Nova promoção'));
    fireEvent.submit(form('Nova promoção'));
    expect(f().getByRole('alert').textContent).toMatch(/nome deve ter de 3 a 80/);
    preencher('Nome da promoção', 'Oferta do arroz');
    fireEvent.submit(form('Nova promoção'));
    expect(f().getByRole('alert').textContent).toMatch(/percentual deve ser maior que zero e menor que 100/);
    preencher('Desconto (%)', '100');
    fireEvent.submit(form('Nova promoção'));
    expect(f().getByRole('alert').textContent).toMatch(/menor que 100/);
    preencher('Desconto (%)', '12,5');
    preencher('Prioridade (1 vence, até 999)', '0');
    fireEvent.submit(form('Nova promoção'));
    expect(f().getByRole('alert').textContent).toMatch(/prioridade/);
    preencher('Prioridade (1 vence, até 999)', '10');
    fireEvent.submit(form('Nova promoção'));
    expect(f().getByRole('alert').textContent).toMatch(/início e o fim/);
    preencher('Início da vigência', paraCampo(emUmDia));
    preencher('Fim da vigência', paraCampo(emUmaHora));
    fireEvent.submit(form('Nova promoção'));
    expect(f().getByRole('alert').textContent).toMatch(/fim da vigência deve ser depois do início/);
    preencher('Início da vigência', paraCampo(ontem));
    preencher('Fim da vigência', paraCampo(emUmDia));
    fireEvent.submit(form('Nova promoção'));
    expect(f().getByRole('alert').textContent).toMatch(/anterior a agora/);
    preencher('Início da vigência', paraCampo(emUmaHora));
    fireEvent.submit(form('Nova promoção'));
    expect(f().getByRole('alert').textContent).toMatch(/ao menos um produto/);
    expect(s.criar).not.toHaveBeenCalled();
  });

  it('cria promoção percentual com os produtos escolhidos e atualiza a lista', async () => {
    const s = servico();
    await abrirNova(s);
    preencher('Nome da promoção', 'Oferta do arroz');
    preencher('Desconto (%)', '12,5');
    preencher('Quantidade mínima', '2');
    preencher('Prioridade (1 vence, até 999)', '10');
    fireEvent.click(screen.getByLabelText(/Acumula com outras/));
    preencher('Início da vigência', paraCampo(emUmaHora));
    preencher('Fim da vigência', paraCampo(emUmDia));
    await incluirArroz();
    expect(within(screen.getByRole('list', { name: 'Produtos da promoção' })).getByText(/ARROZ5 · Arroz 5 kg/)).toBeTruthy();
    fireEvent.submit(form('Nova promoção'));
    await screen.findByText(/Promoção "Oferta do arroz" cadastrada/);
    expect(s.criar).toHaveBeenCalledWith(
      expect.objectContaining({ nome: 'Oferta do arroz', tipo: 'PERCENTUAL', valor: 12.5, quantidadeMinima: 2, prioridade: 10, acumulavel: true, produtoIds: ['p1'] }),
    );
    expect(vi.mocked(s.listar).mock.calls.length).toBeGreaterThan(1);
    expect(screen.queryByRole('form', { name: 'Nova promoção' })).toBeNull();
  });

  it('preço fixo envia o valor por unidade; remover produto desfaz a escolha; erro da API aparece', async () => {
    const criar = vi.fn().mockRejectedValueOnce(new ErroApi(422, 'PROMOCAO_INICIO_NO_PASSADO', 'O início da vigência não pode ser anterior a agora.')).mockResolvedValue(promocao());
    const s = servico({ criar });
    await abrirNova(s);
    preencher('Nome da promoção', 'Arroz a 19,90');
    fireEvent.change(screen.getByLabelText('Tipo de promoção'), { target: { value: 'PRECO_FIXO' } });
    preencher('Preço promocional por unidade (R$)', '19,90');
    preencher('Início da vigência', paraCampo(emUmaHora));
    preencher('Fim da vigência', paraCampo(emUmDia));
    await incluirArroz();
    fireEvent.click(screen.getByRole('button', { name: 'Remover ARROZ5 · Arroz 5 kg' }));
    fireEvent.submit(form('Nova promoção'));
    expect(within(form('Nova promoção')).getByRole('alert').textContent).toMatch(/ao menos um produto/);
    await incluirArroz();
    fireEvent.submit(form('Nova promoção'));
    expect((await within(form('Nova promoção')).findByRole('alert')).textContent).toMatch(/não pode ser anterior a agora/);
    fireEvent.submit(form('Nova promoção'));
    await waitFor(() => expect(criar).toHaveBeenCalledTimes(2));
    expect(criar).toHaveBeenLastCalledWith(expect.objectContaining({ tipo: 'PRECO_FIXO', valor: 19.9, produtoIds: ['p1'] }));
  });
});

describe('Promoções: editar e encerrar', () => {
  it('edita a promoção agendada com os dados atuais e salva', async () => {
    const s = servico();
    render(<Promocoes servico={s} />);
    await screen.findByRole('list', { name: 'Lista de promoções' });
    fireEvent.click(screen.getByRole('button', { name: 'Editar Semana do arroz' }));
    expect((screen.getByLabelText('Nome da promoção') as HTMLInputElement).value).toBe('Semana do arroz');
    expect((screen.getByLabelText('Desconto (%)') as HTMLInputElement).value).toBe('20');
    await waitFor(() => expect(within(screen.getByRole('list', { name: 'Produtos da promoção' })).getByText(/ARROZ5/)).toBeTruthy());
    preencher('Desconto (%)', '25');
    fireEvent.submit(form('Editar promoção'));
    await screen.findByText(/Promoção "Semana do arroz" atualizada/);
    expect(s.atualizar).toHaveBeenCalledWith('pr1', expect.objectContaining({ valor: 25, produtoIds: ['p1'] }));
  });

  it('encerrar exige motivo, cancela a agendada e avisa que o preço aplicado não muda', async () => {
    const s = servico();
    render(<Promocoes servico={s} />);
    await screen.findByRole('list', { name: 'Lista de promoções' });
    fireEvent.click(screen.getByRole('button', { name: 'Cancelar Semana do arroz' }));
    expect(screen.getByText(/mantêm o preço aplicado/)).toBeTruthy();
    fireEvent.submit(form('Encerrar promoção'));
    expect(within(form('Encerrar promoção')).getByRole('alert').textContent).toMatch(/de 3 a 200 caracteres/);
    expect(s.encerrar).not.toHaveBeenCalled();
    preencher('Motivo', 'Fornecedor atrasou a entrega');
    fireEvent.submit(form('Encerrar promoção'));
    await screen.findByText(/Promoção "Semana do arroz" cancelada/);
    expect(s.encerrar).toHaveBeenCalledWith('pr1', 'Fornecedor atrasou a entrega');
  });

  it('encerrar promoção já encerrada mostra o erro da API', async () => {
    const encerrar = vi.fn().mockRejectedValue(new ErroApi(409, 'PROMOCAO_JA_ENCERRADA', 'Esta promoção já está encerrada.'));
    const listar = vi.fn(async () => [promocao({ situacao: 'VIGENTE', inicio: ontem })]);
    render(<Promocoes servico={servico({ encerrar, listar })} />);
    await screen.findByRole('list', { name: 'Lista de promoções' });
    fireEvent.click(screen.getByRole('button', { name: 'Encerrar Semana do arroz' }));
    preencher('Motivo', 'Estoque acabou');
    fireEvent.submit(form('Encerrar promoção'));
    expect((await within(form('Encerrar promoção')).findByRole('alert')).textContent).toMatch(/já está encerrada/);
  });
});

describe('Promoções: fuso da loja', () => {
  afterEach(() => definirFusoDaLoja(undefined));

  it('grava a vigência como hora da loja, mesmo com o aparelho em outro fuso', async () => {
    definirFusoDaLoja('America/Noronha');
    const s = servico();
    const f = await abrirNova(s);
    await incluirArroz();
    preencher('Nome da promoção', 'Fim de ano');
    preencher('Desconto (%)', '10');
    preencher('Início da vigência', '2099-12-31T23:00');
    preencher('Fim da vigência', '2099-12-31T23:59');
    fireEvent.submit(f);
    await waitFor(() => expect(s.criar).toHaveBeenCalled());
    expect(vi.mocked(s.criar).mock.calls[0]![0]).toMatchObject({ inicio: '2100-01-01T01:00:00.000Z', fim: '2100-01-01T01:59:00.000Z' });
  });

  it('mostra a vigência na hora da loja e diz qual é o fuso', async () => {
    definirFusoDaLoja('America/Cuiaba');
    render(<Promocoes servico={servico({ listar: vi.fn(async () => [promocao({ inicio: '2027-01-01T03:00:00Z', fim: '2027-01-01T03:59:00Z' })]) })} />);
    const lista = await screen.findByRole('list', { name: 'Lista de promoções' });
    expect(lista.textContent).toMatch(/31\/12\/(20)?26,? 23:00/);
    fireEvent.click(screen.getByRole('button', { name: 'Editar Semana do arroz' }));
    expect((screen.getByLabelText('Início da vigência') as HTMLInputElement).value).toBe('2026-12-31T23:00');
    expect(form('Editar promoção').textContent).toContain('fuso da loja (America/Cuiaba)');
  });
});
