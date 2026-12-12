/* Service worker do Sistema Mercadinho (PWA-01).
 * O build troca PRECACHE e VERSAO (ver vite.config.ts). Regras:
 *  - /api/ nunca passa pelo cache: dados da loja ficam só na fila e no catálogo do aparelho, por usuário e loja.
 *  - navegação: rede primeiro; sem rede, usa o aplicativo guardado e, na falta dele, offline.html.
 *  - arquivos do aplicativo (js, css, ícones): guardados na instalação e servidos do cache.
 */
const VERSAO = '__VERSAO__';
const PRECACHE = /*__PRECACHE__*/ [];
const CACHE = `mercadinho-app-${VERSAO}`;

self.addEventListener('install', (evento) => {
  evento.waitUntil(caches.open(CACHE).then((c) => c.addAll(PRECACHE)).then(() => self.skipWaiting()));
});

self.addEventListener('activate', (evento) => {
  evento.waitUntil(
    caches
      .keys()
      .then((nomes) => Promise.all(nomes.filter((n) => n.startsWith('mercadinho-app-') && n !== CACHE).map((n) => caches.delete(n))))
      .then(() => self.clients.claim()),
  );
});

self.addEventListener('fetch', (evento) => {
  const req = evento.request;
  if (req.method !== 'GET') return;
  const url = new URL(req.url);
  if (url.origin !== self.location.origin || url.pathname.includes('/api/')) return;

  if (req.mode === 'navigate') {
    evento.respondWith(
      fetch(req).catch(async () => (await caches.match('./index.html', { cacheName: CACHE })) || (await caches.match('./offline.html', { cacheName: CACHE })) || Response.error()),
    );
    return;
  }

  evento.respondWith(
    caches.match(req, { cacheName: CACHE }).then(
      (guardado) =>
        guardado ||
        fetch(req).then((resposta) => {
          if (resposta.ok) {
            const copia = resposta.clone();
            caches.open(CACHE).then((c) => c.put(req, copia));
          }
          return resposta;
        }),
    ),
  );
});
