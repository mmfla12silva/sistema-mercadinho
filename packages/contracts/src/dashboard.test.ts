import { describe, expect, it, vi } from 'vitest';
import {
  clienteDashboard,
  conferenciasDivergentes,
  ErroApi,
  formatarIndicador,
  frescorDoPainel,
  LIMITE_DESATUALIZADO_MS,
  type DashboardGerencial,
} from './index';

const painel: DashboardGerencial = {
  lojaId: 'loja-1',
  periodo: { de: '2026-12-01', ate: '2026-12-15', fuso: 'America/Sao_Paulo' },
  atualizadoEm: '2026-12-15T12:00:00Z',
  indicadores: [],
  detalhes: { estoqueBaixo: [], vencidos: [], aVencer: [] },
  conferencias: [],
};

describe('clienteDashboard', () => {
  it('consulta a loja e o período com o token da sessão', async () => {
    const f = vi.fn().mockResolvedValue(new Response(JSON.stringify(painel), { status: 200 }));
    const r = await clienteDashboard('loja 1', 'tok', 'http://api', f).consultar('2026-12-01', '2026-12-15');
    expect(r.periodo.fuso).toBe('America/Sao_Paulo');
    expect(f).toHaveBeenCalledWith('http://api/api/v1/lojas/loja%201/dashboard?de=2026-12-01&ate=2026-12-15', { headers: { Authorization: 'Bearer tok' } });
  });
  it('traduz a recusa da API em ErroApi com status e código', async () => {
    const f = vi.fn().mockResolvedValue(new Response(JSON.stringify({ codigo: 'ACESSO_NEGADO', mensagem: 'Você não tem permissão para esta operação.' }), { status: 403 }));
    const falha = await clienteDashboard('l', 't', '', f).consultar('2026-12-01', '2026-12-02').catch((e) => e);
    expect(falha).toBeInstanceOf(ErroApi);
    expect(falha).toMatchObject({ status: 403, codigo: 'ACESSO_NEGADO' });
  });
});

describe('frescorDoPainel', () => {
  const lido = '2026-12-15T12:00:00Z';
  const t = Date.parse(lido);
  it('é atual dentro do limite e desatualizado depois dele', () => {
    expect(frescorDoPainel(lido, t + LIMITE_DESATUALIZADO_MS)).toBe('ATUAL');
    expect(frescorDoPainel(lido, t + LIMITE_DESATUALIZADO_MS + 1)).toBe('DESATUALIZADO');
  });
  it('sem leitura (ou data ilegível) nunca foi atualizado', () => {
    expect(frescorDoPainel(null)).toBe('NUNCA');
    expect(frescorDoPainel('ontem')).toBe('NUNCA');
  });
});

describe('formatarIndicador e conferências', () => {
  it('formata moeda, percentual e quantidade em pt-BR e devolve nulo sem valor', () => {
    expect(formatarIndicador({ valor: 1234.5, unidade: 'MOEDA' })).toMatch(/^R\$\s1\.234,50$/);
    expect(formatarIndicador({ valor: 31.25, unidade: 'PERCENTUAL' })).toBe('31,25%');
    expect(formatarIndicador({ valor: 4, unidade: 'QUANTIDADE' })).toBe('4');
    expect(formatarIndicador({ valor: null, unidade: 'MOEDA' })).toBeNull();
  });
  it('só considera divergente a diferença de meio centavo ou mais', () => {
    const c = (diferenca: number) => ({ codigo: 'X', descricao: 'x', esperado: 0, apurado: 0, diferenca });
    expect(conferenciasDivergentes([c(0), c(0.004), c(-40), c(0.01)]).map((x) => x.diferenca)).toEqual([-40, 0.01]);
  });
});
