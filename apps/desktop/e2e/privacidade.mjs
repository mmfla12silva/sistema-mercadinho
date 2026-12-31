/**
 * Ensaio ponta a ponta de privacidade no Desktop (SEC-01): abre o Electron de verdade e confere a troca de operador no
 * mesmo aparelho (a sessão cifrada e os caches do operador que saiu são apagados, a fila com pendência fica isolada),
 * que o segundo operador não vê nada do primeiro e que, com a sessão do primeiro revogada, a fila dele não é enviada.
 *
 * Uso: node e2e/privacidade.mjs [caminho do "Sistema Mercadinho.exe" empacotado ou instalado]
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
const userData = fs.mkdtempSync(path.join(os.tmpdir(), 'merc-priv-'));
const LOJA = 'l1';
const operadores = {
  'ana@loja.test': { id: 'u1', nome: 'Ana Operadora', token: 'tok_ANAANAANAANAANAANAANAANAANAANAANAANAANA01' },
  'beto@loja.test': { id: 'u2', nome: 'Beto Operador', token: 'tok_BETOBETOBETOBETOBETOBETOBETOBETOBETO0002' },
};
const sessaoDe = (op) => ({ usuario: { id: op.id, nome: op.nome, email: 'x@loja.test' }, loja: { id: LOJA, nome: 'Loja Piloto' }, perfil: { id: 'p1', nome: 'Operador' }, permissoes: ['CONTAGEM_REGISTRAR'] });
const arroz = { id: 'p-arroz', sku: 'ARROZ5', descricao: 'Arroz 5kg', unidade: 'UN', preco: 24.9, ativo: true, codigos: [{ id: 'c1', codigo: '7891000100103' }] };

let revogadoAna = false;
const envios = new Map();
let servidor;
function criarServidor() {
  return http.createServer((req, res) => {
    let corpo = '';
    req.on('data', (c) => (corpo += c));
    req.on('end', () => {
      const json = (st, o) => { res.writeHead(st, { 'content-type': 'application/json' }); res.end(JSON.stringify(o)); };
      const op = Object.values(operadores).find((o) => req.headers.authorization === `Bearer ${o.token}`);
      const valido = op && !(op.id === 'u1' && revogadoAna);
      if (req.url === '/api/v1/saude') return json(200, { status: 'UP', banco: 'UP' });
      if (req.url === '/api/v1/auth/login') {
        const dados = JSON.parse(corpo || '{}');
        const o = operadores[dados.email];
        return o ? json(200, { token: o.token, expiraEm: '2031-01-01T00:00:00Z', sessao: sessaoDe(o) }) : json(401, { codigo: 'CREDENCIAIS_INVALIDAS', mensagem: 'x' });
      }
      if (req.url === '/api/v1/auth/logout') { res.writeHead(204); return res.end(); }
      if (!valido) return json(401, { codigo: 'NAO_AUTENTICADO', mensagem: 'x' });
      if (req.url === '/api/v1/auth/sessao') return json(200, sessaoDe(op));
      if (req.url.startsWith(`/api/v1/lojas/${LOJA}/produtos/codigo/`)) return json(404, { codigo: 'PRODUTO_NAO_ENCONTRADO', mensagem: 'nada' });
      if (req.url.startsWith(`/api/v1/lojas/${LOJA}/produtos`)) return json(200, Number(new URL(req.url, 'http://x').searchParams.get('deslocamento') ?? 0) > 0 ? [] : [arroz]);
      if (req.method === 'POST' && req.url === `/api/v1/lojas/${LOJA}/estoque/ajustes`) {
        const d = JSON.parse(corpo);
        envios.set(d.chaveOperacao, (envios.get(d.chaveOperacao) ?? 0) + 1);
        return json(201, { status: 'SEM_DIVERGENCIA', saldoSistema: 12, variacao: 0 });
      }
      json(404, {});
    });
  });
}
async function ligarApi() { servidor = criarServidor(); await new Promise((r) => servidor.listen(PORTA_API, r)); }
async function derrubarApi() { servidor.closeAllConnections(); await new Promise((r) => servidor.close(r)); }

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

// innerText reflete o text-transform do CSS (títulos em caixa alta): compara sem diferenciar maiúsculas.
const texto = (t) => `document.body.innerText.toLowerCase().includes(${JSON.stringify(t.toLowerCase())})`;
const preencherNome = (campo, valor) => `(()=>{const i=document.querySelector('input[name=${campo}]');Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(i,${JSON.stringify(valor)});i.dispatchEvent(new Event('input',{bubbles:true}));})()`;
const preencherRotulo = (rotulo, valor) => `(()=>{const l=[...document.querySelectorAll('label')].find(l=>l.textContent.trim().startsWith(${JSON.stringify(rotulo)}));const i=l.querySelector('input');Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(i,${JSON.stringify(valor)});i.dispatchEvent(new Event('input',{bubbles:true}));})()`;
const clicar = (rotulo) => `(()=>{const b=[...document.querySelectorAll('button')].find(b=>b.textContent.trim().startsWith(${JSON.stringify(rotulo)}));if(!b)return false;b.click();return true})()`;
const chavesIdb = `new Promise((r)=>{const q=indexedDB.open('mercadinho-offline');q.onsuccess=()=>{const g=q.result.transaction('kv').objectStore('kv').getAllKeys();g.onsuccess=()=>r(g.result.map(String).filter(k=>!/:logo:|:tema:/.test(k)));g.onerror=()=>r([])};q.onerror=()=>r([])})`;
const lerFila = (usuario) => `new Promise((r)=>{const q=indexedDB.open('mercadinho-offline');q.onsuccess=()=>{const g=q.result.transaction('kv').objectStore('kv').get('mercadinho:v1:${LOJA}:${usuario}:fila');g.onsuccess=()=>r(g.result??null);g.onerror=()=>r(null)};q.onerror=()=>r(null)})`;
const pendentes = async (ev, usuario) => {
  const bruto = await ev(lerFila(usuario));
  return JSON.parse(typeof bruto === 'string' ? bruto : '{"operacoes":[]}').operacoes.filter((o) => o.estado === 'PENDENTE').length;
};
async function entrar(ev, email) {
  await ate(ev, `!!document.querySelector('form.entrada')`, 'tela de entrada');
  await ev(preencherNome('email', email)); await ev(preencherNome('senha', 'certa'));
  await ev(`document.querySelector('form.entrada').requestSubmit()`);
  await ate(ev, texto(operadores[email].nome), `login de ${email}`);
}
async function contarOffline(ev, qtd) {
  await ev(clicar('Contagem'));
  await ate(ev, texto('Contagem de estoque'), 'tela de contagem');
  await ev(preencherRotulo('Produto', '7891000100103'));
  await ev(clicar('Buscar'));
  await ate(ev, texto('Contando: Arroz 5kg'), 'busca no catálogo salvo');
  await ev(preencherRotulo('Quantidade contada', String(qtd)));
  await ev(`document.querySelector('.contagem__form:last-of-type').requestSubmit()`);
  await ate(ev, texto('Contagem guardada neste aparelho'), 'contagem enfileirada');
}

try {
  await ligarApi();

  // 1) Ana entra online, a API cai e ela guarda uma contagem na fila; depois sai ainda sem rede.
  let { ev, ws } = await iniciar();
  await entrar(ev, 'ana@loja.test');
  await ate(ev, `${chavesIdb}.then(k=>k.some(x=>x.endsWith(':u1:catalogo')))`, 'catálogo de Ana salvo');
  ok(!!(await ev(`window.mercadinho.sessao.ler().then(s=>!!s && !!s.sessao)`)), 'Ana: sessão guardada cifrada pelo Desktop');
  ws.close(); await parar();
  await derrubarApi();
  ({ ev, ws } = await iniciar());
  await ate(ev, texto('Terminal reaberto sem rede'), 'reabertura offline');
  await contarOffline(ev, 12);
  ok((await pendentes(ev, 'u1')) === 1, 'Ana: contagem na fila persistente (1 pendente)');
  await ev(clicar('Sair'));
  await ate(ev, `!!document.querySelector('form.entrada')`, 'tela de entrada após sair');
  await ate(ev, texto('Ficaram 1 pendência'), 'aviso das pendências guardadas').catch(() => undefined);
  const tela = await ev('document.body.innerText');
  ok(/pendência.*guardada/is.test(tela), `sair: avisa que a pendência fica guardada só para este operador (${JSON.stringify(tela.replace(/\s+/g, ' ').slice(0, 900))})`);
  ok(await ev(`window.mercadinho.sessao.ler().then(s=>s===null||s===undefined)`), 'sair: a sessão cifrada do Desktop foi apagada');
  const aposSair = await ev(chavesIdb);
  ok(aposSair.length === 1 && aposSair[0].endsWith(':u1:fila'), `sair: só a fila de Ana permanece no aparelho (${JSON.stringify(aposSair.map((k) => k.split(':').slice(-2).join(':')))})`);
  ws.close(); await parar();

  // 2) Beto entra no mesmo aparelho (API de volta): não vê nada de Ana e a fila de Ana continua intacta.
  await ligarApi();
  ({ ev, ws } = await iniciar());
  await entrar(ev, 'beto@loja.test');
  await ev(clicar('Contagem'));
  await ate(ev, texto('Contagem de estoque'), 'contagem de Beto');
  const chavesBeto = await ev(chavesIdb);
  ok(chavesBeto.every((k) => k.includes(':u2:') || k.endsWith(':u1:fila')), 'Beto: nenhum cache de Ana além da fila isolada dela');
  ok((await pendentes(ev, 'u2')) === 0 && (await ev(texto('Contagem guardada neste aparelho'))) === false, 'Beto: não vê a contagem pendente de Ana');
  ok(envios.size === 0, 'a fila de Ana não foi enviada sob a sessão de Beto');
  await ev(clicar('Sair'));
  await ate(ev, `!!document.querySelector('form.entrada')`, 'saída de Beto');
  const aposBeto = await ev(chavesIdb);
  ok(aposBeto.length === 1 && aposBeto[0].endsWith(':u1:fila'), 'Beto saiu: só a fila de Ana permanece');
  ws.close(); await parar();

  // 3) A sessão de Ana é revogada enquanto a pendência está no aparelho: ao entrar, nada é enviado.
  revogadoAna = true;
  ({ ev, ws } = await iniciar());
  await ate(ev, `!!document.querySelector('form.entrada')`, 'entrada');
  await ev(preencherNome('email', 'ana@loja.test')); await ev(preencherNome('senha', 'certa'));
  await ev(`document.querySelector('form.entrada').requestSubmit()`);
  await espera(4000);
  ok(envios.size === 0, 'Ana com a sessão revogada: a fila dela não é enviada');
  ok((await pendentes(ev, 'u1')) === 1, 'Ana com a sessão revogada: a pendência continua guardada');
  ws.close(); await parar();

  // 4) Revogação desfeita (nova sessão válida): a fila de Ana é enviada uma única vez.
  revogadoAna = false;
  ({ ev, ws } = await iniciar());
  await ate(ev, `!!document.querySelector('form.entrada') || ${texto('Ana Operadora')}`, 'estado inicial');
  if (await ev(`!!document.querySelector('form.entrada')`)) await entrar(ev, 'ana@loja.test');
  await ate(ev, `new Promise((r)=>{const q=indexedDB.open('mercadinho-offline');q.onsuccess=()=>{const g=q.result.transaction('kv').objectStore('kv').get('mercadinho:v1:${LOJA}:u1:fila');g.onsuccess=()=>r(!!g.result && JSON.parse(g.result).operacoes.every(o=>o.estado==='ENVIADA'));};})`, 'fila de Ana enviada');
  const [chave] = [...envios.keys()];
  ok(envios.size === 1 && envios.get(chave) === 1, 'Ana volta: a contagem chega à API exatamente uma vez');
  ws.close(); await parar();
} catch (e) {
  console.error('ERRO', e.message); process.exitCode = 1; try { proc.kill(); } catch { /* */ }
} finally {
  try { servidor.close(); } catch { /* */ }
  try { fs.rmSync(userData, { recursive: true, force: true }); } catch { /* arquivo em uso */ }
  process.exit(process.exitCode ?? 0);
}
