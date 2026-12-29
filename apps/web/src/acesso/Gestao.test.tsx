import { ErroApi, type PerfilDaLoja, type UsuarioDaLoja } from '@mercadinho/contracts';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Gestao, type ServicoGestaoAcesso } from './Gestao';

afterEach(cleanup);

const admin = { id: 'pa', nome: 'Administrador', padrao: true, protegido: true, permissoes: ['USUARIO_GERENCIAR', 'PDV_OPERAR'] } as PerfilDaLoja;
const caixa = { id: 'pc', nome: 'Operador de Caixa', padrao: true, protegido: false, permissoes: ['PDV_OPERAR'] } as PerfilDaLoja;
const ana = { id: 'u1', nome: 'Ana', email: 'ana@loja.com', perfilId: 'pc', perfilNome: 'Operador de Caixa', ativo: true } as UsuarioDaLoja;

function montar(extra: Partial<ServicoGestaoAcesso> = {}, podeUsuarios = true, podePerfis = true) {
  const servico: ServicoGestaoAcesso = {
    permissoes: vi.fn(async () => [{ codigo: 'PDV_OPERAR', descricao: 'Operar o PDV' }, { codigo: 'CATALOGO_GERENCIAR', descricao: 'Gerenciar produtos' }]),
    usuarios: vi.fn(async () => [ana]),
    vincular: vi.fn(async (u) => ({ ...ana, id: 'u2', email: u.email })),
    alterarPerfil: vi.fn(async () => ana),
    revogar: vi.fn(async () => undefined),
    perfis: vi.fn(async () => [admin, caixa]),
    criarPerfil: vi.fn(async (p) => ({ ...caixa, id: 'pn', nome: p.nome, permissoes: p.permissoes })),
    atualizarPerfil: vi.fn(async (id, p) => ({ ...caixa, id, nome: p.nome, permissoes: p.permissoes })),
    ...extra,
  };
  render(<Gestao servico={servico} podeUsuarios={podeUsuarios} podePerfis={podePerfis} usuarioAtualId="u0" />);
  return servico;
}
const preencher = (rotulo: RegExp | string, valor: string) => fireEvent.change(screen.getByLabelText(rotulo), { target: { value: valor } });

describe('Gestao de usuários', () => {
  it('lista usuários e altera o perfil pelo seletor', async () => {
    const servico = montar();
    expect(await screen.findByText('ana@loja.com')).toBeTruthy();
    await waitFor(() => expect((screen.getByLabelText('Perfil de ana@loja.com') as HTMLSelectElement).options.length).toBe(2));
    fireEvent.change(screen.getByLabelText('Perfil de ana@loja.com'), { target: { value: 'pa' } });
    await waitFor(() => expect(servico.alterarPerfil).toHaveBeenCalledWith('u1', 'pa'));
  });

  it('cadastra usuário validando e-mail e tamanho da senha antes de chamar a API', async () => {
    const servico = montar();
    await screen.findByText('ana@loja.com');
    fireEvent.click(screen.getByRole('button', { name: '+ Novo usuário' }));
    await waitFor(() => expect((screen.getByLabelText('Perfil') as HTMLSelectElement).disabled).toBe(false));
    fireEvent.submit(screen.getByRole('form', { name: 'Novo usuário' }));
    expect(screen.getByRole('alert').textContent).toMatch(/e-mail/);
    preencher('E-mail', 'bia@loja.com');
    preencher(/Senha inicial/, 'curta');
    fireEvent.submit(screen.getByRole('form', { name: 'Novo usuário' }));
    expect(screen.getByRole('alert').textContent).toMatch(/10 a 72/);
    preencher(/Senha inicial/, 'senha-longa-123');
    fireEvent.submit(screen.getByRole('form', { name: 'Novo usuário' }));
    await waitFor(() => expect(screen.getByRole('status').textContent).toMatch(/bia@loja.com vinculado/));
    expect(servico.vincular).toHaveBeenCalledWith({ email: 'bia@loja.com', senhaInicial: 'senha-longa-123', perfilId: 'pa' });
  });

  it('revoga só depois da confirmação e mostra o erro do último administrador', async () => {
    const revogar = vi.fn().mockRejectedValue(new ErroApi(409, 'ULTIMO_ADMINISTRADOR', 'A loja precisa de ao menos um administrador.'));
    montar({ revogar });
    fireEvent.click(await screen.findByRole('button', { name: 'Revogar acesso de ana@loja.com' }));
    expect(revogar).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: /Confirmar revogação de ana@loja.com/ }));
    await waitFor(() => expect(screen.getByRole('alert').textContent).toMatch(/ao menos um administrador/));
    expect(revogar).toHaveBeenCalledWith('u1');
  });
});

describe('Gestao de perfis', () => {
  it('cria perfil com as permissões marcadas', async () => {
    const servico = montar({}, false, true);
    fireEvent.click(await screen.findByRole('button', { name: 'Novo perfil' }));
    preencher('Nome', 'Fiscal');
    fireEvent.click(await screen.findByLabelText(/CATALOGO_GERENCIAR/));
    fireEvent.submit(screen.getByRole('form', { name: 'Perfil' }));
    await waitFor(() => expect(screen.getByRole('status').textContent).toMatch(/Perfil Fiscal criado/));
    expect(servico.criarPerfil).toHaveBeenCalledWith({ nome: 'Fiscal', permissoes: ['CATALOGO_GERENCIAR'] });
  });

  it('lista os perfis em cartões com a contagem de permissões (singular e plural) e a marca de protegido', async () => {
    montar({}, false, true);
    const lista = await screen.findByRole('list', { name: 'Lista de perfis' });
    const itens = Array.from(lista.querySelectorAll('li')).map((li) => li.textContent);
    expect(itens[0]).toContain('Administrador');
    expect(itens[0]).toContain('2 permissões');
    expect(itens[0]).toContain('Protegido');
    expect(itens[1]).toContain('Operador de Caixa');
    expect(itens[1]).toContain('1 permissão');
    expect(itens[1]).not.toContain('Protegido');
  });

  it('mostra o Administrador protegido, sem permitir salvar', async () => {
    montar({}, false, true);
    fireEvent.click(await screen.findByRole('button', { name: 'Administrador' }));
    expect(screen.getByText(/protegido e não pode ser alterado/)).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Salvar perfil' })).toBeNull();
    expect((screen.getByLabelText('Nome') as HTMLInputElement).disabled).toBe(true);
  });

  it('mostra só a parte permitida ao perfil do operador', async () => {
    montar({}, true, false);
    await screen.findByText('ana@loja.com');
    expect(screen.queryByRole('tab', { name: /Perfis/ })).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: '+ Novo usuário' }));
    expect(screen.getByText(/não consulta perfis/)).toBeTruthy();
  });
});

describe('Gestao: redefinição de senha', () => {
  it('redefine a senha de outro usuário depois de confirmar', async () => {
    const redefinirSenha = vi.fn(async () => {});
    montar({ redefinirSenha });
    fireEvent.click(await screen.findByRole('button', { name: /^Redefinir senha de/ }));
    fireEvent.change(screen.getByLabelText(/^Nova senha/), { target: { value: 'senha-nova-4567' } });
    fireEvent.change(screen.getByLabelText('Confirme a nova senha'), { target: { value: 'senha-nova-4567' } });
    fireEvent.click(screen.getByRole('button', { name: 'Redefinir' }));
    await screen.findByText(/redefinida e sessões encerradas/);
    expect(redefinirSenha).toHaveBeenCalledWith(expect.any(String), 'senha-nova-4567');
  });
});
