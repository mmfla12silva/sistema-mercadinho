import { ErroApi, type RegistroAuditoria } from '@mercadinho/contracts';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Gestao, type ServicoGestaoAcesso } from './Gestao';

afterEach(cleanup);

const reg = (extra: Partial<RegistroAuditoria> = {}): RegistroAuditoria => ({
  id: 'r1', lojaId: 'loja-1', operadorId: 'u1', operadorNome: 'Ana Admin', operadorEmail: 'ana@loja.com', acao: 'PERFIL_ALTERADO',
  alvoTipo: 'PERFIL', alvoId: 'p1', detalhe: 'permissões: +CAIXA_OPERAR', requisicaoId: 'req-1', criadaEm: '2026-12-10T13:00:00Z', ...extra,
});

function montar(auditoria: ServicoGestaoAcesso['auditoria'], opcoes: { podeUsuarios?: boolean; podePerfis?: boolean; podeAuditoria?: boolean } = {}) {
  const servico: ServicoGestaoAcesso = {
    permissoes: vi.fn(async () => [{ codigo: 'PDV_OPERAR', descricao: 'Operar o PDV' }, { codigo: 'AUDITORIA_CONSULTAR', descricao: 'Consultar auditoria' }]),
    usuarios: vi.fn(async () => [{ id: 'u1', nome: 'Ana Admin', email: 'ana@loja.com', perfilId: 'pa', perfilNome: 'Administrador', ativo: true }]),
    vincular: vi.fn(), alterarPerfil: vi.fn(), revogar: vi.fn(),
    perfis: vi.fn(async () => [
      { id: 'pa', nome: 'Administrador', padrao: true, protegido: true, permissoes: ['PDV_OPERAR', 'AUDITORIA_CONSULTAR'] },
      { id: 'pc', nome: 'Caixa', padrao: true, protegido: false, permissoes: ['PDV_OPERAR'] },
    ]),
    criarPerfil: vi.fn(), atualizarPerfil: vi.fn(),
    ...(auditoria ? { auditoria } : {}),
  };
  render(<Gestao servico={servico} podeUsuarios={opcoes.podeUsuarios ?? false} podePerfis={opcoes.podePerfis ?? false} podeAuditoria={opcoes.podeAuditoria ?? true} usuarioAtualId="u0" />);
  return servico;
}

describe('Auditoria na gestão de acesso', () => {
  it('sem AUDITORIA_CONSULTAR a aba não aparece e a API não é chamada', () => {
    const auditoria = vi.fn(async () => []);
    montar(auditoria, { podeUsuarios: true, podeAuditoria: false });
    expect(screen.queryByRole('tab', { name: 'Auditoria' })).toBeNull();
    expect(auditoria).not.toHaveBeenCalled();
  });

  it('lista registros e mostra o detalhe com data, loja, operador e referência', async () => {
    montar(vi.fn(async () => [reg()]));
    expect(await screen.findByText('PERFIL_ALTERADO')).toBeTruthy();
    expect(screen.getByText('Ana Admin')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: /Ver detalhe de PERFIL_ALTERADO/ }));
    const detalhe = screen.getByLabelText('Detalhe do registro');
    expect(detalhe.textContent).toMatch(/loja-1/);
    expect(detalhe.textContent).toMatch(/ana@loja.com/);
    expect(detalhe.textContent).toMatch(/PERFIL p1/);
    expect(detalhe.textContent).toMatch(/req-1/);
    expect(detalhe.textContent).toMatch(/\+CAIXA_OPERAR/);
  });

  // MERC-REV-003: a trilha parava nos 100 mais recentes.
  it('carrega os registros mais antigos sob demanda', async () => {
    const todos = Array.from({ length: 70 }, (_, i) => reg({ id: `r${i}` }));
    montar(vi.fn(async (f) => todos.slice(f?.deslocamento ?? 0, (f?.deslocamento ?? 0) + (f?.limite ?? 50))));
    await screen.findByText('50 registro(s).');
    fireEvent.click(screen.getByRole('button', { name: 'Carregar mais' }));
    await screen.findByText('70 registro(s).');
    expect(screen.queryByRole('button', { name: 'Carregar mais' })).toBeNull();
  });

  it('envia os filtros de período, operador, módulo e ação e informa o estado vazio', async () => {
    const auditoria = vi.fn(async (filtro?: unknown) => (filtro && Object.keys(filtro as object).length > 2 ? [] : [reg()]));
    montar(auditoria, { podeUsuarios: true });
    fireEvent.click(screen.getByRole('tab', { name: 'Auditoria' }));
    await screen.findByText('PERFIL_ALTERADO');
    await waitFor(() => expect((screen.getByLabelText('Operador') as HTMLSelectElement).options.length).toBe(2));
    fireEvent.change(screen.getByLabelText('De'), { target: { value: '2026-12-01' } });
    fireEvent.change(screen.getByLabelText('Até'), { target: { value: '2026-12-10' } });
    fireEvent.change(screen.getByLabelText('Operador'), { target: { value: 'u1' } });
    fireEvent.change(screen.getByLabelText('Módulo'), { target: { value: 'PERFIL' } });
    fireEvent.change(screen.getByLabelText(/Ação/), { target: { value: 'perfil_alterado' } });
    fireEvent.submit(screen.getByRole('form', { name: 'Filtros da auditoria' }));
    await screen.findByText('Nenhum registro para os filtros informados.');
    const filtro = auditoria.mock.calls.at(-1)![0] as Record<string, unknown>;
    expect(filtro).toMatchObject({ operadorId: 'u1', modulo: 'PERFIL', acao: 'PERFIL_ALTERADO', limite: 51, deslocamento: 0 });
    expect(new Date(filtro.ate as string).getTime() - new Date(filtro.de as string).getTime()).toBeGreaterThanOrEqual(9 * 24 * 3600 * 1000);
  });

  it('recusa período invertido sem consultar', async () => {
    const auditoria = vi.fn(async () => [reg()]);
    montar(auditoria);
    await screen.findByText('PERFIL_ALTERADO');
    fireEvent.change(screen.getByLabelText('De'), { target: { value: '2026-12-10' } });
    fireEvent.change(screen.getByLabelText('Até'), { target: { value: '2026-12-01' } });
    fireEvent.submit(screen.getByRole('form', { name: 'Filtros da auditoria' }));
    expect(screen.getByRole('alert').textContent).toMatch(/anterior à inicial/);
    expect(auditoria).toHaveBeenCalledTimes(1);
  });

  it('mostra erro recuperável quando a API recusa (sem permissão) e permite tentar de novo', async () => {
    const auditoria = vi.fn().mockRejectedValueOnce(new ErroApi(403, 'ACESSO_NEGADO', 'Sem permissão para consultar a auditoria.')).mockResolvedValue([reg()]);
    montar(auditoria);
    expect((await screen.findByRole('alert')).textContent).toMatch(/Sem permissão/);
    fireEvent.click(screen.getByRole('button', { name: 'Tentar de novo' }));
    expect(await screen.findByText('PERFIL_ALTERADO')).toBeTruthy();
  });
});

describe('Matriz de permissões', () => {
  it('cruza permissão por módulo e ação com cada perfil, em texto', async () => {
    montar(vi.fn(async () => []), { podePerfis: true });
    fireEvent.click(await screen.findByRole('tab', { name: 'Perfis e permissões' }));
    const matriz = await screen.findByRole('region', { name: 'Matriz de permissões' });
    await waitFor(() => expect(matriz.textContent).toMatch(/Administrador/));
    const linha = Array.from(matriz.querySelectorAll('tr')).find((tr) => tr.textContent?.includes('AUDITORIA_CONSULTAR'))!;
    expect(linha.textContent).toMatch(/Auditoria/);
    expect(linha.textContent).toMatch(/✔ Sim.*— Não/);
  });
});
