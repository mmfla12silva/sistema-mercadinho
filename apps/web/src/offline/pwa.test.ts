import { existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';

const raiz = join(__dirname, '..', '..');
const ler = (f: string) => readFileSync(join(raiz, f), 'utf8');

describe('arquivos da PWA', () => {
  const manifesto = JSON.parse(ler('public/manifest.webmanifest')) as {
    name: string; short_name: string; start_url: string; scope: string; display: string; lang: string;
    icons: { src: string; sizes: string; type: string; purpose: string }[];
  };

  it('manifesto atende aos requisitos de instalação', () => {
    expect(manifesto).toMatchObject({ display: 'standalone', lang: 'pt-BR', start_url: './', scope: './' });
    expect(manifesto.name).toBeTruthy();
    expect(manifesto.short_name.length).toBeLessThanOrEqual(12);
    const tamanhos = manifesto.icons.map((i) => i.sizes);
    expect(tamanhos).toContain('192x192');
    expect(tamanhos).toContain('512x512');
    expect(manifesto.icons.some((i) => i.purpose === 'maskable')).toBe(true);
  });

  it('cada ícone existe, é PNG e tem o tamanho declarado', () => {
    for (const icone of manifesto.icons) {
      const arquivo = join(raiz, 'public', icone.src);
      expect(existsSync(arquivo), icone.src).toBe(true);
      const png = readFileSync(arquivo);
      expect(png.subarray(1, 4).toString()).toBe('PNG');
      const [l, a] = icone.sizes.split('x').map(Number);
      expect([png.readUInt32BE(16), png.readUInt32BE(20)]).toEqual([l, a]);
    }
  });

  it('index.html referencia o manifesto e a cor do tema', () => {
    const html = ler('index.html');
    expect(html).toContain('rel="manifest" href="./manifest.webmanifest"');
    expect(html).toContain('name="theme-color"');
    expect(html).toContain('viewport-fit=cover');
  });

  it('service worker guarda o aplicativo, nunca a API, e tem tela offline', () => {
    const sw = ler('public/sw.js');
    expect(sw).toContain("url.pathname.includes('/api/')");
    expect(sw).toContain('/*__PRECACHE__*/ []');
    expect(sw).toContain("req.method !== 'GET'");
    expect(sw).toContain('offline.html');
    expect(ler('public/offline.html')).toContain('Sem conexão');
  });
});
