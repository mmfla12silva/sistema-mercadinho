import { describe, expect, it, vi } from 'vitest';
import { criarAcoesDoSistema, criarRestricao, modeloDoMenu } from './sistema';

const nada = () => {};
const base = { indisponivel: null, reiniciando: false, desenvolvimento: false, restrito: false, abrirConfiguracao: nada, verLogs: nada, reiniciar: nada, backup: nada };
const sistema = (o: Partial<typeof base> = {}) => modeloDoMenu({ ...base, ...o })[0]!.submenu as { label?: string; enabled?: boolean; role?: string }[];
const item = (itens: ReturnType<typeof sistema>, label: string) => itens.find((i) => i.label === label)!;

describe('menu Sistema', () => {
  it('oferece os atalhos locais no instalador com API embutida', () => {
    for (const label of ['Abrir configurações', 'Ver logs', 'Reiniciar API local', 'Backup e restauração…']) expect(item(sistema(), label).enabled).toBe(true);
  });

  it('com API compartilhada desativa os atalhos e mostra o motivo', () => {
    const itens = sistema({ indisponivel: 'API compartilhada: atalhos locais indisponíveis' });
    expect(item(itens, 'Ver logs').enabled).toBe(false);
    expect(item(itens, 'API compartilhada: atalhos locais indisponíveis').enabled).toBe(false);
  });

  it('não oferece recarregar nem ferramentas de desenvolvedor no app instalado', () => {
    const papeis = (dev: boolean) => JSON.stringify(modeloDoMenu({ ...base, desenvolvimento: dev }));
    expect(papeis(false)).not.toMatch(/reload|toggleDevTools/);
    expect(papeis(true)).toMatch(/toggleDevTools/);
  });
});

function montar(o: { confirma?: boolean; erroAoAbrir?: string; temLog?: boolean; falha?: Error } = {}) {
  const deps = {
    pasta: 'C:\\dados',
    garantirConfiguracao: vi.fn(() => 'C:\\dados\\api-local.json'),
    existe: vi.fn(() => o.temLog ?? true),
    abrir: vi.fn(async () => o.erroAoAbrir ?? ''),
    avisar: vi.fn(async () => {}),
    confirmar: vi.fn(async () => o.confirma ?? true),
    reiniciarApi: vi.fn(async () => {
      if (o.falha) throw o.falha;
      return 'ok' as const;
    }),
    aoMudarEstado: vi.fn(),
  };
  return { deps, acoes: criarAcoesDoSistema(deps) };
}

describe('ações do menu Sistema', () => {
  it('abre a configuração fixa e informa a pasta se o editor falhar', async () => {
    const { deps, acoes } = montar({ erroAoAbrir: 'sem programa associado' });
    await acoes.abrirConfiguracao();
    expect(deps.abrir).toHaveBeenCalledWith('C:\\dados\\api-local.json');
    expect(deps.avisar).toHaveBeenCalledWith(expect.stringContaining('C:\\dados'));
  });

  it('avisa quando ainda não há log, sem tentar abrir', async () => {
    const { deps, acoes } = montar({ temLog: false });
    await acoes.verLogs();
    expect(deps.abrir).not.toHaveBeenCalled();
    expect(deps.avisar).toHaveBeenCalledWith(expect.stringContaining('não há registro'));
  });

  it('cancelar o reinício mantém a API', async () => {
    const { deps, acoes } = montar({ confirma: false });
    await acoes.reiniciar();
    expect(deps.reiniciarApi).not.toHaveBeenCalled();
  });

  it('acionado duas vezes, pergunta e reinicia uma vez só', async () => {
    const { deps, acoes } = montar();
    await Promise.all([acoes.reiniciar(), acoes.reiniciar()]);
    expect(deps.confirmar).toHaveBeenCalledOnce();
    expect(deps.reiniciarApi).toHaveBeenCalledOnce();
  });

  it('falha no reinício mostra o diagnóstico e libera nova tentativa', async () => {
    const { deps, acoes } = montar({ falha: new Error('A API local não ficou pronta.') });
    await acoes.reiniciar();
    expect(deps.avisar).toHaveBeenCalledWith(expect.stringContaining('não ficou pronta'));
    await acoes.reiniciar();
    expect(deps.reiniciarApi).toHaveBeenCalledTimes(2);
  });
});

describe('menu Sistema por perfil', () => {
  it('restrito, só configurações e backup ficam desativados, com o motivo', () => {
    const itens = sistema({ restrito: true });
    expect(item(itens, 'Abrir configurações').enabled).toBe(false);
    expect(item(itens, 'Backup e restauração…').enabled).toBe(false);
    expect(item(itens, 'Ver logs').enabled).toBe(true);
    expect(item(itens, 'Reiniciar API local').enabled).toBe(true);
    expect(item(itens, 'Configurações e backup: entre como Administrador').enabled).toBe(false);
  });

  it('restringe com o sistema no ar, e libera para o Administrador', () => {
    const mudou = vi.fn();
    const r = criarRestricao(mudou);
    expect(r.restrito()).toBe(false); // ainda sem saber se dá para entrar
    r.informarApi(true);
    expect(r.restrito()).toBe(true);
    r.informarPerfil('Gerente');
    expect(r.restrito()).toBe(true);
    r.informarPerfil('Administrador');
    expect(r.restrito()).toBe(false);
    r.informarPerfil(null); // saiu
    expect(r.restrito()).toBe(true);
    expect(mudou).toHaveBeenCalledTimes(3);
  });

  it('com a API fora do ar libera para todos, porque não há como entrar', () => {
    const r = criarRestricao(nada);
    r.informarApi(true);
    r.informarApi(false);
    expect(r.restrito()).toBe(false);
  });

  it('reiniciar a API pelo menu não libera o que é restrito', () => {
    const r = criarRestricao(nada);
    r.informarApi(true);
    r.informarReinicio(true);
    r.informarApi(false);
    expect(r.restrito()).toBe(true);
    r.informarReinicio(false);
    r.informarApi(false); // não voltou: aí sim libera
    expect(r.restrito()).toBe(false);
  });

  it('ignora o que não for nome de perfil', () => {
    const r = criarRestricao(nada);
    r.informarApi(true);
    r.informarPerfil({ nome: 'Administrador' });
    expect(r.restrito()).toBe(true);
  });
});
