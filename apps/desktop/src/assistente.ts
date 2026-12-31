/** Janelas da primeira execução e o `psql` do PostgreSQL instalado. */
import { spawn } from 'node:child_process';
import { existsSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { app, BrowserWindow, ipcMain } from 'electron';
import { HTML_CONFIGURACAO, HTML_INICIANDO } from './assistente-html';
import { gravarConfiguracao, provisionar, validarPedido, type ExecutarPsql } from './provisionar';

/** O psql da versão mais nova instalada; o instalador do PostgreSQL não o põe no PATH. */
function localizarPsql(): string {
  const raiz = join(process.env.ProgramFiles ?? 'C:\\Program Files', 'PostgreSQL');
  const versoes = existsSync(raiz) ? readdirSync(raiz).sort((a, b) => Number(b) - Number(a)) : [];
  const achado = versoes.map((v) => join(raiz, v, 'bin', 'psql.exe')).find((p) => existsSync(p));
  if (!achado) throw new Error('PostgreSQL não encontrado. Instale o PostgreSQL 16 ou superior e tente de novo.');
  return achado;
}

/** SQL pela entrada e senha pelo ambiente: nada sensível na linha de comando. */
const executarPsql: ExecutarPsql = (c) =>
  new Promise((resolve, reject) => {
    const filho = spawn(localizarPsql(), ['-X', '-w', '-At', '-v', 'ON_ERROR_STOP=1', '-h', '127.0.0.1', '-p', String(c.porta),
      '-U', c.usuario, '-d', c.banco, '-f', '-'], {
      env: { SystemRoot: process.env.SystemRoot, PGPASSWORD: c.senha, PGCONNECT_TIMEOUT: '5', PGCLIENTENCODING: 'UTF8' },
      windowsHide: true,
    });
    let saida = '';
    let erro = '';
    filho.stdout.setEncoding('utf8').on('data', (t: string) => (saida += t));
    filho.stderr.setEncoding('utf8').on('data', (t: string) => (erro += t));
    filho.stdin.on('error', () => { /* o psql pode sair antes de ler */ });
    filho.once('error', reject);
    filho.once('close', (codigo) => resolve({ codigo: codigo ?? 1, saida, erro }));
    filho.stdin.end(`${c.sql};\n`);
  });

function janela(html: string, altura: number, preload?: string): BrowserWindow {
  const nova = new BrowserWindow({
    width: 520,
    height: altura,
    autoHideMenuBar: true,
    title: 'Sistema Mercadinho',
    webPreferences: { preload, contextIsolation: true, nodeIntegration: false, sandbox: true },
  });
  nova.setMenu(null);
  nova.webContents.on('will-navigate', (e) => e.preventDefault());
  nova.webContents.setWindowOpenHandler(() => ({ action: 'deny' }));
  void nova.loadURL(`data:text/html;charset=utf-8,${encodeURIComponent(html)}`);
  return nova;
}

export const mostrarInicializacao = () => janela(HTML_INICIANDO, 220);

/** Resolve `true` quando o banco foi criado e a configuração gravada; `false` se a pessoa fechou a janela. */
export function assistirConfiguracao(pasta: string): Promise<boolean> {
  const tela = janela(HTML_CONFIGURACAO, 860, join(app.getAppPath(), 'dist', 'preload-assistente.js'));
  return new Promise((resolve) => {
    let pronto = false;
    let ocupado = false;
    ipcMain.handle('assistente:configurar', async (evento, dados: unknown) => {
      if (evento.sender !== tela.webContents) return 'Chamada não autorizada.';
      if (ocupado) return 'Aguarde a tentativa anterior terminar.';
      ocupado = true;
      try {
        const pedido = validarPedido(dados);
        const { senhaBanco } = await provisionar(pedido, executarPsql);
        gravarConfiguracao(pasta, pedido, senhaBanco);
        pronto = true;
        setImmediate(() => tela.close());
        return null;
      } catch (erro) {
        return erro instanceof Error ? erro.message : 'Não foi possível criar o banco.';
      } finally {
        ocupado = false;
      }
    });
    tela.once('closed', () => {
      ipcMain.removeHandler('assistente:configurar');
      resolve(pronto);
    });
  });
}
