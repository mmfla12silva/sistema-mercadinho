/**
 * Ensaio ponta a ponta do Desktop online e offline (DESK-03): abre o Electron de verdade, derruba a API e
 * confere catálogo e contagem sem rede, reinício com a fila e o rascunho preservados, revalidação ao reconectar
 * e envio idempotente (a API simulada conta quantas vezes cada chave de operação chegou).
 *
 * Uso: node e2e/offline.mjs [caminho do "Sistema Mercadinho.exe" empacotado ou instalado]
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
const PORTA_API = 8098;
const PORTA_DEBUG = 9334;
const empacotado = process.argv[2];
const electron = empacotado ?? path.join(raiz, 'node_modules', 'electron', 'dist', 'electron.exe');
const userData = fs.mkdtempSync(path.join(os.tmpdir(), 'merc-off-'));
const TOKEN = 'tok_ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789abc';
const ESCOPO = 'mercadinho:v1:l1:u1';
const sessaoApi = { usuario: { id: 'u1', nome: 'Ana Operadora', email: 'ana@loja.test' }, loja: { id: 'l1', nome: 'Loja Piloto' }, perfil: { id: 'p1', nome: 'Operador' }, permissoes: ['CONTAGEM_REGISTRAR'] };
const arroz = { id: 'p-arroz', sku: 'ARROZ5', descricao: 'Arroz 5kg', unidade: 'UN', preco: 24.9, ativo: true, codigos: [{ id: 'c1', codigo: '7891000100103' }] };

// API simulada: cada chave de operação conta quantos envios recebeu, mas só cria um ajuste.
const envios = new Map();
let servidor;
function criarServidor() {
  return http.createServer((req, res) => {
    let corpo = '';
    req.on('data', (c) => (corpo += c));
    req.on('end', () => {
      const json = (st, o) => { res.writeHead(st, { 'content-type': 'application/json' }); res.end(JSON.stringify(o)); };
      const autorizado = req.headers.authorization === `Bearer ${TOKEN}`;
      if (req.url === '/api/v1/saude') return json(200, { status: 'UP', banco: 'UP' });
      if (req.url === '/api/v1/auth/login') return json(200, { token: TOKEN, expiraEm: '2031-01-01T00:00:00Z', sessao: sessaoApi });
      if (req.url === '/api/v1/auth/sessao') return autorizado ? json(200, sessaoApi) : json(401, { codigo: 'NAO_AUTENTICADO', mensagem: 'x' });
      if (!autorizado) return json(401, { codigo: 'NAO_AUTENTICADO', mensagem: 'x' });
      if (req.url.startsWith('/api/v1/lojas/l1/produtos/codigo/')) return json(404, { codigo: 'PRODUTO_NAO_ENCONTRADO', mensagem: 'nada' });
      if (req.url.startsWith('/api/v1/lojas/l1/produtos')) return json(200, Number(new URL(req.url, 'http://x').searchParams.get('deslocamento') ?? 0) > 0 ? [] : [arroz]);
      if (req.method === 'POST' && req.url === '/api/v1/lojas/l1/estoque/ajustes') {
        const d = JSON.parse(corpo);
        const vezes = (envios.get(d.chaveOperacao) ?? 0) + 1;
        envios.set(d.chaveOperacao, vezes);
        return json(vezes === 1 ? 201 : 200, { status: 'SEM_DIVERGENCIA', saldoSistema: 12, variacao: 0 });
      }
      json(404, {});
    });
  });
}
async function ligarApi() {
  servidor = criarServidor();
  await new Promise((r) => servidor.listen(PORTA_API, r));
}
async function derrubarApi() {
  servidor.closeAllConnections();
  await new Promise((r) => servidor.close(r));
}

const espera = (ms) => new Promise((r) => setTimeout(r, ms));
let proc;
async function iniciar() {
  proc = spawn(electron, [...(empacotado ? [] : ['.']), `--remote-debugging-port=${PORTA_DEBUG}`, `--user-data-dir=${userData}`], { cwd: appDir, env: { ...process.env, MERCADINHO_API_URL: `http://localhost:${PORTA_API}` }, stdio: 'ignore' });
  for (let i = 0; i < 60; i++) {
    try {
      const alvos = await (await fetch(`http://localhost:${PORTA_DEBUG}/json`)).json();
      const pag = alvos.find((a) => a.type === 'page' && a.url.startsWith('mercadinho-app://'));
      if (pag) return conectar(pag.webSocketDebuggerUrl);
    } catch { /* ainda subindo */ }
    await espera(500);
  }
  throw new Error('Electron não subiu');
}
function conectar(url) {
  return new Promise((resolve) => {
    const ws = new WebSocket(url);
    let id = 0; const pend = new Map();
    ws.onmessage = (m) => { const d = JSON.parse(m.data); if (d.id && pend.has(d.id)) { pend.get(d.id)(d); pend.delete(d.id); } };
    const ev = (expr) => new Promise((r) => { const i = ++id; pend.set(i, r); ws.send(JSON.stringify({ id: i, method: 'Runtime.evaluate', params: { expression: expr, awaitPromise: true, returnByValue: true } })); }).then((d) => (d.result?.result ? d.result.result.value : d.result));
    ws.onopen = () => resolve({ ev, ws });
  });
}
async function ate(ev, expr, rotulo, t = 20000) {
  const ini = Date.now();
  while (Date.now() - ini < t) { if (await ev(expr)) return true; await espera(300); }
  throw new Error('Timeout: ' + rotulo);
}
async function parar() {
  try {
    const v = await (await fetch(`http://localhost:${PORTA_DEBUG}/json/version`)).json();
    await new Promise((r) => { const w = new WebSocket(v.webSocketDebuggerUrl); w.onopen = () => w.send(JSON.stringify({ id: 1, method: 'Browser.close' })); w.onclose = r; w.onerror = r; setTimeout(r, 5000); });
  } catch { /* já fechado */ }
  await espera(2000);
  spawn('taskkill', ['/PID', String(proc.pid), '/T', '/F'], { stdio: 'ignore' }); await espera(1000);
}
const ok = (c, m) => { console.log(`${c ? 'OK  ' : 'FALHA'} ${m}`); if (!c) process.exitCode = 1; };

// O innerText aplica o text-transform do CSS (títulos em maiúsculas): compara sem diferenciar caixa.
const texto = (t) => `document.body.innerText.toLowerCase().includes(${JSON.stringify(t.toLowerCase())})`;
const preencherNome = (campo, valor) => `(()=>{const i=document.querySelector('input[name=${campo}]');Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(i,${JSON.stringify(valor)});i.dispatchEvent(new Event('input',{bubbles:true}));})()`;
const preencherRotulo = (rotulo, valor) => `(()=>{const l=[...document.querySelectorAll('label')].find(l=>l.textContent.trim().startsWith(${JSON.stringify(rotulo)}));const i=l.querySelector('input');Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(i,${JSON.stringify(valor)});i.dispatchEvent(new Event('input',{bubbles:true}));})()`;
const clicar = (rotulo) => `(()=>{const b=[...document.querySelectorAll('button')].find(b=>b.textContent.trim().startsWith(${JSON.stringify(rotulo)}));if(!b)return false;b.click();return true})()`;
const lerIdb = (nome) => `new Promise((r)=>{const q=indexedDB.open('mercadinho-offline',1);q.onsuccess=()=>{const g=q.result.transaction('kv').objectStore('kv').get(${JSON.stringify(`${ESCOPO}:${nome}`)});g.onsuccess=()=>r(g.result??null);g.onerror=()=>r(null)};q.onerror=()=>r(null)})`;
const fila = async (ev) => JSON.parse((await ev(lerIdb('fila'))) ?? '{"operacoes":[]}').operacoes;

try {
  await ligarApi();

  // 1) Online: entra e sincroniza o catálogo no armazenamento do operador e da loja.
  let { ev, ws } = await iniciar();
  await ate(ev, `!!document.querySelector('form.entrada')`, 'entrada');
  await ev(preencherNome('email', 'ana@loja.test')); await ev(preencherNome('senha', 'certa'));
  await ev(`document.querySelector('form.entrada').requestSubmit()`);
  await ate(ev, texto('Ana Operadora'), 'login');
  await ate(ev, `${lerIdb('catalogo')}.then(c=>!!c)`, 'catálogo sincronizado');
  ok(true, 'online: login e catálogo salvo no armazenamento local do operador e da loja');
  ok(!!(await ev(`window.mercadinho.sessao.ler().then(s=>!!s && !!s.sessao)`)), 'sessão guardada traz o instantâneo verificado (cifrado pelo Desktop)');
  ws.close(); await parar();

  // 2) Queda da API e reinício offline: reabre com a última sessão verificada e o catálogo salvo.
  await derrubarApi();
  ({ ev, ws } = await iniciar());
  await ate(ev, texto('Terminal reaberto sem rede'), 'reabertura offline');
  ok(true, 'offline: o terminal reabre com a última sessão verificada e avisa que ainda não foi revalidada');
  await ev(clicar('Contagem'));
  await ate(ev, texto('Contagem de estoque'), 'tela de contagem');
  await ev(preencherRotulo('Produto', '7891000100103'));
  await ev(clicar('Buscar'));
  await ate(ev, texto('Contando: Arroz 5kg'), 'busca no catálogo salvo').catch(async (e) => { console.log((await ev('document.body.innerText')).slice(0, 900)); throw e; });
  ok(true, 'offline: busca pelo catálogo salvo (sem rede)');
  await ev(preencherRotulo('Quantidade contada', '12'));
  await ev(`document.querySelector('.contagem__form:last-of-type').requestSubmit()`);
  await ate(ev, texto('Contagem guardada neste aparelho'), 'contagem enfileirada');
  ok((await fila(ev)).filter((o) => o.estado === 'PENDENTE').length === 1, 'offline: contagem registrada na fila persistente (1 pendente)');
  // um segundo item fica só como rascunho (não registrado)
  await ev(preencherRotulo('Produto', '7891000100103'));
  await ev(clicar('Buscar'));
  await ate(ev, texto('Contando: Arroz 5kg'), 'segundo rascunho');
  await ev(preencherRotulo('Quantidade contada', '7'));
  await espera(500);
  ws.close(); await parar();

  // 3) Reinício ainda offline: fila e rascunho continuam lá.
  ({ ev, ws } = await iniciar());
  await ate(ev, texto('Terminal reaberto sem rede'), 'segunda reabertura');
  ok((await fila(ev)).filter((o) => o.estado === 'PENDENTE').length === 1, 'reinício: a fila continua com 1 pendente');
  await ev(clicar('Contagem'));
  await ate(ev, texto('Contando: Arroz 5kg'), 'rascunho restaurado');
  ok((await ev(`[...document.querySelectorAll('label')].find(l=>l.textContent.trim().startsWith('Quantidade contada')).querySelector('input').value`)) === '7', 'reinício: o rascunho em preenchimento é restaurado');
  ok(envios.size === 0, 'nada foi enviado à API enquanto estava fora do ar');
  ws.close(); await parar();

  // 4) Reconexão: revalida a sessão, envia uma vez só e mantém a chave nos reenvios.
  await ligarApi();
  ({ ev, ws } = await iniciar());
  await ate(ev, texto('Ana Operadora'), 'reabertura online');
  await ate(ev, `${lerIdb('fila')}.then(f=>!!f && JSON.parse(f).operacoes.every(o=>o.estado==='ENVIADA'))`, 'fila enviada');
  const [chave] = [...envios.keys()];
  ok(envios.size === 1 && envios.get(chave) === 1, 'reconexão: a contagem chegou à API exatamente uma vez');
  ok(!(await ev(texto('Terminal reaberto sem rede'))), 'reconexão: o aviso de sessão não revalidada some depois da confirmação da API');
  ws.close(); await parar();

  // 5) Novo reinício online não reenvia o que já foi enviado.
  ({ ev, ws } = await iniciar());
  await ate(ev, texto('Ana Operadora'), 'reabertura final');
  await espera(2500);
  ok(envios.get(chave) === 1, 'reinício online não duplica o movimento já enviado');
  ws.close(); await parar();
} catch (e) {
  console.error('ERRO', e.message); process.exitCode = 1; try { proc.kill(); } catch { /* */ }
} finally {
  try { servidor.close(); } catch { /* */ }
  try { fs.rmSync(userData, { recursive: true, force: true }); } catch { /* arquivo em uso */ }
  process.exit(process.exitCode ?? 0);
}
