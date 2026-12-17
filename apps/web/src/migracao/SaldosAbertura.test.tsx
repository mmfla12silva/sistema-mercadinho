import { ErroApi, type AnaliseSaldosAbertura, type CargaSaldosAbertura, type ConciliacaoSaldosAbertura, type ItemSaldoAbertura } from '@mercadinho/contracts';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { SaldosAbertura, type ServicoSaldosAbertura } from './SaldosAbertura';

afterEach(cleanup);

const CSV = 'tipo;documento;pessoa;referencia;vencimento;original;baixado;saldo\nFIADO;52998224725;Maria Silva;C-1;2026-12-20;100,00;40,00;60,00\n';

const conciliacao = (extra: Partial<ConciliacaoSaldosAbertura> = {}): ConciliacaoSaldosAbertura => ({
  conciliado: true,
  totais: [{ tipo: 'RECEBER_FIADO', linhas: 1, saldoOrigem: 60, saldoImportado: 60, saldoExistente: 0, saldoRegistrado: 0, saldoSegregado: 0, controle: 60, diferencaControle: 0, saldoNoFinanceiro: null, diferencaFinanceiro: null }],
  porPessoa: [], porVencimento: [], divergencias: [], pendencias: [], ...extra,
});

const analise = (extra: Partial<AnaliseSaldosAbertura> = {}): AnaliseSaldosAbertura => ({
  dataCorte: '2026-12-15', totalLinhas: 1, importaveis: 1, registrados: 0, existentes: 0, segregados: 0, comErro: 0,
  linhas: [], conciliacao: conciliacao(), ...extra,
});

const carga = (extra: Partial<CargaSaldosAbertura> = {}): CargaSaldosAbertura => ({
  id: 'k1', chaveCarga: 'x', arquivoNome: null, origemDados: 'Caderneta 2026', dataCorte: '2026-12-15', operadorId: 'u1', totalLinhas: 1,
  importados: 1, registrados: 0, existentes: 0, segregados: 0, linhasComErro: 0, criadoEm: '2026-12-16T12:00:00Z', itens: [], conciliacao: null, ...extra,
});

const item = (extra: Partial<ItemSaldoAbertura> = {}): ItemSaldoAbertura => ({
  id: 'i1', linha: 2, tipo: 'RECEBER_FIADO', pessoaDocumento: null, pessoaNome: 'Fulano sem cadastro', clienteId: null, fornecedorId: null,
  documentoRef: 'C-9', vencimento: '2026-12-30', valorOriginal: 50, valorBaixado: 0, saldo: 50, situacao: 'SEGREGADO',
  codigo: 'PESSOA_NAO_ENCONTRADA', mensagem: 'Cliente não encontrado.', contaId: null, ...extra,
});

function servico(extra: Partial<ServicoSaldosAbertura> = {}): ServicoSaldosAbertura {
  return {
    simular: vi.fn(async () => analise()),
    importar: vi.fn(async () => carga()),
    cargas: vi.fn(async () => [carga()]),
    carga: vi.fn(async () => carga({ conciliacao: conciliacao({ totais: [{ ...conciliacao().totais[0]!, saldoNoFinanceiro: 60, diferencaFinanceiro: 0 }] }), itens: [item({ situacao: 'IMPORTADO', mensagem: null })] })),
    segregados: vi.fn(async () => [item()]),
    ...extra,
  };
}

const preencher = (rotulo: string | RegExp, valor: string) => fireEvent.change(screen.getByLabelText(rotulo), { target: { value: valor } });
const AMANHA = new Date(Date.now() + 2 * 86_400_000).toISOString().slice(0, 10);
const ONTEM = new Date(Date.now() - 86_400_000).toISOString().slice(0, 10);

function preencherCarga() {
  preencher('Data de corte', ONTEM);
  preencher('Origem dos dados', 'Caderneta 2026');
  preencher('Ou cole a planilha', CSV);
}

describe('Saldos de abertura: acesso', () => {
  it('quem só consulta não vê o formulário e abre nas cargas', async () => {
    const s = servico();
    render(<SaldosAbertura servico={s} permissoes={{ gerenciar: false }} />);
    expect(screen.queryByRole('tab', { name: 'Nova carga' })).toBeNull();
    expect(await screen.findByText(/Caderneta 2026/)).toBeTruthy();
    expect(s.simular).not.toHaveBeenCalled();
  });
});

describe('Saldos de abertura: simulação e importação', () => {
  it('valida data, planilha e controles antes de chamar a API', async () => {
    const s = servico();
    render(<SaldosAbertura servico={s} permissoes={{ gerenciar: true }} />);
    fireEvent.click(screen.getByRole('button', { name: 'Simular' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/data de corte/);
    preencher('Data de corte', AMANHA);
    fireEvent.click(screen.getByRole('button', { name: 'Simular' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/não pode ser futura/);
    preencher('Data de corte', ONTEM);
    fireEvent.click(screen.getByRole('button', { name: 'Simular' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/arquivo CSV ou cole/);
    preencher('Ou cole a planilha', CSV);
    preencher(/controle — fiado/, 'abc');
    fireEvent.click(screen.getByRole('button', { name: 'Simular' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/Total de controle inválido/);
    expect(s.simular).not.toHaveBeenCalled();
  });

  it('simula, mostra a conciliação e só então libera a importação', async () => {
    const s = servico();
    render(<SaldosAbertura servico={s} permissoes={{ gerenciar: true }} />);
    preencherCarga();
    preencher(/controle — fiado/, '60,00');
    expect((screen.getByRole('button', { name: 'Importar' }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.click(screen.getByRole('button', { name: 'Simular' }));
    const resultado = await screen.findByLabelText('Resultado da simulação');
    expect(resultado.textContent).toMatch(/Simulação \(nada foi gravado\)/);
    expect(resultado.textContent).toMatch(/1 a importar/);
    expect(within(resultado).getByRole('table', { name: 'Conciliação por tipo' }).textContent).toMatch(/Fiado a receber/);
    expect(s.simular).toHaveBeenCalledWith({ dataCorte: ONTEM, csv: CSV, totalControleReceber: 60 });
    expect((screen.getByRole('button', { name: 'Importar' }) as HTMLButtonElement).disabled).toBe(false);
  });

  it('lê o arquivo CSV escolhido e o envia na simulação', async () => {
    const s = servico();
    render(<SaldosAbertura servico={s} permissoes={{ gerenciar: true }} />);
    preencher('Data de corte', ONTEM);
    const arquivo = new File([CSV], 'caderneta.csv', { type: 'text/csv' });
    fireEvent.change(screen.getByLabelText('Arquivo CSV'), { target: { files: [arquivo] } });
    await waitFor(() => expect((screen.getByLabelText('Ou cole a planilha') as HTMLTextAreaElement).value).toBe(CSV));
    fireEvent.click(screen.getByRole('button', { name: 'Simular' }));
    await screen.findByLabelText('Resultado da simulação');
    expect(s.simular).toHaveBeenCalledWith({ dataCorte: ONTEM, csv: CSV });
  });

  it('mudou a planilha depois de simular: a importação fica bloqueada até simular de novo', async () => {
    render(<SaldosAbertura servico={servico()} permissoes={{ gerenciar: true }} />);
    preencherCarga();
    fireEvent.click(screen.getByRole('button', { name: 'Simular' }));
    await screen.findByLabelText('Resultado da simulação');
    preencher('Ou cole a planilha', CSV + 'FIADO;;Outro;C-2;2026-12-21;10;0;10\n');
    expect((screen.getByRole('button', { name: 'Importar' }) as HTMLButtonElement).disabled).toBe(true);
    expect(screen.getByText(/mudaram depois da simulação/)).toBeTruthy();
  });

  it('importa com chave estável: o mesmo conteúdo reenviado reaproveita a chave', async () => {
    const s = servico({ importar: vi.fn().mockRejectedValueOnce(new Error('queda')).mockResolvedValue(carga()) });
    render(<SaldosAbertura servico={s} permissoes={{ gerenciar: true }} />);
    preencherCarga();
    fireEvent.click(screen.getByRole('button', { name: 'Simular' }));
    await screen.findByLabelText('Resultado da simulação');
    fireEvent.click(screen.getByRole('button', { name: 'Importar' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/Não foi possível concluir/);
    fireEvent.click(screen.getByRole('button', { name: 'Importar' }));
    expect(await screen.findByRole('status')).toBeTruthy();
    const [a, b] = (s.importar as ReturnType<typeof vi.fn>).mock.calls;
    expect(a![0].chaveCarga).toBe(b![0].chaveCarga);
    expect(a![0]).toMatchObject({ origemDados: 'Caderneta 2026', dataCorte: ONTEM });
    expect(screen.getByRole('status').textContent).toMatch(/1 título\(s\)/);
  });

  it('exige a origem dos dados na importação', async () => {
    const s = servico();
    render(<SaldosAbertura servico={s} permissoes={{ gerenciar: true }} />);
    preencherCarga();
    preencher('Origem dos dados', 'ab');
    fireEvent.click(screen.getByRole('button', { name: 'Simular' }));
    await screen.findByLabelText('Resultado da simulação');
    fireEvent.click(screen.getByRole('button', { name: 'Importar' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/origem dos dados/);
    expect(s.importar).not.toHaveBeenCalled();
  });

  it('total de controle que não fecha: mostra a recusa da API e nada é dado como importado', async () => {
    const s = servico({ importar: vi.fn(async () => { throw new ErroApi(422, 'TOTAL_CONTROLE_DIVERGE', 'O total de controle não fecha com a planilha.'); }) });
    render(<SaldosAbertura servico={s} permissoes={{ gerenciar: true }} />);
    preencherCarga();
    fireEvent.click(screen.getByRole('button', { name: 'Simular' }));
    await screen.findByLabelText('Resultado da simulação');
    fireEvent.click(screen.getByRole('button', { name: 'Importar' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/não fecha/);
    expect(screen.queryByRole('status')).toBeNull();
  });

  it('com segregadas ou erros pede confirmação e lista os problemas por linha', async () => {
    const problema = { linha: 3, tipo: 'RECEBER_FIADO' as const, pessoa: 'Fulano sem cadastro', documento: '', referencia: 'C-9', vencimento: '2026-12-30', valorOriginal: 50, valorBaixado: 0, saldo: 50, situacao: 'SEGREGADO' as const, problemas: [{ gravidade: 'SEGREGAR' as const, codigo: 'PESSOA_NAO_ENCONTRADA', mensagem: 'Cliente não encontrado nesta loja.' }] };
    const s = servico({
      simular: vi.fn(async () => analise({ segregados: 1, linhas: [problema], conciliacao: conciliacao({ conciliado: false, pendencias: ['1 linha segregada aguarda revisão.'] }) })),
    });
    render(<SaldosAbertura servico={s} permissoes={{ gerenciar: true }} />);
    preencherCarga();
    fireEvent.click(screen.getByRole('button', { name: 'Simular' }));
    const linhas = await screen.findByRole('list', { name: 'Linhas com problema' });
    expect(linhas.textContent).toMatch(/Linha 3/);
    expect(linhas.textContent).toMatch(/Cliente não encontrado nesta loja/);
    expect(screen.getByRole('list', { name: 'Pendências' }).textContent).toMatch(/aguarda revisão/);
    fireEvent.click(screen.getByRole('button', { name: 'Importar' }));
    const aviso = screen.getByRole('alertdialog', { name: 'Confirmar importação' });
    expect(s.importar).not.toHaveBeenCalled();
    fireEvent.click(within(aviso).getByRole('button', { name: 'Importar o restante' }));
    await waitFor(() => expect(s.importar).toHaveBeenCalledTimes(1));
  });
});

describe('Saldos de abertura: divergência de controle', () => {
  it('a simulação que já aponta divergência de total bloqueia a importação', async () => {
    const s = servico({
      simular: vi.fn(async () => analise({ conciliacao: conciliacao({ conciliado: false, divergencias: ['Total de controle de fiado a receber 999.00 contra 60.00.'] }) })),
    });
    render(<SaldosAbertura servico={s} permissoes={{ gerenciar: true }} />);
    preencherCarga();
    fireEvent.click(screen.getByRole('button', { name: 'Simular' }));
    await screen.findByLabelText('Resultado da simulação');
    expect((screen.getByRole('button', { name: 'Importar' }) as HTMLButtonElement).disabled).toBe(true);
    expect(screen.getByText(/total de controle não fecha/i)).toBeTruthy();
    expect(screen.getByRole('list', { name: 'Divergências' }).textContent).toMatch(/999.00/);
    expect(s.importar).not.toHaveBeenCalled();
  });
});

describe('Saldos de abertura: consulta', () => {
  it('lista as cargas e abre a conciliação contra o financeiro', async () => {
    const s = servico();
    render(<SaldosAbertura servico={s} permissoes={{ gerenciar: true }} />);
    fireEvent.click(screen.getByRole('tab', { name: 'Cargas anteriores' }));
    await screen.findByText(/Caderneta 2026/);
    fireEvent.click(screen.getByRole('button', { name: 'Ver conciliação' }));
    const janela = await screen.findByRole('dialog', { name: 'Carga de saldos de abertura' });
    expect(await within(janela).findByRole('table', { name: 'Conciliação por tipo' })).toBeTruthy();
    expect(janela.textContent).toMatch(/No financeiro/);
    expect(janela.textContent).toMatch(/não é receita nem despesa/);
    expect(s.carga).toHaveBeenCalledWith('k1');
  });

  it('sem cargas avisa; erro da API aparece como alerta', async () => {
    const s = servico({ cargas: vi.fn(async () => []) });
    render(<SaldosAbertura servico={s} permissoes={{ gerenciar: false }} />);
    expect(await screen.findByText('Nenhuma carga importada ainda.')).toBeTruthy();
    cleanup();
    render(<SaldosAbertura servico={servico({ cargas: vi.fn(async () => { throw new ErroApi(403, 'ACESSO_NEGADO', 'Sem permissão.'); }) })} permissoes={{ gerenciar: false }} />);
    expect((await screen.findByRole('alert')).textContent).toMatch(/Sem permissão/);
  });

  it('mostra as linhas segregadas para revisão', async () => {
    render(<SaldosAbertura servico={servico()} permissoes={{ gerenciar: false }} />);
    fireEvent.click(screen.getByRole('tab', { name: 'Segregados' }));
    const lista = await screen.findByRole('list', { name: 'Linhas segregadas' });
    expect(lista.textContent).toMatch(/Fulano sem cadastro/);
    expect(lista.textContent).toMatch(/Segregado para revisão/);
    expect(lista.textContent).toMatch(/Cliente não encontrado/);
  });
});
