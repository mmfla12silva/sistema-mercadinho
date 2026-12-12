import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { runInNewContext } from 'node:vm';
import { describe, expect, it } from 'vitest';

type Ouvinte = (e: { request?: unknown; waitUntil?: (p: Promise<unknown>) => void; respondWith?: (p: unknown) => void }) => void;

/** Executa o sw.js real num contexto isolado com cache, rede e clientes simulados. */
function carregarSw(opcoes: { rede: boolean; precache?: string[] }) {
  const lojas = new Map<string, Map<string, string>>();
  const ouvintes: Record<string, Ouvinte> = {};
  const chamadasRede: string[] = [];
  const abs = (u: string) => new URL(u, 'https://loja.test/').href;
  const caches = {
    open: async (nome: string) => {
      const loja = lojas.get(nome) ?? new Map<string, string>();
      lojas.set(nome, loja);
      return {
        addAll: async (urls: string[]) => urls.forEach((u) => loja.set(abs(u), `arquivo:${u}`)),
        put: async (req: { url: string }, resp: { corpo: string }) => void loja.set(req.url, resp.corpo),
      };
    },
    match: async (req: string | { url: string }, o?: { cacheName?: string }) => {
      const url = abs(typeof req === 'string' ? req : req.url);
      const corpo = lojas.get(o?.cacheName ?? '')?.get(url);
      return corpo === undefined ? undefined : { corpo, ok: true };
    },
    keys: async () => [...lojas.keys()],
    delete: async (n: string) => lojas.delete(n),
  };
  const Response = { error: () => ({ corpo: 'erro-de-rede', ok: false }) };
  const contexto = {
    self: {
      location: new URL('https://loja.test/sw.js'),
      addEventListener: (tipo: string, fn: Ouvinte) => (ouvintes[tipo] = fn),
      skipWaiting: async () => undefined,
      clients: { claim: async () => undefined },
    },
    caches,
    Response,
    URL,
    fetch: async (req: { url: string }) => {
      chamadasRede.push(req.url);
      if (!opcoes.rede) throw new TypeError('Failed to fetch');
      return { ok: true, corpo: `rede:${req.url}`, clone() { return this; } };
    },
  };
  const fonte = readFileSync(join(__dirname, '..', '..', 'public', 'sw.js'), 'utf8')
    .replace('__VERSAO__', 'teste')
    .replace('/*__PRECACHE__*/ []', JSON.stringify(opcoes.precache ?? ['index.html', 'offline.html', 'assets/app.js']));
  runInNewContext(fonte, contexto);

  const instalar = async () => {
    let pronto: Promise<unknown> = Promise.resolve();
    ouvintes.install?.({ waitUntil: (p) => (pronto = p) });
    await pronto;
  };
  const ativar = async () => {
    let pronto: Promise<unknown> = Promise.resolve();
    ouvintes.activate?.({ waitUntil: (p) => (pronto = p) });
    await pronto;
  };
  const pedir = async (url: string, extra: { method?: string; mode?: string } = {}) => {
    let resposta: unknown;
    let tratou = false;
    ouvintes.fetch?.({
      request: { url: abs(url), method: extra.method ?? 'GET', mode: extra.mode ?? 'cors' },
      respondWith: (p) => {
        tratou = true;
        resposta = p;
      },
    });
    return { tratou, resposta: tratou ? await resposta : undefined };
  };
  return { instalar, ativar, pedir, lojas, chamadasRede };
}

describe('service worker (sw.js)', () => {
  it('guarda o aplicativo na instalação', async () => {
    const sw = carregarSw({ rede: true });
    await sw.instalar();
    expect([...(sw.lojas.get('mercadinho-app-teste')?.keys() ?? [])].map((u) => new URL(u).pathname)).toEqual(['/index.html', '/offline.html', '/assets/app.js']);
  });

  it('sem rede, abre o aplicativo guardado ao navegar', async () => {
    const sw = carregarSw({ rede: false });
    await sw.instalar();
    const r = await sw.pedir('/', { mode: 'navigate' });
    expect(r.resposta).toMatchObject({ corpo: 'arquivo:index.html' });
  });

  it('sem rede e sem aplicativo guardado, mostra a tela offline', async () => {
    const sw = carregarSw({ rede: false, precache: ['offline.html'] });
    await sw.instalar();
    const r = await sw.pedir('/', { mode: 'navigate' });
    expect(r.resposta).toMatchObject({ corpo: 'arquivo:offline.html' });
  });

  it('com rede, a navegação vem do servidor (versão nova)', async () => {
    const sw = carregarSw({ rede: true });
    await sw.instalar();
    const r = await sw.pedir('/', { mode: 'navigate' });
    expect(r.resposta).toMatchObject({ corpo: 'rede:https://loja.test/' });
  });

  it('arquivos guardados saem do cache, sem usar a rede', async () => {
    const sw = carregarSw({ rede: false });
    await sw.instalar();
    const r = await sw.pedir('/assets/app.js');
    expect(r.resposta).toMatchObject({ corpo: 'arquivo:assets/app.js' });
    expect(sw.chamadasRede).toEqual([]);
  });

  it('nunca intercepta a API nem métodos que alteram dados', async () => {
    const sw = carregarSw({ rede: true });
    await sw.instalar();
    expect((await sw.pedir('/api/v1/lojas/1/produtos')).tratou).toBe(false);
    expect((await sw.pedir('/assets/app.js', { method: 'POST' })).tratou).toBe(false);
    expect((await sw.pedir('https://outro.test/x.js')).tratou).toBe(false);
  });

  it('ao ativar, apaga caches de versões antigas', async () => {
    const sw = carregarSw({ rede: true });
    await sw.instalar();
    sw.lojas.set('mercadinho-app-antigo', new Map());
    sw.lojas.set('outro-app', new Map());
    await sw.ativar();
    expect([...sw.lojas.keys()].sort()).toEqual(['mercadinho-app-teste', 'outro-app']);
  });
});
