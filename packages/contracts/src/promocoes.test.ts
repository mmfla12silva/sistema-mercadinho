import { describe, expect, it } from 'vitest';
import { avaliarPromocoes, brutoDaLinhaCentavos, clientePromocoes, promocaoVigente, type RegraPromocao } from './index';

const INICIO = '2026-12-14T08:00:00.000Z';
const FIM = '2026-12-21T08:00:00.000Z';
const t = (iso: string) => Date.parse(iso);

let seq = 0;
const regra = (
  nome: string,
  tipo: 'PERCENTUAL' | 'PRECO_FIXO',
  valor: number,
  prioridade: number,
  acumulavel = false,
  extra: Partial<RegraPromocao> = {},
): RegraPromocao => ({
  id: `id-${++seq}`,
  nome,
  tipo,
  valor,
  quantidadeMinima: 1,
  prioridade,
  acumulavel,
  inicio: INICIO,
  fim: FIM,
  criadaEm: '2026-12-04T08:00:00.000Z',
  ...extra,
});

const nomes = (r: ReturnType<typeof avaliarPromocoes>) => r.aplicadas.map((a) => a.nome);

// Os casos abaixo espelham PromocaoMotorTest (Java): a API é quem decide, o PDV só mostra o mesmo valor.
describe('avaliarPromocoes (paridade com a API)', () => {
  it('percentual e preço fixo', () => {
    const pct = avaliarPromocoes(1000, 3000, [regra('10%', 'PERCENTUAL', 10, 1)], t(INICIO));
    expect([pct.brutoCentavos, pct.descontoCentavos, pct.totalCentavos]).toEqual([3000, 300, 2700]);
    const fixo = avaliarPromocoes(1000, 3000, [regra('8,50', 'PRECO_FIXO', 8.5, 1)], t(INICIO));
    expect([fixo.descontoCentavos, fixo.totalCentavos]).toEqual([450, 2550]);
  });

  it('preço fixo que não baixa o valor não conta como aplicado', () => {
    const r = avaliarPromocoes(1000, 2000, [regra('igual', 'PRECO_FIXO', 10, 1), regra('maior', 'PRECO_FIXO', 12, 1)], t(INICIO));
    expect(r.aplicadas).toEqual([]);
    expect(r.descontoCentavos).toBe(0);
  });

  it('início inclusivo, fim exclusivo e encerramento antecipado', () => {
    const r = regra('vigência', 'PERCENTUAL', 10, 1);
    expect(avaliarPromocoes(1000, 1000, [r], t(INICIO) - 1).aplicadas).toHaveLength(0);
    expect(avaliarPromocoes(1000, 1000, [r], t(INICIO)).aplicadas).toHaveLength(1);
    expect(avaliarPromocoes(1000, 1000, [r], t(FIM) - 1).aplicadas).toHaveLength(1);
    expect(avaliarPromocoes(1000, 1000, [r], t(FIM)).aplicadas).toHaveLength(0);
    const corte = '2026-12-16T08:00:00.000Z';
    const encerrada = regra('encerrada', 'PERCENTUAL', 10, 1, false, { encerradaEm: corte });
    expect(promocaoVigente(encerrada, t(corte) - 1)).toBe(true);
    expect(promocaoVigente(encerrada, t(corte))).toBe(false);
  });

  it('quantidade mínima da linha', () => {
    const leve3 = regra('leve 3', 'PRECO_FIXO', 8, 1, false, { quantidadeMinima: 3 });
    expect(avaliarPromocoes(1000, 2999, [leve3], t(INICIO)).aplicadas).toHaveLength(0);
    expect(avaliarPromocoes(1000, 3000, [leve3], t(INICIO)).descontoCentavos).toBe(600);
  });

  it('prioridade, empate pelo maior desconto e pela regra mais antiga, sem depender da ordem de chegada', () => {
    const fraca = regra('20% prio 2', 'PERCENTUAL', 20, 2);
    const forte = regra('10% prio 1', 'PERCENTUAL', 10, 1);
    expect(nomes(avaliarPromocoes(1000, 1000, [fraca, forte], t(INICIO)))).toEqual(['10% prio 1']);
    const menor = regra('5%', 'PERCENTUAL', 5, 1);
    const maior = regra('15%', 'PERCENTUAL', 15, 1);
    expect(nomes(avaliarPromocoes(1000, 1000, [menor, maior], t(INICIO)))).toEqual(['15%']);
    const antiga = regra('antiga', 'PERCENTUAL', 10, 1);
    const nova = regra('nova', 'PERCENTUAL', 10, 1, false, { criadaEm: '2026-12-05T08:00:00.000Z' });
    expect(nomes(avaliarPromocoes(1000, 1000, [nova, antiga], t(INICIO)))).toEqual(['antiga']);
    expect(nomes(avaliarPromocoes(1000, 1000, [antiga, nova], t(INICIO)))).toEqual(['antiga']);
  });

  it('acumuláveis somam em sequência sobre o valor já reduzido; não acumulável fica de fora', () => {
    const a = regra('A 10%', 'PERCENTUAL', 10, 1, true);
    const b = regra('B 10%', 'PERCENTUAL', 10, 2, true);
    const r = avaliarPromocoes(1000, 3000, [b, a], t(INICIO));
    expect(r.aplicadas.map((x) => [x.nome, x.ordem, x.descontoCentavos])).toEqual([
      ['A 10%', 1, 300],
      ['B 10%', 2, 270],
    ]);
    expect([r.descontoCentavos, r.totalCentavos]).toEqual([570, 2430]);

    const isolada = regra('isolada', 'PERCENTUAL', 50, 2);
    expect(nomes(avaliarPromocoes(1000, 1000, [regra('acum', 'PERCENTUAL', 10, 1, true), isolada], t(INICIO)))).toEqual(['acum']);
    expect(nomes(avaliarPromocoes(1000, 1000, [regra('acum', 'PERCENTUAL', 10, 2, true), regra('isolada', 'PERCENTUAL', 50, 1)], t(INICIO)))).toEqual(['isolada']);
  });

  it('percentual acumulado com preço fixo', () => {
    const pct = regra('20%', 'PERCENTUAL', 20, 1, true);
    const fixo = regra('fixo 7', 'PRECO_FIXO', 7, 2, true);
    const r = avaliarPromocoes(1000, 3000, [pct, fixo], t(INICIO));
    expect(r.aplicadas.map((x) => x.descontoCentavos)).toEqual([600, 300]);
    expect(r.totalCentavos).toBe(2100);
    expect(nomes(avaliarPromocoes(1000, 3000, [pct, regra('fixo 9', 'PRECO_FIXO', 9, 2, true)], t(INICIO)))).toEqual(['20%']);
  });

  it('arredonda meio para cima em 2 casas', () => {
    const r = avaliarPromocoes(335, 3000, [regra('15%', 'PERCENTUAL', 15, 1)], t(INICIO));
    expect([r.brutoCentavos, r.descontoCentavos]).toEqual([1005, 151]); // 1,5075 -> 1,51
    expect(brutoDaLinhaCentavos(335, 500)).toBe(168); // 1,675 -> 1,68
    const f = avaliarPromocoes(725, 1500, [regra('fixo', 'PRECO_FIXO', 6.99, 1)], t(INICIO));
    expect([f.brutoCentavos, f.descontoCentavos]).toEqual([1088, 39]); // 10,875 -> 10,88; 10,485 -> 10,49
  });

  it('sem regras o valor fica íntegro', () => {
    const r = avaliarPromocoes(1000, 2000, [], t(INICIO));
    expect([r.aplicadas.length, r.descontoCentavos, r.totalCentavos]).toEqual([0, 0, 2000]);
  });
});

describe('clientePromocoes', () => {
  it('usa as rotas da loja, o token e o corpo de cada operação', async () => {
    const chamadas: Array<{ url: string; metodo?: string; corpo?: string; auth?: string }> = [];
    const f = (async (url: string, init?: RequestInit) => {
      chamadas.push({ url, metodo: init?.method, corpo: init?.body as string | undefined, auth: (init?.headers as Record<string, string>)?.Authorization });
      return new Response('[]', { status: 200 });
    }) as unknown as typeof fetch;
    const c = clientePromocoes('loja 1', 'tok', 'http://api', f);
    await c.listar({ situacao: 'VIGENTE', produtoId: 'p1' });
    await c.paraPdv();
    await c.criar({ nome: 'Arroz', tipo: 'PERCENTUAL', valor: 10, inicio: INICIO, fim: FIM, produtoIds: ['p1'] });
    await c.encerrar('x/y', 'Fim da campanha');
    expect(chamadas.map((x) => [x.metodo ?? 'GET', x.url])).toEqual([
      ['GET', 'http://api/api/v1/lojas/loja%201/promocoes?situacao=VIGENTE&produtoId=p1'],
      ['GET', 'http://api/api/v1/lojas/loja%201/promocoes/pdv'],
      ['POST', 'http://api/api/v1/lojas/loja%201/promocoes'],
      ['POST', 'http://api/api/v1/lojas/loja%201/promocoes/x%2Fy/encerramento'],
    ]);
    expect(chamadas.every((x) => x.auth === 'Bearer tok')).toBe(true);
    expect(JSON.parse(chamadas[3]?.corpo ?? '{}')).toEqual({ motivo: 'Fim da campanha' });
  });
});
