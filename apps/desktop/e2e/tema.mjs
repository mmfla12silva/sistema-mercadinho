/**
 * Ensaio ponta a ponta do Desktop para layout e tema (UX-02): abre o Electron de verdade contra uma API simulada e confere
 * cabeçalho do operador/terminal/turno, cabeçalho, menu e rodapé fixos sem cobrir o conteúdo, tema da loja vindo da API,
 * gravação do tema, cópia local usada com a API fora do ar, retorno ao padrão sem cópia e movimento reduzido.
 *
 * Uso: node e2e/tema.mjs [caminho do "Sistema Mercadinho.exe" empacotado ou instalado]
 * Sem argumento, roda o Electron do repositório (precisa de `npm run build` no Web e no Desktop).
 * A API simulada guarda só dados sintéticos; nada é enviado para fora da máquina.
 */
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const aqui = path.dirname(fileURLToPath(import.meta.url));
const appDir = path.resolve(aqui, '..');
const raiz = path.resolve(appDir, '..', '..');
const PORTA_API = 8097;
const PORTA_DEBUG = 9335;
const empacotado = process.argv[2];
const electron = empacotado ?? path.join(raiz, 'node_modules', 'electron', 'dist', 'electron.exe');
const userData = fs.mkdtempSync(path.join(os.tmpdir(), 'merc-e2e-tema-'));
const TOKEN = 'tok_ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789abc';
const AZUL = '#1D4ED8';
const VERDE_PETROLEO = '#0F766E';
const sessaoApi = {
  usuario: { id: 'u1', nome: 'Ana Gerente', email: 'ana@loja.test' },
  loja: { id: 'l1', nome: 'Loja Piloto' },
  perfil: { id: 'p1', nome: 'Gerente' },
  permissoes: ['CONTAGEM_REGISTRAR', 'LOJA_CONFIGURAR'],
};
let tema = { versao: 3, corPrimaria: AZUL, personalizado: true, atualizadoEm: '2026-12-10T12:00:00Z' };
let apiForaDoAr = false;
const putsTema = [];
const PNG_B64 = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGP4z8DwHwAFAAH/q842iQAAAABJRU5ErkJggg==';
let logo = { versao: 0, tipo: null, dados: null, personalizado: false, atualizadoEm: null };
const mudancasLogo = [];

const api = http.createServer((req, res) => {
  let corpo = '';
  req.on('data', (c) => (corpo += c));
  req.on('end', () => {
    if (apiForaDoAr) return req.socket.destroy();
    const json = (st, o) => {
      res.writeHead(st, { 'content-type': 'application/json' });
      res.end(JSON.stringify(o));
    };
    if (req.url === '/api/v1/saude') return json(200, { status: 'UP', banco: 'UP' });
    if (req.url === '/api/v1/auth/login') return json(200, { token: TOKEN, expiraEm: '2031-01-01T00:00:00Z', sessao: sessaoApi });
    if (req.url === '/api/v1/auth/sessao') return req.headers.authorization === `Bearer ${TOKEN}` ? json(200, sessaoApi) : json(401, { codigo: 'NAO_AUTENTICADO', mensagem: 'x' });
    if (req.url === '/api/v1/lojas/l1/tema' && req.method === 'GET') return json(200, tema);
    if (req.url === '/api/v1/lojas/l1/tema' && req.method === 'PUT') {
      const d = JSON.parse(corpo || '{}');
      putsTema.push(d);
      if (d.versao !== tema.versao) return json(409, { codigo: 'VERSAO_DESATUALIZADA', mensagem: 'Tema alterado por outra pessoa.' });
      tema = { versao: tema.versao + 1, corPrimaria: d.corPrimaria, personalizado: d.corPrimaria !== VERDE_PETROLEO, atualizadoEm: new Date().toISOString() };
      return json(200, tema);
    }
    if (req.url === '/api/v1/lojas/l1/logo' && req.method === 'GET') return json(200, logo);
    if (req.url === '/api/v1/lojas/l1/logo' && req.method === 'PUT') {
      const d = JSON.parse(corpo || '{}');
      mudancasLogo.push(['PUT', d.versao, d.tipo]);
      if (d.versao !== logo.versao) return json(409, { codigo: 'VERSAO_DESATUALIZADA', mensagem: 'Logotipo alterado por outra pessoa.' });
      logo = { versao: logo.versao + 1, tipo: d.tipo, dados: d.dados, personalizado: true, atualizadoEm: new Date().toISOString() };
      return json(200, logo);
    }
    if (req.url.startsWith('/api/v1/lojas/l1/logo?') && req.method === 'DELETE') {
      const v = Number(new URL(req.url, 'http://x').searchParams.get('versao'));
      mudancasLogo.push(['DELETE', v]);
      if (v !== logo.versao) return json(409, { codigo: 'VERSAO_DESATUALIZADA', mensagem: 'Logotipo alterado por outra pessoa.' });
      logo = { versao: logo.versao + 1, tipo: null, dados: null, personalizado: false, atualizadoEm: new Date().toISOString() };
      return json(200, logo);
    }
    json(404, {});
  });
});
await new Promise((r) => api.listen(PORTA_API, r));

const espera = (ms) => new Promise((r) => setTimeout(r, ms));
let proc;
async function iniciar() {
  proc = spawn(electron, [...(empacotado ? [] : ['.']), `--remote-debugging-port=${PORTA_DEBUG}`, `--user-data-dir=${userData}`], {
    cwd: appDir,
    env: { ...process.env, MERCADINHO_API_URL: `http://localhost:${PORTA_API}` },
    stdio: 'ignore',
  });
  for (let i = 0; i < 60; i++) {
    try {
      const alvos = await (await fetch(`http://localhost:${PORTA_DEBUG}/json`)).json();
      const pag = alvos.find((a) => a.type === 'page' && a.url.startsWith('mercadinho-app://'));
      if (pag) return conectar(pag.webSocketDebuggerUrl);
    } catch {
      /* ainda subindo */
    }
    await espera(500);
  }
  throw new Error('Electron não subiu');
}
function conectar(url) {
  return new Promise((resolve) => {
    const ws = new WebSocket(url);
    let id = 0;
    const pend = new Map();
    ws.onmessage = (m) => {
      const d = JSON.parse(m.data);
      if (d.id && pend.has(d.id)) {
        pend.get(d.id)(d);
        pend.delete(d.id);
      }
    };
    const cdp = (method, params) =>
      new Promise((r) => {
        const i = ++id;
        pend.set(i, r);
        ws.send(JSON.stringify({ id: i, method, params }));
      });
    const ev = (expr) => cdp('Runtime.evaluate', { expression: expr, awaitPromise: true, returnByValue: true }).then((d) => (d.result?.result ? d.result.result.value : d.result));
    ws.onopen = () => resolve({ ev, cdp, ws });
  });
}
async function ate(ev, expr, rotulo, t = 15000) {
  const ini = Date.now();
  while (Date.now() - ini < t) {
    if (await ev(expr)) return true;
    await espera(300);
  }
  throw new Error('Timeout: ' + rotulo);
}
async function parar() {
  try {
    const v = await (await fetch(`http://localhost:${PORTA_DEBUG}/json/version`)).json();
    await new Promise((r) => {
      const w = new WebSocket(v.webSocketDebuggerUrl);
      w.onopen = () => w.send(JSON.stringify({ id: 1, method: 'Browser.close' }));
      w.onclose = r;
      w.onerror = r;
      setTimeout(r, 5000);
    });
  } catch {
    /* já fechado */
  }
  await espera(2000);
  spawn('taskkill', ['/PID', String(proc.pid), '/T', '/F'], { stdio: 'ignore' });
  await espera(1000);
}
const ok = (c, m) => {
  console.log(`${c ? 'OK  ' : 'FALHA'} ${m}`);
  if (!c) process.exitCode = 1;
};
const preencher = (seletor, valor) =>
  `(()=>{const i=document.querySelector(${JSON.stringify(seletor)});Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(i,${JSON.stringify(valor)});i.dispatchEvent(new Event('input',{bubbles:true}));})()`;
const clicar = (texto) =>
  `(()=>{const b=[...document.querySelectorAll('button')].find(b=>b.textContent.trim().endsWith(${JSON.stringify(texto)})&&!b.disabled);if(!b)return false;b.click();return true})()`;
// O armazenamento local do aplicativo é o IndexedDB "mercadinho-offline" (repositório "kv").
const idb = (operacao, chave) =>
  `new Promise((res,rej)=>{const o=indexedDB.open('mercadinho-offline',1);o.onerror=()=>rej(o.error);o.onsuccess=()=>{const t=o.result.transaction('kv','${operacao === 'ler' ? 'readonly' : 'readwrite'}');const s=t.objectStore('kv');const r=${operacao === 'ler' ? `s.get(${JSON.stringify(chave)})` : `s.delete(${JSON.stringify(chave)})`};t.oncomplete=()=>{o.result.close();res(${operacao === 'ler' ? 'r.result??null' : 'true'})};t.onerror=()=>rej(t.error)}})`;
const corPrimaria =`getComputedStyle(document.documentElement).getPropertyValue('--cor-primaria').trim().toLowerCase()`;

try {
  let { ev, cdp, ws } = await iniciar();
  await ate(ev, `!!document.querySelector('form.entrada')`, 'entrada');
  await ev(preencher('input[name=email]', 'ana@loja.test'));
  await ev(preencher('input[name=senha]', 'certa'));
  await ev(`document.querySelector('form.entrada').requestSubmit()`);
  await ate(ev, `document.body.innerText.includes('Ana Gerente')`, 'login');

  // Cabeçalho do Desktop: operador, terminal e turno
  const cab = String(await ev(`document.querySelector('.shell__cabecalho .operador').innerText`));
  ok(cab.includes('Operador: Ana Gerente') && cab.includes('Terminal:') && cab.includes('Turno: sem turno aberto'), 'cabeçalho do Desktop mostra operador, terminal e turno');
  ok((await ev(`document.querySelector('.shell').dataset.canal`)) === 'desktop', 'layout em modo Desktop');

  // Cabeçalho, menu e rodapé fixos e sem encobrir o conteúdo
  const geo = await ev(`(()=>{const q=s=>document.querySelector(s);const r=e=>e.getBoundingClientRect();const c=q('.shell__cabecalho'),n=q('.shell__nav'),f=q('.shell__rodape'),m=q('.shell__conteudo');
    return {pos:[c,n,f].map(e=>getComputedStyle(e).position),cabBaixo:r(c).bottom,rodTopo:r(f).top,conTopo:r(m).top,recuoBaixo:parseFloat(getComputedStyle(m).paddingBottom),rodAltura:r(f).height,navDir:r(n).right,conEsq:r(m).left,navTopo:r(n).top,navBaixo:r(n).bottom,largura:innerWidth,altura:innerHeight};})()`);
  ok(geo.pos.every((p) => p === 'fixed'), 'cabeçalho, menu e rodapé são fixos');
  ok(geo.conTopo >= geo.cabBaixo - 1 && geo.recuoBaixo >= geo.rodAltura - 1, 'conteúdo começa abaixo do cabeçalho e reserva o espaço do rodapé, sem encobrimento');
  ok(geo.conEsq >= geo.navDir - 1 || geo.navBaixo <= geo.conTopo + 1, 'conteúdo não fica sob o menu lateral');
  ok(String(await ev(`document.querySelector('.shell__rodape').innerText`)).includes('Conectado'), 'rodapé mostra a conexão com ícone e palavra');

  // Menu recolhível e navegação por teclado
  await ev(`document.querySelector('.shell__alternar').click()`);
  ok((await ev(`document.querySelector('.shell').dataset.menu`)) === 'recolhido', 'menu lateral recolhe');
  await ev(`document.querySelector('.shell__alternar').click()`);
  ok((await ev(`document.querySelector('.shell').dataset.menu`)) === 'aberto', 'menu lateral expande de novo');
  ok((await ev(`document.querySelectorAll('nav[aria-label="Áreas"]').length`)) === 1, 'um único menu de áreas (sem duplicidade)');
  await ev(`document.querySelector('.shell__pular').focus()`);
  ok((await ev(`document.activeElement.className`)) === 'shell__pular', 'link "Ir para o conteúdo" é alcançável pelo teclado');

  // Tema da loja vindo da API
  await ev(clicar('Aparência'));
  await ate(ev, `!!document.querySelector('[data-testid=origem-tema]')`, 'tela Aparência');
  await ate(ev, `document.querySelector('[data-testid=origem-tema]').innerText.includes('${AZUL}')`, 'tema da API');
  ok((await ev(corPrimaria)) === AZUL.toLowerCase(), 'tema da loja (API) aplicado a botões, links e itens selecionados');
  ok((await ev(`getComputedStyle(document.querySelector('.aparencia__previa .botao-primario')).backgroundColor`)) === 'rgb(29, 78, 216)', 'botão primário usa a cor da loja');
  ok(String(await ev(idb('ler', 'mercadinho:tema:v1:l1'))).includes(AZUL), 'última versão válida guardada no aparelho');
  ok((await ev(`getComputedStyle(document.querySelector('.estado-sem--erro')).color`)) === 'rgb(179, 38, 30)' && String(await ev(`document.querySelector('.estado-sem--erro').innerText`)).includes('✖'), 'estado de erro não muda com o tema e mantém ícone e rótulo além da cor');

  // Prévia imediata, cor sem contraste recusada, cancelar, gravar
  await ev(preencher('#' + (await ev(`document.querySelector('.aparencia__linha input:not([type=color])').id`)), '#FFFF00'));
  await ate(ev, `!!document.querySelector('.aparencia__ajuda--erro')`, 'recusa de cor');
  ok(String(await ev(`document.querySelector('.aparencia__ajuda--erro').innerText`)).includes('✖') && (await ev(`[...document.querySelectorAll('button')].find(b=>b.textContent.trim()==='Confirmar e gravar').disabled`)) === true, 'cor sem contraste mostra erro com ícone e bloqueia a gravação');
  await ev(preencher('#' + (await ev(`document.querySelector('.aparencia__linha input:not([type=color])').id`)), '#B91C1C'));
  await ate(ev, `${corPrimaria} === '#b91c1c'`, 'prévia');
  ok(true, 'prévia aplica a cor na hora, sem gravar');
  ok(putsTema.length === 0, 'nada foi gravado durante a prévia');
  await ev(clicar('Cancelar'));
  await ate(ev, `${corPrimaria} === '${AZUL.toLowerCase()}'`, 'cancelar');
  ok(true, 'Cancelar volta ao tema salvo');
  await ev(preencher('#' + (await ev(`document.querySelector('.aparencia__linha input:not([type=color])').id`)), '#B91C1C'));
  await ate(ev, `![...document.querySelectorAll('button')].find(b=>b.textContent.trim()==='Confirmar e gravar').disabled`, 'confirmar habilitado');
  await ev(clicar('Confirmar e gravar'));
  await ate(ev, `document.querySelector('[data-testid=origem-tema]').innerText.includes('versão 4')`, 'gravação');
  ok(putsTema.length === 1 && putsTema[0].versao === 3 && putsTema[0].corPrimaria.toUpperCase() === '#B91C1C', 'Confirmar grava uma vez, com a versão lida');
  ok((await ev(corPrimaria)) === '#b91c1c', 'tema gravado fica em uso');

  // Logotipo próprio da loja: recusa, prévia, gravação e uso no cabeçalho
  const escolherArquivo = (nome, tipo, conteudo) =>
    ev(`(()=>{const i=document.querySelector('input[type=file]');const dt=new DataTransfer();dt.items.add(new File([${conteudo}],'${nome}',{type:'${tipo}'}));i.files=dt.files;i.dispatchEvent(new Event('change',{bubbles:true}));return true})()`);
  ok(String(await ev(`document.querySelector('[data-testid=origem-logo]').innerText`)).includes('marca padrão'), 'sem arquivo, a loja usa a marca padrão');
  ok((await ev(`document.querySelectorAll('.shell__cabecalho .marca__logo').length`)) === 0, 'cabeçalho mostra a marca padrão (símbolo) sem logotipo da loja');
  await escolherArquivo('foto.jpg', 'image/jpeg', "'x'");
  await ate(ev, `!!document.querySelector('.logo-loja [role=alert]')`, 'recusa de tipo');
  ok(String(await ev(`document.querySelector('.logo-loja [role=alert]').innerText`)).includes('PNG ou SVG'), 'arquivo que não é PNG nem SVG é recusado com o motivo');
  await escolherArquivo('logo.png', 'image/png', `Uint8Array.from(atob('${PNG_B64}'),c=>c.charCodeAt(0))`);
  await ate(ev, `document.querySelectorAll('.logo-loja__amostra .marca__logo').length === 4`, 'prévia do logotipo');
  ok(true, 'prévia mostra o logotipo completo e compacto sobre fundo escuro e claro');
  ok(mudancasLogo.length === 0 && (await ev(`document.querySelectorAll('.shell__cabecalho .marca__logo').length`)) === 0, 'prévia não grava nem muda o cabeçalho');
  await ev(clicar('Confirmar e gravar logotipo'));
  await ate(ev, `document.querySelectorAll('.shell__cabecalho .marca__logo').length > 0`, 'logotipo no cabeçalho');
  ok(mudancasLogo.length === 1 && mudancasLogo[0][1] === 0 && mudancasLogo[0][2] === 'image/png', 'Confirmar grava o logotipo uma vez, com a versão lida');
  ok((await ev(`document.querySelector('.shell__cabecalho .marca__logo').getAttribute('src')`)) === `data:image/png;base64,${PNG_B64}`, 'cabeçalho passa a mostrar o logotipo da loja');
  ok(String(await ev(idb('ler', 'mercadinho:logo:v1:l1'))).includes(PNG_B64), 'logotipo guardado no aparelho para valer sem rede');
  const proporcao = await ev(`(()=>{const i=document.querySelector('.shell__cabecalho .marca__logo');const c=getComputedStyle(i);return {fit:c.objectFit,h:i.getBoundingClientRect().height}})()`);
  ok(proporcao.fit === 'contain' && proporcao.h <= 40, 'logotipo mantém a proporção (object-fit: contain) e cabe no cabeçalho');

  // Reinício com a API fora do ar: usa a cópia local
  ws.close();
  await parar();
  apiForaDoAr = true;
  ({ ev, cdp, ws } = await iniciar());
  await ate(ev, `document.body.innerText.includes('Ana Gerente')`, 'reabertura offline');
  await ate(ev, `${corPrimaria} === '#b91c1c'`, 'tema local');
  ok(true, 'sem API, o terminal reabre com a última versão válida do tema');
  await ev(clicar('Aparência'));
  await ate(ev, `!!document.querySelector('[data-testid=origem-tema]')`, 'Aparência offline');
  ok(String(await ev(`document.querySelector('[data-testid=origem-tema]').innerText`)).includes('aparelho'), 'tela informa que o tema vem da cópia do aparelho');
  ok((await ev(`document.querySelector('.shell__cabecalho .marca__logo')?.getAttribute('src')`)) === `data:image/png;base64,${PNG_B64}`, 'sem API, o cabeçalho reabre com o logotipo guardado no aparelho');

  // Movimento reduzido
  const transicao = `getComputedStyle(document.querySelector('.aparencia__previa')).transitionProperty`;
  await cdp('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-reduced-motion', value: 'no-preference' }] });
  ok((await ev(transicao)) !== 'none', 'com movimento normal, a prévia tem transição breve');
  await cdp('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-reduced-motion', value: 'reduce' }] });
  ok((await ev(transicao)) === 'none', 'com prefers-reduced-motion, as transições são desligadas');

  // Volta à marca padrão (com a API de volta), exigindo prévia e confirmação
  apiForaDoAr = false;
  ws.close();
  await parar();
  ({ ev, cdp, ws } = await iniciar());
  await ate(ev, `document.body.innerText.includes('Ana Gerente')`, 'reabertura online');
  await ev(clicar('Aparência'));
  await ate(ev, `document.querySelector('[data-testid=origem-logo]')?.innerText.includes('gravado na loja')`, 'logotipo confirmado pela API');
  await ev(clicar('Restaurar marca padrão'));
  ok(mudancasLogo.length === 1, 'Restaurar marca padrão só mostra a prévia, sem gravar');
  await ev(clicar('Confirmar e gravar logotipo'));
  await ate(ev, `document.querySelectorAll('.shell__cabecalho .marca__logo').length === 0`, 'marca padrão restaurada');
  ok(mudancasLogo.length === 2 && mudancasLogo[1][0] === 'DELETE' && mudancasLogo[1][1] === 1, 'confirmar restaura a marca padrão com a versão lida');
  apiForaDoAr = true;

  // Sem cópia local volta ao padrão
  await ev(idb('apagar', 'mercadinho:tema:v1:l1'));
  await ev(idb('apagar', 'mercadinho:logo:v1:l1'));
  ok((await ev(`${idb('ler', 'mercadinho:tema:v1:l1')}.then(v=>v===null)`)) === true, 'cópia local do tema removida para simular aparelho sem cópia');
  ws.close();
  await parar();
  ({ ev, cdp, ws } = await iniciar());
  await ate(ev, `document.body.innerText.includes('Ana Gerente')`, 'reabertura sem cópia');
  await ate(ev, `${corPrimaria} === '${VERDE_PETROLEO.toLowerCase()}'`, 'padrão');
  ok(true, 'sem cópia local e sem API, o tema volta ao padrão verde petróleo');
  ws.close();
  await parar();
} catch (e) {
  console.error('ERRO', e.message);
  process.exitCode = 1;
  try {
    proc.kill();
  } catch {
    /* */
  }
} finally {
  api.close();
  try {
    fs.rmSync(userData, { recursive: true, force: true });
  } catch {
    /* arquivo em uso */
  }
  process.exit(process.exitCode ?? 0);
}
