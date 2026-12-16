import { ErroApi, type ContaPagar, type DocumentoCompra, type Produto, type ResumoDocumentoCompra } from '@mercadinho/contracts';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { CreditoFornecedor, Documentos, type PermissoesDocumentos, type ServicoDocumentosCompra } from './Documentos';

afterEach(cleanup);

const TUDO: PermissoesDocumentos = { registrar: true, conferir: true, obrigacao: true, devolver: true };
const NADA: PermissoesDocumentos = { registrar: false, conferir: false, obrigacao: false, devolver: false };
const resumo = (extra: Partial<ResumoDocumentoCompra> = {}): ResumoDocumentoCompra => ({
  id: 'd1', fornecedorId: 'f1', fornecedorNome: 'Distribuidora Sul', numero: '123', serie: '1', emissao: '2026-12-10', valorTotal: 100, status: 'REGISTRADO', divergencias: 0, criadoEm: '2026-12-10T10:00:00Z', ...extra,
});
const doc = (extra: Partial<DocumentoCompra> = {}): DocumentoCompra => ({
  id: 'd1', fornecedorId: 'f1', fornecedorNome: 'Distribuidora Sul', numero: '123', serie: '1', origem: 'MANUAL', emissao: '2026-12-10', valorTotal: 100, valorItens: 100,
  status: 'REGISTRADO', criadoPor: 'u1', criadoEm: '2026-12-10T10:00:00Z',
  itens: [{ id: 'i1', produtoId: 'pr1', sku: 'ARROZ5', descricao: 'Arroz 5 kg', quantidade: 10, custoUnitario: 10, valor: 100, quantidadeDevolvida: 0 }],
  divergencias: [], ...extra,
});
const conferido = (extra: Partial<DocumentoCompra> = {}) => doc({ status: 'CONFERIDO', itens: [{ ...doc().itens[0]!, quantidadeEntregue: 10 }], ...extra });
const produto: Produto = { id: 'pr1', sku: 'ARROZ5', descricao: 'Arroz 5 kg', unidade: 'UN', preco: 25, ativo: true, codigos: [] };
const conta = { id: 'c1', numero: 4, valorTotal: 100, parcelas: [{ id: 'x' }, { id: 'y' }] } as unknown as ContaPagar;

function montar(perm = TUDO, extra: Partial<ServicoDocumentosCompra> = {}, lista = [resumo()], detalhe = doc()) {
  const servico: ServicoDocumentosCompra = {
    documentos: vi.fn(async () => lista),
    documento: vi.fn(async () => detalhe),
    registrarDocumento: vi.fn(async () => doc()),
    conferir: vi.fn(async () => conferido()),
    gerarObrigacao: vi.fn(async () => conta),
    devolucoes: vi.fn(async () => []),
    devolverAoFornecedor: vi.fn(async () => ({ id: 'dv1', valorTotal: 20, motivo: 'DEFEITO' }) as never),
    creditos: vi.fn(async () => ({ fornecedorId: 'f1', fornecedorNome: 'Distribuidora Sul', saldo: 20, lancamentos: [{ id: 'cr1', devolucaoId: 'dv1', documentoId: 'd1', valor: 20, criadoEm: '2026-12-11T10:00:00Z' }] })),
    fornecedores: vi.fn(async () => [{ id: 'f1', nome: 'Distribuidora Sul', ativo: true }]),
    pedidosEmAberto: vi.fn(async () => []),
    pedido: vi.fn(),
    produtos: vi.fn(async () => [produto]),
    ...extra,
  };
  render(<Documentos servico={servico} permissoes={perm} />);
  return servico;
}
const preencher = (rotulo: RegExp | string, valor: string) => fireEvent.change(screen.getByLabelText(rotulo), { target: { value: valor } });
const abrir = async () => fireEvent.click(await screen.findByRole('button', { name: /Documento 123/ }));
const alertas = async () => (await screen.findAllByRole('alert')).map((a) => a.textContent).join(' | ');

describe('Documentos de compra', () => {
  it('lista os documentos com situação e divergências', async () => {
    montar(TUDO, {}, [resumo({ divergencias: 2, status: 'CONFERIDO', contaPagarId: 'c1' })]);
    expect(await screen.findByText('Documento 123/1')).toBeTruthy();
    expect(screen.getByText('2 divergência(s)')).toBeTruthy();
    expect(screen.getByText('Obrigação gerada')).toBeTruthy();
    expect(screen.getAllByText('Conferido').length).toBeGreaterThan(0);
  });

  it('registra um documento: itens, total padrão pela soma e chave inválida recusada', async () => {
    const servico = montar();
    fireEvent.click(await screen.findByRole('button', { name: 'Registrar documento' }));
    await screen.findByRole('option', { name: 'Distribuidora Sul' });
    fireEvent.submit(screen.getByRole('form', { name: 'Documento de compra' }));
    expect(await alertas()).toMatch(/Escolha o fornecedor/);
    preencher('Fornecedor', 'f1');
    preencher('Número', '000123');
    preencher('Chave de acesso (44 dígitos)', '123');
    fireEvent.submit(screen.getByRole('form', { name: 'Documento de compra' }));
    expect(await alertas()).toMatch(/44 dígitos/);
    preencher('Chave de acesso (44 dígitos)', '');
    preencher('Buscar produto', 'arroz');
    fireEvent.click(screen.getByRole('button', { name: 'Procurar' }));
    fireEvent.click(await screen.findByRole('button', { name: /Adicionar Arroz 5 kg/ }));
    preencher('Quantidade de Arroz 5 kg', '10');
    preencher('Custo unitário de Arroz 5 kg', '12,5');
    expect(screen.getByTestId('soma-itens').textContent).toMatch(/125,00/);
    fireEvent.submit(screen.getByRole('form', { name: 'Documento de compra' }));
    await screen.findByText(/Documento 123 registrado/);
    const enviado = vi.mocked(servico.registrarDocumento).mock.calls[0]![0];
    expect(enviado).toMatchObject({ fornecedorId: 'f1', numero: '000123', valorTotal: 125, itens: [{ produtoId: 'pr1', quantidade: 10, custoUnitario: 12.5 }] });
  });

  it('traz os itens pendentes do pedido de origem escolhido', async () => {
    const servico = montar(TUDO, {
      pedidosEmAberto: vi.fn(async () => [{ id: 'p1', numero: 5, fornecedorId: 'f1', fornecedorNome: 'D', status: 'APROVADO' as const, valorTotal: 100, criadoEm: '2026-12-01T10:00:00Z' }]),
      pedido: vi.fn(async () => ({ itens: [{ id: 'pi', produtoId: 'pr1', sku: 'ARROZ5', descricao: 'Arroz 5 kg', unidade: 'UN', quantidade: 10, custoUnitario: 10, quantidadeRecebida: 4, quantidadeCancelada: 0, quantidadePendente: 6 }] }) as never),
    });
    fireEvent.click(await screen.findByRole('button', { name: 'Registrar documento' }));
    await screen.findByRole('option', { name: 'Distribuidora Sul' });
    preencher('Fornecedor', 'f1');
    fireEvent.change(await screen.findByLabelText('Pedido de origem'), { target: { value: 'p1' } });
    expect(((await screen.findByLabelText('Quantidade de Arroz 5 kg')) as HTMLInputElement).value).toBe('6');
    expect(servico.pedido).toHaveBeenCalledWith('p1');
  });

  it('confere a entrega: exige justificativa da diferença e do total', async () => {
    const servico = montar(TUDO, {}, [resumo()], doc({ valorTotal: 110 }));
    await abrir();
    fireEvent.click(await screen.findByRole('button', { name: 'Conferir entrega' }));
    preencher('Entregue de Arroz 5 kg', '8');
    fireEvent.submit(screen.getByRole('form', { name: 'Conferir entrega' }));
    expect(await alertas()).toMatch(/Justifique a diferença de Arroz 5 kg/);
    preencher('Justificativa de Arroz 5 kg', 'Duas caixas avariadas');
    fireEvent.submit(screen.getByRole('form', { name: 'Conferir entrega' }));
    expect(await alertas()).toMatch(/total do documento difere/);
    preencher(/Justificativa do total/, 'Frete cobrado na nota');
    fireEvent.submit(screen.getByRole('form', { name: 'Conferir entrega' }));
    await screen.findByText(/Documento 123 conferido/);
    expect(servico.conferir).toHaveBeenCalledWith('d1', {
      justificativaTotal: 'Frete cobrado na nota',
      itens: [{ documentoItemId: 'i1', quantidadeEntregue: 8, justificativa: 'Duas caixas avariadas' }],
    });
  });

  it('mostra o erro da API na conferência', async () => {
    montar(TUDO, { conferir: vi.fn(async () => { throw new ErroApi(409, 'DOCUMENTO_JA_CONFERIDO', 'O documento já foi conferido.'); }) });
    await abrir();
    fireEvent.click(await screen.findByRole('button', { name: 'Conferir entrega' }));
    fireEvent.submit(screen.getByRole('form', { name: 'Conferir entrega' }));
    expect(await alertas()).toMatch(/já foi conferido/);
  });

  it('gera a obrigação dividindo o total em parcelas mensais', async () => {
    const servico = montar(TUDO, {}, [resumo({ status: 'CONFERIDO' })], conferido());
    await abrir();
    fireEvent.click(await screen.findByRole('button', { name: 'Gerar obrigação a pagar' }));
    preencher('Parcelas', '3');
    preencher('Primeiro vencimento', '2099-01-31');
    fireEvent.submit(screen.getByRole('form', { name: 'Gerar obrigação' }));
    await screen.findByText(/Obrigação 4 gerada/);
    const [id, parcelas, categoria] = vi.mocked(servico.gerarObrigacao).mock.calls[0]!;
    expect(id).toBe('d1');
    expect(parcelas).toEqual([
      { vencimento: '2099-01-31', valor: 33.34 },
      { vencimento: '2099-02-28', valor: 33.33 },
      { vencimento: '2099-03-31', valor: 33.33 },
    ]);
    expect(categoria).toBe('Mercadorias');
  });

  it('devolve ao fornecedor: limita à quantidade entregue e usa chave de operação', async () => {
    const servico = montar(TUDO, {}, [resumo({ status: 'CONFERIDO' })], conferido());
    await abrir();
    fireEvent.click(await screen.findByRole('button', { name: 'Devolver ao fornecedor' }));
    fireEvent.submit(screen.getByRole('form', { name: 'Devolver ao fornecedor' }));
    expect(await alertas()).toMatch(/ao menos um item/);
    preencher(/Devolver de Arroz 5 kg/, '11');
    fireEvent.submit(screen.getByRole('form', { name: 'Devolver ao fornecedor' }));
    expect(await alertas()).toMatch(/até 10/);
    preencher(/Devolver de Arroz 5 kg/, '2');
    preencher('Motivo', 'AVARIA');
    fireEvent.submit(screen.getByRole('form', { name: 'Devolver ao fornecedor' }));
    await screen.findByText(/Devolução de R\$\s*20,00 registrada/);
    const dev = vi.mocked(servico.devolverAoFornecedor).mock.calls[0]![0];
    expect(dev).toMatchObject({ documentoId: 'd1', motivo: 'AVARIA', itens: [{ documentoItemId: 'i1', quantidade: 2 }] });
    expect(dev.chaveOperacao).toBeTruthy();
  });

  it('quem só consulta vê o documento sem nenhuma ação; obrigação some após gerada', async () => {
    montar(NADA, {}, [resumo({ status: 'CONFERIDO' })], conferido());
    expect(screen.queryByRole('button', { name: 'Registrar documento' })).toBeNull();
    await abrir();
    await screen.findByText(/Itens/);
    for (const n of ['Conferir entrega', 'Gerar obrigação a pagar', 'Devolver ao fornecedor']) expect(screen.queryByRole('button', { name: n })).toBeNull();
    cleanup();
    montar(TUDO, {}, [resumo({ status: 'CONFERIDO' })], conferido({ contaPagarId: 'c1' }));
    await abrir();
    await screen.findByText(/obrigação gerada em A pagar/);
    expect(screen.queryByRole('button', { name: 'Gerar obrigação a pagar' })).toBeNull();
  });

  it('mostra divergências e devoluções já feitas', async () => {
    montar(
      TUDO,
      { devolucoes: vi.fn(async () => [{ id: 'dv1', valorTotal: 20, motivo: 'AVARIA', criadoEm: '2026-12-11T10:00:00Z' }] as never) },
      [resumo({ status: 'CONFERIDO' })],
      conferido({ divergencias: [{ id: 'dg1', tipo: 'QUANTIDADE_ENTREGA_DOCUMENTO', esperado: 10, encontrado: 8, justificativa: 'Caixas avariadas', operadorId: 'u1', criadoEm: '2026-12-10T10:00:00Z' }] }),
    );
    await abrir();
    expect(await screen.findByText('Entrega difere do documento')).toBeTruthy();
    expect(screen.getByText(/Justificativa: Caixas avariadas/)).toBeTruthy();
    expect(await screen.findByText(/Avaria/)).toBeTruthy();
  });

  it('crédito do fornecedor mostra o saldo e os lançamentos', async () => {
    const servico = montar();
    render(<CreditoFornecedor servico={servico} fornecedorId="f1" aoFechar={() => undefined} />);
    expect(await screen.findByText(/Saldo de crédito/)).toBeTruthy();
    await waitFor(() => expect(screen.getByRole('list', { name: 'Lançamentos de crédito' })).toBeTruthy());
  });
});
