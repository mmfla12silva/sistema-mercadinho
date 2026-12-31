/// <reference types="vitest/config" />
import react from '@vitejs/plugin-react';
import { createHash } from 'node:crypto';
import { readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { join, relative } from 'node:path';
import { defineConfig, type Plugin } from 'vite';

function listar(dir: string): string[] {
  return readdirSync(dir, { withFileTypes: true }).flatMap((e) => (e.isDirectory() ? listar(join(dir, e.name)) : [join(dir, e.name)]));
}

/**
 * Preenche o service worker no build: a lista de arquivos do aplicativo (guardados na instalação, para o
 * aplicativo abrir sem rede) e uma versão derivada do conteúdo, que renova o cache a cada publicação.
 */
function serviceWorker(): Plugin {
  return {
    name: 'mercadinho-service-worker',
    apply: 'build',
    writeBundle(opcoes) {
      const dir = opcoes.dir ?? 'dist';
      // Protótipos de layout ficam em public/ só para abrir no servidor de desenvolvimento: nunca são publicados,
      // nem entram no instalador ou no cache offline.
      rmSync(join(dir, 'prototipos'), { recursive: true, force: true });
      const arquivos = listar(dir)
        .map((f) => relative(dir, f).split('\\').join('/'))
        .filter((f) => f !== 'sw.js' && !f.endsWith('.map'))
        .sort();
      const hash = createHash('sha256');
      for (const f of arquivos) hash.update(f).update(readFileSync(join(dir, f)));
      const caminho = join(dir, 'sw.js');
      const sw = readFileSync(caminho, 'utf8')
        .replace('__VERSAO__', hash.digest('hex').slice(0, 12))
        .replace('/*__PRECACHE__*/ []', JSON.stringify(arquivos));
      writeFileSync(caminho, sw);
    },
  };
}

// base './' permite empacotar a mesma interface no Electron (file://).
export default defineConfig({
  base: './',
  plugins: [react(), serviceWorker()],
  server: {
    port: 5173,
    proxy: { '/api': process.env.VITE_API_PROXY ?? 'http://localhost:8080' },
  },
  // O CI divide a CPU entre os jobs: testes de interface assíncronos passam de 5 s (padrão) sem ser defeito.
  test: { environment: 'jsdom', globals: false, testTimeout: 20_000, setupFiles: ['./src/testes/limparSessao.ts'] },
});
