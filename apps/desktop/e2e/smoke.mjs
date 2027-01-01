/**
 * Ensaio ponta a ponta do Desktop (DESK-01): abre o aplicativo Electron de verdade contra uma API simulada e
 * confere isolamento do renderer, login, reinício com recuperação de sessão, troca de operador, logout e revogação.
 *
 * Uso: node e2e/smoke.mjs [caminho do "Sistema Mercadinho.exe" empacotado ou instalado]
 * Sem argumento, roda o Electron do repositório (precisa de `npm run build` no Web e no Desktop).
 * A API simulada guarda só dados sintéticos; nada é enviado para fora da máquina.
 */
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import http from 'node:http';
import net from 'node:net';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const aqui = path.dirname(fileURLToPath(import.meta.url));
const appDir = path.resolve(aqui, '..');
const raiz = path.resolve(appDir, '..', '..');
const PORTA_API = 8099;
const PORTA_DEBUG = 9333;
const PORTA_IMPRESSORA = 9198;
const empacotado = process.argv[2];
const electron = empacotado ?? path.join(raiz, 'node_modules', 'electron', 'dist', 'electron.exe');
const userData = fs.mkdtempSync(path.join(os.tmpdir(), 'merc-e2e-'));
const TOKEN = 'tok_ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789abc';
const sessaoApi = { usuario: { id: 'u1', nome: 'Ana Operadora', email: 'ana@loja.test' }, loja: { id: 'l1', nome: 'Loja Piloto' }, perfil: { id: 'p1', nome: 'Operador' }, permissoes: ['CONTAGEM_REGISTRAR'] };
const log = [];
// Impressora térmica simulada (TCP cru, como na porta 9100): guarda os bytes de cada trabalho.
const trabalhos = [];
const impressora = net.createServer((sock) => {
  const partes = [];
  sock.on('data', (d) => partes.push(d));
  sock.on('end', () => trabalhos.push(Buffer.concat(partes)));
  sock.on('error', () => undefined);
});
await new Promise((r) => impressora.listen(PORTA_IMPRESSORA, '127.0.0.1', r));
fs.writeFileSync(path.join(userData, 'config.json'), JSON.stringify({ perifericos: { colunas: 42, impressora: { tipo: 'rede', host: '127.0.0.1', porta: PORTA_IMPRESSORA }, gaveta: { viaImpressora: true } } }));
const COMPROVANTE = { loja: 'Loja Piloto', operador: 'Ana Operadora', terminal: 'CAIXA-01', numero: 7, emitidoEm: '2026-12-12T15:00:00Z', itens: [{ descricao: 'Arroz 5kg', unidade: 'UN', quantidade: 2, precoUnitario: 24.9, desconto: 0, total: 49.8 }], subtotal: 49.8, descontoTotal: 0, total: 49.8, totalPago: 50, troco: 0.2, pagamentos: [{ meio: 'DINHEIRO', valor: 50, referenciaExterna: null }] };
let revogado = false;

const api = http.createServer((req, res) => {
  let corpo = '';
  req.on('data', (c) => (corpo += c));
  req.on('end', () => {
    log.push(`${req.method} ${req.url} origin=${req.headers.origin ?? '-'} auth=${req.headers.authorization ? 'sim' : 'não'}`);
    const json = (st, o) => { res.writeHead(st, { 'content-type': 'application/json' }); res.end(JSON.stringify(o)); };
    if (req.url === '/api/v1/saude') return json(200, { status: 'UP', banco: 'UP' });
    if (req.url === '/api/v1/auth/login') {
      const d = JSON.parse(corpo || '{}');
      return d.senha === 'certa' ? json(200, { token: TOKEN, expiraEm: '2031-01-01T00:00:00Z', sessao: sessaoApi }) : json(401, { codigo: 'CREDENCIAIS_INVALIDAS', mensagem: 'E-mail ou senha inválidos.' });
    }
    if (req.url === '/api/v1/auth/sessao') return req.headers.authorization === `Bearer ${TOKEN}` && !revogado ? json(200, sessaoApi) : json(401, { codigo: 'NAO_AUTENTICADO', mensagem: 'x' });
    if (req.url === '/api/v1/auth/logout') { revogado = true; res.writeHead(204); return res.end(); }
    json(404, {});
  });
});
await new Promise((r) => api.listen(PORTA_API, r));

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
async function ate(ev, expr, rotulo, t = 15000) {
  const ini = Date.now();
  while (Date.now() - ini < t) { if (await ev(expr)) return true; await espera(300); }
  throw new Error('Timeout: ' + rotulo);
}
/** Espera uma condição do lado do teste (arquivo, estado do servidor falso) em vez de uma pausa fixa. */
async function esperarQue(cond, rotulo, t = 15000) {
  const ini = Date.now();
  while (Date.now() - ini < t) { if (await cond()) return true; await espera(100); }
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

const preencher = (campo, valor) => `(()=>{const i=document.querySelector('input[name=${campo}]');Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(i,${JSON.stringify(valor)});i.dispatchEvent(new Event('input',{bubbles:true}));})()`;
const clicar = (texto) => `(()=>{const b=[...document.querySelectorAll('button')].find(b=>b.textContent.trim()===${JSON.stringify(texto)});if(!b)return false;b.click();return true})()`;

try {
  // 1ª execução
  let { ev, ws } = await iniciar();
  await ate(ev, `document.body.innerText.includes('API: UP')`, 'saúde via IPC');
  ok(true, 'interface carregou do esquema mercadinho-app e a saúde veio pelo IPC');
  ok((await ev(`location.href`)).startsWith('mercadinho-app://interface/'), 'renderer não roda em file: nem http:');
  ok((await ev(`typeof require + '|' + typeof process + '|' + typeof Buffer`)) === 'undefined|undefined|undefined', 'renderer sem Node (require/process/Buffer)');
  ok(JSON.stringify(await ev(`Object.keys(window.mercadinho).sort()`)) === '["consultarSaude","perifericos","sessao"]', 'preload expõe só consultarSaude, perifericos e sessao');
  ok(JSON.stringify(await ev(`Object.keys(window.mercadinho.perifericos).sort()`)) === '["abrirGaveta","imprimirComprovante","imprimirTeste","lerPeso","status"]', 'perifericos expõe só operações nomeadas (sem bytes crus)');

  // periféricos: impressora e gaveta pelo IPC, com falha e recuperação
  const st = await ev(`window.mercadinho.perifericos.status()`);
  ok(st.impressora === 'CONFIGURADO' && st.gaveta === 'CONFIGURADO' && st.balanca === 'NAO_CONFIGURADO' && st.colunas === 42, 'status reflete o config.json do terminal');
  const imp1 = await ev(`window.mercadinho.perifericos.imprimirComprovante({ comprovante: ${JSON.stringify(COMPROVANTE)}, reimpressao: false, abrirGaveta: true })`);
  await espera(300);
  ok(imp1.ok === true && trabalhos.length === 1, 'comprovante chega à impressora pelo IPC');
  ok(trabalhos[0]?.includes(Buffer.from([0x1b, 0x70, 0x00])) && trabalhos[0]?.includes(Buffer.from([0x1d, 0x56])), 'venda em dinheiro: pulso da gaveta e corte no trabalho');
  ok(trabalhos[0]?.toString('latin1').includes('Venda 7') && trabalhos[0]?.toString('latin1').includes('49,80'), 'cupom traz o número e o total da venda');
  await ev(`window.mercadinho.perifericos.imprimirComprovante({ comprovante: ${JSON.stringify(COMPROVANTE)}, reimpressao: true, abrirGaveta: true })`);
  await espera(300);
  ok(trabalhos.length === 2 && !trabalhos[1].includes(Buffer.from([0x1b, 0x70, 0x00])) && trabalhos[1].toString('latin1').includes('REIMPRESS'), 'reimpressão sai marcada e sem abrir a gaveta');
  ok((await ev(`window.mercadinho.perifericos.imprimirComprovante({ bytes: [27,112,0,50,250] })`)).codigo === 'DADOS_INVALIDOS' && trabalhos.length === 2, 'IPC recusa bytes crus e dados inválidos sem imprimir');
  await new Promise((r) => impressora.close(r)); // impressora desligada: a porta recusa conexão
  const imp3 = await ev(`window.mercadinho.perifericos.imprimirComprovante({ comprovante: ${JSON.stringify(COMPROVANTE)}, reimpressao: true, abrirGaveta: false })`);
  ok(imp3.ok === false && ['INDISPONIVEL', 'TEMPO_ESGOTADO'].includes(imp3.codigo), 'impressora fora do ar volta como falha explicada, sem exceção');
  await new Promise((r) => impressora.listen(PORTA_IMPRESSORA, '127.0.0.1', r));
  const imp4 = await ev(`window.mercadinho.perifericos.imprimirComprovante({ comprovante: ${JSON.stringify(COMPROVANTE)}, reimpressao: true, abrirGaveta: false })`);
  await espera(300);
  ok(imp4.ok === true && trabalhos.length === 3, 'impressora de volta: reimpressão funciona');
  ok((await ev(`window.mercadinho.perifericos.lerPeso()`)).codigo === 'NAO_CONFIGURADO', 'balança não configurada responde NAO_CONFIGURADO');
  ok(JSON.stringify(await ev(`Object.keys(window.mercadinho.sessao).sort()`)) === '["guardar","informarPerfil","ler","limpar"]', 'sessao expõe só ler/guardar/limpar e informarPerfil');
  ok((await ev(`window.mercadinho.sessao.guardar({token:'curto',expiraEm:'x'}).then(()=>'aceitou',e=>'rejeitou')`)) === 'rejeitou', 'IPC rejeita sessão em formato inválido');

  // credenciais inválidas
  await ev(preencher('email', 'ana@loja.test')); await ev(preencher('senha', 'errada'));
  await ev(`document.querySelector('form.entrada').requestSubmit()`);
  await ate(ev, `document.body.innerText.includes('E-mail ou senha inválidos')`, 'erro de credenciais');
  ok(true, 'credenciais inválidas mostram erro');

  // login válido
  await ev(preencher('senha', 'certa'));
  await ev(`document.querySelector('form.entrada').requestSubmit()`);
  await ate(ev, `document.body.innerText.includes('Ana Operadora')`, 'login');
  ok(true, 'login válido entra na área protegida (chamada /api roteada sem CORS)');
  ok(fs.existsSync(path.join(userData, 'sessao.bin')), 'sessão guardada em arquivo');
  ok(!fs.readFileSync(path.join(userData, 'sessao.bin')).toString('latin1').includes(TOKEN), 'arquivo não contém o token em texto puro');

  // reinício: recupera
  ws.close(); await parar();
  ({ ev, ws } = await iniciar());
  await ate(ev, `document.body.innerText.includes('Ana Operadora')`, 'recuperação');
  ok(true, 'após reiniciar, a sessão é recuperada depois de revalidada na API');

  // trocar operador
  await ev(clicar('Trocar operador'));
  await ate(ev, `document.body.innerText.includes('Informe o próximo operador')`, 'troca');
  ok(!(await ev(`document.body.innerText.includes('Ana Operadora')`)), 'troca de operador limpa a tela da sessão anterior');
  await esperarQue(() => revogado && !fs.existsSync(path.join(userData, 'sessao.bin')), 'logout no servidor e sessão apagada');
  ok(!fs.existsSync(path.join(userData, 'sessao.bin')), 'troca de operador apaga a sessão guardada');
  ok(revogado, 'sessão revogada no servidor');

  // reinício sem sessão
  ws.close(); await parar();
  ({ ev, ws } = await iniciar());
  await ate(ev, `!!document.querySelector('form.entrada')`, 'entrada');
  ok(!(await ev(`document.body.innerText.includes('Ana Operadora')`)), 'após logout e reinício, volta à tela de entrada');

  // sessão revogada guardada → 401 → entrada
  revogado = false;
  await ev(preencher('email', 'ana@loja.test')); await ev(preencher('senha', 'certa'));
  await ev(`document.querySelector('form.entrada').requestSubmit()`);
  await ate(ev, `document.body.innerText.includes('Ana Operadora')`, 'login 2');
  revogado = true; // servidor revoga por fora
  ws.close(); await parar();
  ({ ev, ws } = await iniciar());
  await ate(ev, `document.body.innerText.includes('expirou ou foi revogada')`, 'expirada');
  ok(true, 'sessão revogada no servidor pede nova autenticação ao reabrir');
  ok(!fs.existsSync(path.join(userData, 'sessao.bin')), 'sessão revogada é apagada do terminal');

  // acesso fora do esquema
  ok((await ev(`fetch('/api/v1/saude').then(r=>r.status)`)) === 200, 'fetch relativo /api funciona');
  ok((await ev(`fetch('/../../Windows/win.ini').then(r=>r.status)`)) === 404, 'path traversal devolve 404');
  const csp = await ev(`fetch('/index.html').then(r=>r.headers.get('content-security-policy'))`);
  ok(String(csp).includes("connect-src 'self'"), 'CSP aplicada à interface');
  ws.close(); await parar();
  console.log('\nAPI recebeu:\n' + log.join('\n'));
  ok(!log.some((l) => !l.includes('origin=-')), 'nenhuma chamada à API levou o Origin da interface');
} catch (e) {
  console.error('ERRO', e.message); process.exitCode = 1; try { proc.kill(); } catch { /* */ }
} finally {
  api.close(); try { fs.rmSync(userData, { recursive: true, force: true }); } catch { /* arquivo em uso */ }
  process.exit(process.exitCode ?? 0);
}
