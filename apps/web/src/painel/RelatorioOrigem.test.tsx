// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { ErroApi } from '@mercadinho/contracts';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { RelatorioOrigem } from './RelatorioOrigem';
import type { FontesOrigem } from './origem';

afterEach(cleanup);

const vendas = {
  periodo: { de: '2026-12-01', ate: '2026-12-15', fuso: 'America/Sao_Paulo' },
  totais: { quantidadeVendas: 3, bruto: 170, descontos: 2, vendido: 168, quantidadeDevolucoes: 2, devolvido: 90, liquido: 78 },
  porMeio: [{ meio: 'DINHEIRO', recebido: 40, restituido: 10, liquido: 30 }],
  porDia: [{ dia: '2026-12-15', quantidadeVendas: 3, vendido: 168, devolvido: 90, liquido: 78 }],
  conferencia: { diferencaMeios: 0, diferencaRestituicoes: 0 },
};
const fontes = (extra: Partial<FontesOrigem> = {}): FontesOrigem => ({
  vendas: vi.fn().mockResolvedValue(vendas),
  fechamentos: vi.fn(),
  apuracao: vi.fn(),
  alertasEstoque: vi.fn().mockResolvedValue({ dataBase: '2026-12-15', diasAlerta: 7, vencidos: [], aVencer: [], abaixoDoMinimo: [] }),
  fluxoPagar: vi.fn(),
  faixasReceber: vi.fn(),
  ...extra,
});

describe('RelatorioOrigem', () => {
  it('abre o relatório de vendas com o período do painel e os mesmos totais', async () => {
    const f = fontes();
    render(<RelatorioOrigem origem="VENDAS" de="2026-12-01" ate="2026-12-15" fontes={f} online aoVoltar={() => undefined} />);
    expect((await screen.findAllByText(/R\$\s78,00/)).length).toBeGreaterThan(0);
    expect(f.vendas).toHaveBeenCalledWith('2026-12-01', '2026-12-15');
    expect(screen.getByText(/01\/12\/2026 a 15\/12\/2026/)).toBeTruthy();
    expect(screen.getByRole('table', { name: 'Por meio de pagamento' })).toBeTruthy();
  });

  it('alinha à direita as colunas de valores e deixa datas e textos à esquerda', async () => {
    render(<RelatorioOrigem origem="VENDAS" de="2026-12-01" ate="2026-12-15" fontes={fontes()} online aoVoltar={() => undefined} />);
    const dia = await screen.findByRole('table', { name: 'Por dia' });
    const cabecalhos = Array.from(dia.querySelectorAll('thead th')).map((th) => [th.textContent, th.classList.contains('num')]);
    expect(cabecalhos).toEqual([['Dia', false], ['Vendas', true], ['Vendido', true], ['Devolvido', true], ['Líquido', true]]);
    const celulas = Array.from(dia.querySelectorAll('tbody td')).map((td) => td.classList.contains('num'));
    expect(celulas).toEqual([false, true, true, true, true]);
    const meio = screen.getByRole('table', { name: 'Por meio de pagamento' });
    expect(meio.querySelector('thead th')!.classList.contains('num')).toBe(false);
  });

  it('avisa quando o relatório é a posição de hoje e não filtra pelo período', async () => {
    render(<RelatorioOrigem origem="ALERTAS_ESTOQUE" de="2026-12-01" ate="2026-12-15" fontes={fontes()} online aoVoltar={() => undefined} />);
    expect((await screen.findByRole('note')).textContent).toContain('posição de hoje');
    expect(screen.getByText('Nenhum produto abaixo do mínimo.')).toBeTruthy();
  });

  it('mostra o erro da API com nova tentativa e volta ao painel pelo botão', async () => {
    const aoVoltar = vi.fn();
    const vendasFalha = vi.fn().mockRejectedValueOnce(new ErroApi(500, 'ERRO', 'Falha interna')).mockResolvedValue(vendas);
    render(<RelatorioOrigem origem="VENDAS" de="2026-12-01" ate="2026-12-15" fontes={fontes({ vendas: vendasFalha })} online aoVoltar={aoVoltar} />);
    expect((await screen.findByRole('alert')).textContent).toContain('Falha interna');
    fireEvent.click(screen.getByRole('button', { name: 'Tentar novamente' }));
    expect((await screen.findAllByText(/R\$\s78,00/)).length).toBeGreaterThan(0);
    fireEvent.click(screen.getByRole('button', { name: /Voltar ao painel/ }));
    expect(aoVoltar).toHaveBeenCalled();
  });

  it('sem conexão não consulta', async () => {
    const f = fontes();
    render(<RelatorioOrigem origem="VENDAS" de="2026-12-01" ate="2026-12-15" fontes={f} online={false} aoVoltar={() => undefined} />);
    expect((await screen.findByRole('alert')).textContent).toContain('Sem conexão');
    expect(f.vendas).not.toHaveBeenCalled();
  });
});
