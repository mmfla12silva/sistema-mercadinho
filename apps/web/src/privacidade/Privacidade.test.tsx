import { ErroApi, type Cliente, type DadosDoTitular, type SolicitacaoTitular } from '@mercadinho/contracts';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Privacidade, type PermissoesPrivacidade, type ServicoPrivacidade } from './Privacidade';

afterEach(cleanup);

const cliente = (id: string, nome: string, ativo = true): Cliente =>
  ({ id, nome, documento: '123.456.789-09', documentoMascarado: false, telefone: null, email: null, ativo, criadoEm: '2026-01-01T00:00:00Z', atualizadoEm: null }) as Cliente;
const maria = cliente('c1', 'Maria Silva');

const futuro = new Date(Date.now() + 10 * 86_400_000).toISOString().slice(0, 10);
const passado = new Date(Date.now() - 3 * 86_400_000).toISOString().slice(0, 10);

const solicitacao = (extra: Partial<SolicitacaoTitular> = {}): SolicitacaoTitular => ({
  id: 's1', clienteId: 'c1', tipo: 'ACESSO', descricao: null, status: 'ABERTA', prazoAte: futuro, abertaPor: 'u1',
  abertaEm: '2026-12-10T12:00:00Z', resolvidaPor: null, resolvidaEm: null, resolucao: null, ...extra,
});

const dados: DadosDoTitular = {
  geradoEm: '2026-12-16T12:00:00Z', clienteId: 'c1', nome: 'Maria Silva', documento: '12345678909', telefone: '11999990000',
  email: 'maria@exemplo.test', ativo: true, anonimizado: false, criadoEm: '2026-01-01T00:00:00Z',
  historico: { clienteId: 'c1', fiado: {} as never, vendas: [{} as never, {} as never], titulos: [{} as never] },
};

function servico(extra: Partial<ServicoPrivacidade> = {}): ServicoPrivacidade {
  return {
    solicitacoes: vi.fn(async () => [solicitacao()]),
    abrirSolicitacao: vi.fn(async (p) => solicitacao({ ...p, id: 'novo' })),
    resolverSolicitacao: vi.fn(async (id, decisao, resolucao) =>
      solicitacao({ id, status: decisao, resolucao, resolvidaEm: '2026-12-16T13:00:00Z' })),
    dadosDoTitular: vi.fn(async () => dados),
    descartar: vi.fn(async ({ simular, anonimizarClientes }) => ({
      simulado: simular, retencaoSessaoDias: 30, sessoesVencidas: 4, clienteSemMovimentoMeses: 60, clientesElegiveis: 2,
      anonimizouClientes: !!anonimizarClientes && !simular, clientesAnonimizados: anonimizarClientes && !simular ? 2 : 0,
    })),
    suporte: vi.fn(async () => ({
      geradoEm: '2026-12-16T12:00:00Z', versaoEsquema: '26', usuariosAtivos: 3, sessoesAtivas: 2, clientes: 10,
      clientesAnonimizados: 1, solicitacoesAbertas: 2, solicitacoesVencidas: 1, auditoriaUltimas24h: { LOGIN: 5 },
      retencaoSessaoDias: 30, clienteSemMovimentoMeses: 60, prazoSolicitacaoDias: 15,
    })),
    buscarClientes: vi.fn(async (q) => (q ? [maria] : [maria])),
    ...extra,
  };
}

const tudo: PermissoesPrivacidade = { atender: true, gerenciar: true, suporte: true };
const preencher = (rotulo: string | RegExp, valor: string) => fireEvent.change(screen.getByLabelText(rotulo), { target: { value: valor } });

describe('Privacidade: permissões', () => {
  it('mostra só as áreas que o perfil pode usar', async () => {
    render(<Privacidade servico={servico()} permissoes={{ atender: true, gerenciar: false, suporte: false }} />);
    expect(screen.getByRole('tab', { name: 'Solicitações do titular' })).toBeTruthy();
    expect(screen.queryByRole('tab', { name: 'Descarte por retenção' })).toBeNull();
    expect(screen.queryByRole('tab', { name: 'Suporte' })).toBeNull();
    await screen.findByText(/Aberta em/);
    expect(screen.queryByRole('button', { name: 'Resolver' })).toBeNull();
  });

  it('sem nenhuma permissão avisa e não chama a API', () => {
    const s = servico();
    render(<Privacidade servico={s} permissoes={{ atender: false, gerenciar: false, suporte: false }} />);
    expect(screen.getByText(/não tem acesso à privacidade/)).toBeTruthy();
    expect(s.solicitacoes).not.toHaveBeenCalled();
  });
});

describe('Privacidade: solicitações', () => {
  it('lista as abertas com o nome do cliente e avisa do prazo vencido', async () => {
    const s = servico({ solicitacoes: vi.fn(async () => [solicitacao(), solicitacao({ id: 's2', prazoAte: passado, tipo: 'CORRECAO' })]) });
    render(<Privacidade servico={s} permissoes={tudo} />);
    const itens = await screen.findAllByText(/Aberta em/);
    expect(itens).toHaveLength(2);
    await waitFor(() => expect(screen.getAllByText(/Maria Silva/).length).toBe(2));
    expect(screen.getAllByText(/Prazo vencido/)).toHaveLength(1);
    expect(s.solicitacoes).toHaveBeenCalledWith('ABERTA');
  });

  it('o filtro troca a situação consultada e "Todas" não envia filtro', async () => {
    const s = servico();
    render(<Privacidade servico={s} permissoes={tudo} />);
    await screen.findByText(/Aberta em/);
    preencher('Situação', '');
    await waitFor(() => expect(s.solicitacoes).toHaveBeenLastCalledWith(undefined));
    preencher('Situação', 'NEGADA');
    await waitFor(() => expect(s.solicitacoes).toHaveBeenLastCalledWith('NEGADA'));
  });

  it('registra a solicitação do cliente escolhido, sem enviar descrição vazia', async () => {
    const s = servico();
    render(<Privacidade servico={s} permissoes={tudo} />);
    await screen.findByText(/Aberta em/);
    fireEvent.click(screen.getByRole('button', { name: 'Registrar solicitação' }));
    const form = screen.getByRole('form', { name: 'Registrar solicitação' });
    fireEvent.click(within(form).getByRole('button', { name: 'Registrar' }));
    expect(await within(form).findByText('Escolha o cliente da solicitação.')).toBeTruthy();
    expect(s.abrirSolicitacao).not.toHaveBeenCalled();

    preencher('Buscar cliente', 'maria');
    fireEvent.click(within(form).getByRole('button', { name: 'Buscar' }));
    fireEvent.click(await within(form).findByRole('button', { name: 'Maria Silva' }));
    preencher('Tipo', 'ANONIMIZACAO');
    fireEvent.click(within(form).getByRole('button', { name: 'Registrar' }));
    await waitFor(() => expect(s.abrirSolicitacao).toHaveBeenCalledWith({ clienteId: 'c1', tipo: 'ANONIMIZACAO' }));
    expect(await screen.findByText('Solicitação registrada.')).toBeTruthy();
    expect(s.solicitacoes).toHaveBeenCalledTimes(2);
  });

  it('mostra o erro da API ao registrar e não fecha a janela', async () => {
    const s = servico({ abrirSolicitacao: vi.fn(async () => { throw new ErroApi(404, 'CLIENTE_NAO_ENCONTRADO', 'Cliente não encontrado nesta loja.'); }) });
    render(<Privacidade servico={s} permissoes={tudo} />);
    await screen.findByText(/Aberta em/);
    fireEvent.click(screen.getByRole('button', { name: 'Registrar solicitação' }));
    const form = screen.getByRole('form', { name: 'Registrar solicitação' });
    preencher('Buscar cliente', 'maria');
    fireEvent.click(within(form).getByRole('button', { name: 'Buscar' }));
    fireEvent.click(await within(form).findByRole('button', { name: 'Maria Silva' }));
    fireEvent.click(within(form).getByRole('button', { name: 'Registrar' }));
    expect(await within(form).findByRole('alert')).toBeTruthy();
    expect(within(form).getByRole('alert').textContent).toMatch(/Cliente não encontrado/);
  });

  it('resolver exige justificativa e envia a decisão', async () => {
    const s = servico();
    render(<Privacidade servico={s} permissoes={tudo} />);
    await screen.findByText(/Aberta em/);
    fireEvent.click(screen.getByRole('button', { name: 'Resolver' }));
    const form = screen.getByRole('form', { name: 'Resolver solicitação' });
    fireEvent.click(within(form).getByRole('button', { name: 'Confirmar' }));
    expect(await within(form).findByText(/Informe a justificativa/)).toBeTruthy();
    expect(s.resolverSolicitacao).not.toHaveBeenCalled();
    preencher('Decisão', 'NEGADA');
    preencher('Justificativa', 'Pedido de outra pessoa');
    fireEvent.click(within(form).getByRole('button', { name: 'Confirmar' }));
    await waitFor(() => expect(s.resolverSolicitacao).toHaveBeenCalledWith('s1', 'NEGADA', 'Pedido de outra pessoa'));
    expect(await screen.findByText('Solicitação negada.')).toBeTruthy();
  });

  it('atender anonimização exige a confirmação de que não tem volta', async () => {
    const s = servico({ solicitacoes: vi.fn(async () => [solicitacao({ tipo: 'ANONIMIZACAO' })]) });
    render(<Privacidade servico={s} permissoes={tudo} />);
    await screen.findByText(/Aberta em/);
    fireEvent.click(screen.getByRole('button', { name: 'Resolver' }));
    const form = screen.getByRole('form', { name: 'Resolver solicitação' });
    preencher('Justificativa', 'Titular pediu');
    fireEvent.click(within(form).getByRole('button', { name: 'Confirmar' }));
    expect((await within(form).findByRole('alert')).textContent).toMatch(/Confirme que a anonimização/);
    expect(s.resolverSolicitacao).not.toHaveBeenCalled();
    fireEvent.click(within(form).getByRole('checkbox'));
    fireEvent.click(within(form).getByRole('button', { name: 'Confirmar' }));
    await waitFor(() => expect(s.resolverSolicitacao).toHaveBeenCalledWith('s1', 'ATENDIDA', 'Titular pediu'));
    expect(await screen.findByText('Solicitação atendida e cadastro anonimizado.')).toBeTruthy();
  });

  it('fiado em aberto: mostra a recusa da API, nada é dado como resolvido e dá para negar', async () => {
    const recusa = new ErroApi(409, 'CLIENTE_COM_FIADO_ABERTO', 'O cliente tem fiado em aberto e não pode ser anonimizado.');
    const s = servico({
      solicitacoes: vi.fn(async () => [solicitacao({ tipo: 'ANONIMIZACAO' })]),
      resolverSolicitacao: vi.fn(async (id, decisao, resolucao) => {
        if (decisao === 'ATENDIDA') throw recusa;
        return solicitacao({ id, status: decisao, resolucao });
      }),
    });
    render(<Privacidade servico={s} permissoes={tudo} />);
    await screen.findByText(/Aberta em/);
    fireEvent.click(screen.getByRole('button', { name: 'Resolver' }));
    const form = screen.getByRole('form', { name: 'Resolver solicitação' });
    preencher('Justificativa', 'Titular pediu');
    fireEvent.click(within(form).getByRole('checkbox'));
    fireEvent.click(within(form).getByRole('button', { name: 'Confirmar' }));
    expect((await within(form).findByRole('alert')).textContent).toMatch(/fiado em aberto/);
    expect(screen.queryByRole('status')).toBeNull();
    preencher('Decisão', 'NEGADA');
    preencher('Justificativa', 'Há saldo de fiado em aberto');
    fireEvent.click(within(form).getByRole('button', { name: 'Confirmar' }));
    expect(await screen.findByText('Solicitação negada.')).toBeTruthy();
  });

  it('dados do titular: só aparece em pedido de acesso, mostra o resumo e baixa o arquivo', async () => {
    const s = servico();
    const criar = vi.fn(() => 'blob:teste');
    const revogar = vi.fn();
    Object.assign(URL, { createObjectURL: criar, revokeObjectURL: revogar });
    const clique = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    render(<Privacidade servico={s} permissoes={tudo} />);
    await screen.findByText(/Aberta em/);
    fireEvent.click(screen.getByRole('button', { name: 'Ver dados do titular' }));
    const janela = await screen.findByRole('dialog', { name: 'Dados do titular' });
    expect(await within(janela).findByText('maria@exemplo.test')).toBeTruthy();
    expect(janela.textContent).toMatch(/2 venda\(s\) · 1 título\(s\) de fiado/);
    expect(s.dadosDoTitular).toHaveBeenCalledWith('c1');
    fireEvent.click(within(janela).getByRole('button', { name: /Baixar arquivo/ }));
    expect(criar).toHaveBeenCalledTimes(1);
    expect(clique).toHaveBeenCalledTimes(1);
    expect(revogar).toHaveBeenCalledWith('blob:teste');
    clique.mockRestore();
  });

  it('pedido de correção não oferece a exportação', async () => {
    const s = servico({ solicitacoes: vi.fn(async () => [solicitacao({ tipo: 'CORRECAO' })]) });
    render(<Privacidade servico={s} permissoes={tudo} />);
    await screen.findByText(/Aberta em/);
    expect(screen.queryByRole('button', { name: 'Ver dados do titular' })).toBeNull();
  });
});

describe('Privacidade: descarte e suporte', () => {
  it('simula sem pedir confirmação e mostra o que seria apagado', async () => {
    const s = servico();
    render(<Privacidade servico={s} permissoes={tudo} />);
    fireEvent.click(screen.getByRole('tab', { name: 'Descarte por retenção' }));
    fireEvent.click(screen.getByRole('button', { name: 'Simular descarte' }));
    const resultado = await screen.findByRole('status');
    expect(resultado.textContent).toMatch(/Simulação \(nada foi apagado\)/);
    expect(resultado.textContent).toMatch(/Sessões vencidas \(retenção de 30 dias\): 4/);
    expect(s.descartar).toHaveBeenCalledWith({ simular: true, anonimizarClientes: false });
  });

  it('executar pede confirmação antes e avisa quando inclui anonimização', async () => {
    const s = servico();
    render(<Privacidade servico={s} permissoes={tudo} />);
    fireEvent.click(screen.getByRole('tab', { name: 'Descarte por retenção' }));
    fireEvent.click(screen.getByRole('checkbox'));
    fireEvent.click(screen.getByRole('button', { name: 'Executar descarte' }));
    const aviso = screen.getByRole('alertdialog', { name: 'Confirmar descarte' });
    expect(aviso.textContent).toMatch(/não pode ser desfeito/);
    expect(s.descartar).not.toHaveBeenCalled();
    fireEvent.click(within(aviso).getByRole('button', { name: 'Confirmar execução' }));
    await waitFor(() => expect(s.descartar).toHaveBeenCalledWith({ simular: false, anonimizarClientes: true }));
    const resultado = await screen.findByRole('status');
    expect(resultado.textContent).toMatch(/Descarte executado/);
    expect(resultado.textContent).toMatch(/Clientes anonimizados: 2/);
  });

  it('cancelar a confirmação não executa nada', async () => {
    const s = servico();
    render(<Privacidade servico={s} permissoes={tudo} />);
    fireEvent.click(screen.getByRole('tab', { name: 'Descarte por retenção' }));
    fireEvent.click(screen.getByRole('button', { name: 'Executar descarte' }));
    fireEvent.click(screen.getByRole('button', { name: 'Cancelar' }));
    expect(screen.queryByRole('alertdialog')).toBeNull();
    expect(s.descartar).not.toHaveBeenCalled();
  });

  it('suporte mostra o diagnóstico sem dados pessoais', async () => {
    render(<Privacidade servico={servico()} permissoes={{ atender: false, gerenciar: false, suporte: true }} />);
    const d = await screen.findByLabelText('Diagnóstico');
    expect(d.textContent).toMatch(/Versão do esquema26/);
    expect(d.textContent).toMatch(/2 aberta\(s\) · 1 vencida\(s\)/);
    expect(d.textContent).toMatch(/LOGIN: 5/);
  });

  it('erro da API no suporte aparece como alerta', async () => {
    const s = servico({ suporte: vi.fn(async () => { throw new ErroApi(403, 'ACESSO_NEGADO', 'Sem permissão.'); }) });
    render(<Privacidade servico={s} permissoes={{ atender: false, gerenciar: false, suporte: true }} />);
    expect((await screen.findByRole('alert')).textContent).toMatch(/Sem permissão/);
  });
});
