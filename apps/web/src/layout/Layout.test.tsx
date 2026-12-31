import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { resumoStatus, Shell } from './Layout';

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const itens = [
  { id: 'pdv', rotulo: 'PDV', icone: '🛒' },
  { id: 'contagem', rotulo: 'Contagem', icone: '📦', contagem: 2 },
];

function montar(extra: Partial<Parameters<typeof Shell>[0]> = {}) {
  const aoSelecionar = vi.fn();
  render(
    <Shell canal="web" loja="Loja Piloto" operador="Ana Operadora" perfil="Operador" itens={itens} ativo="pdv" aoSelecionar={aoSelecionar}
      status={{ online: true, pendencias: 0, comProblema: 0 }} aoTrocar={vi.fn()} aoSair={vi.fn()} {...extra}>
      <main>conteúdo</main>
    </Shell>,
  );
  return aoSelecionar;
}

describe('Shell', () => {
  it('tem cabeçalho, uma só navegação, conteúdo e rodapé de status', () => {
    montar();
    expect(screen.getAllByRole('navigation', { name: 'Áreas' })).toHaveLength(1);
    expect(screen.getByRole('banner')).toBeTruthy();
    expect(screen.getByRole('contentinfo', { name: /Status de conexão/ })).toBeTruthy();
    expect(screen.getByText('Ana Operadora')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'PDV' }).getAttribute('aria-current')).toBe('page');
    expect(screen.getByRole('button', { name: /Contagem \(2\)/ })).toBeTruthy();
  });

  it('leva a área ativa para a vista na faixa de navegação (celular)', () => {
    const rolar = vi.fn();
    HTMLElement.prototype.scrollIntoView = rolar;
    const { rerender } = render(
      <Shell canal="web" loja="L" operador="A" perfil="P" itens={itens} ativo="pdv" aoSelecionar={vi.fn()}
        status={{ online: true, pendencias: 0, comProblema: 0 }} aoTrocar={vi.fn()} aoSair={vi.fn()}>
        <main>x</main>
      </Shell>,
    );
    expect(rolar).toHaveBeenCalledTimes(1);
    rerender(
      <Shell canal="web" loja="L" operador="A" perfil="P" itens={itens} ativo="contagem" aoSelecionar={vi.fn()}
        status={{ online: true, pendencias: 0, comProblema: 0 }} aoTrocar={vi.fn()} aoSair={vi.fn()}>
        <main>x</main>
      </Shell>,
    );
    expect(rolar).toHaveBeenCalledTimes(2);
    expect(rolar).toHaveBeenLastCalledWith({ inline: 'center', block: 'nearest' });
    expect(screen.getByRole('button', { name: /Contagem/ }).getAttribute('aria-pressed')).toBe('true');
    delete (HTMLElement.prototype as { scrollIntoView?: unknown }).scrollIntoView;
  });

  it('navega por botões e oferece atalho para o conteúdo', () => {
    const sel = montar();
    fireEvent.click(screen.getByRole('button', { name: /Contagem/ }));
    expect(sel).toHaveBeenCalledWith('contagem');
    expect(screen.getByRole('link', { name: 'Ir para o conteúdo' }).getAttribute('href')).toBe('#conteudo');
  });

  it('o menu lateral recolhe e expande, e a escolha é lembrada', () => {
    const dados = new Map<string, string>();
    vi.stubGlobal('localStorage', { getItem: (k: string) => dados.get(k) ?? null, setItem: (k: string, v: string) => void dados.set(k, v) });
    montar();
    const raiz = document.querySelector('.shell')!;
    expect(raiz.getAttribute('data-menu')).toBe('aberto');
    fireEvent.click(screen.getByRole('button', { name: 'Recolher menu' }));
    expect(raiz.getAttribute('data-menu')).toBe('recolhido');
    expect(screen.getByRole('button', { name: 'Expandir menu' }).getAttribute('aria-expanded')).toBe('false');
    expect(dados.get('mercadinho.menu-recolhido')).toBe('1');
  });

  it('no Desktop o cabeçalho mostra operador, terminal e turno', () => {
    montar({ canal: 'desktop', terminal: 'CAIXA-01', turno: 'aberto às 08:00' });
    expect(screen.getByRole('banner').textContent).toMatch(/Terminal: CAIXA-01 · Turno: aberto às 08:00/);
    cleanup();
    montar({ canal: 'desktop' });
    expect(screen.getByRole('banner').textContent).toMatch(/Turno: sem turno aberto/);
  });
});

describe('resumoStatus', () => {
  it('usa palavra e ícone para conexão e sincronização, nunca só cor', () => {
    expect(resumoStatus({ online: true, pendencias: 0, comProblema: 0 })).toMatchObject({ conexao: '✔ Conectado', sincronizacao: '✔ Tudo sincronizado', estado: 'sucesso' });
    expect(resumoStatus({ online: false, pendencias: 0, comProblema: 0 })).toMatchObject({ conexao: expect.stringContaining('Sem conexão'), sincronizacao: expect.stringContaining('Sincroniza ao reconectar'), estado: 'offline' });
    expect(resumoStatus({ online: false, pendencias: 3, comProblema: 0 })).toMatchObject({ sincronizacao: '⚠ 3 pendência(s) aguardando envio', estado: 'alerta' });
    expect(resumoStatus({ online: true, pendencias: 1, comProblema: 2 })).toMatchObject({ sincronizacao: expect.stringContaining('2 pendência(s) com problema'), estado: 'erro' });
    expect(resumoStatus({ online: true, pendencias: 0, comProblema: 0, sincronizando: true })).toMatchObject({ estado: 'sincronizando', sincronizacao: expect.stringContaining('Sincronizando') });
  });
});

const muitas = [
  { id: 'pdv', rotulo: 'PDV', icone: 'a' },
  { id: 'devolucao', rotulo: 'Devolução', icone: 'b' },
  { id: 'contingencia', rotulo: 'Contingência', icone: 'c' },
  { id: 'recebimento', rotulo: 'Recebimento', icone: 'd' },
  { id: 'contagem', rotulo: 'Contagem', icone: 'e' },
  { id: 'produtos', rotulo: 'Produtos', icone: 'f', contagem: 3 },
];
const botao = (nome: RegExp | string) => screen.getByRole('button', { name: nome });
const fixos = () => [...document.querySelectorAll('nav button[data-principal]')].map((b) => b.querySelector('.shell__rotulo')!.textContent);

describe('menu no celular', () => {
  it('fixa quatro áreas, na ordem do menu, e guarda as demais em "Mais"', () => {
    montar({ itens: muitas });
    expect(fixos()).toEqual(['PDV', 'Contingência', 'Recebimento', 'Contagem']);
    expect(botao(/^Mais/).getAttribute('aria-expanded')).toBe('false');
    expect(botao(/^Mais/).textContent).toContain('(3)'); // pendências escondidas continuam à vista
  });

  it('sem sobra não há "Mais"', () => {
    montar({ itens: muitas.slice(0, 5) });
    expect(screen.queryByRole('button', { name: /^Mais/ })).toBeNull();
  });

  it('abre, leva o foco à área atual, e fecha ao escolher, com Esc ou clicando fora', () => {
    const escolher = montar({ itens: muitas });
    const nav = screen.getByRole('navigation', { name: 'Áreas' });
    const aberto = () => nav.getAttribute('data-mais') === 'aberto';

    fireEvent.click(botao(/^Mais/));
    expect(aberto()).toBe(true);
    expect(document.activeElement).toBe(botao('PDV'));

    fireEvent.click(botao(/Produtos/));
    expect(escolher).toHaveBeenCalledWith('produtos');
    expect(aberto()).toBe(false);
    expect(document.activeElement).toBe(botao(/^Mais/));

    fireEvent.click(botao(/^Mais/));
    fireEvent.keyDown(document.activeElement!, { key: 'Escape' });
    expect(aberto()).toBe(false);
    expect(document.activeElement).toBe(botao(/^Mais/));

    fireEvent.click(botao(/^Mais/));
    fireEvent.pointerDown(screen.getByText('conteúdo'));
    expect(aberto()).toBe(false);
  });

  it('marca "Mais" quando a área atual está guardada', () => {
    montar({ itens: muitas, ativo: 'produtos' });
    expect(botao(/^Mais/).hasAttribute('data-atual')).toBe(true);
  });
});
