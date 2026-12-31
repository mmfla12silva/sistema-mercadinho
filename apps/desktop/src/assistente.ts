/** Janelas da primeira execução e o `psql` do PostgreSQL instalado. */
import { join } from 'node:path';
import { app, BrowserWindow, ipcMain, screen } from 'electron';
import { HTML_CONFIGURACAO, HTML_INICIANDO } from './assistente-html';
import { executarPsql } from './assistente-psql';
import { gravarConfiguracao, provisionar, validarPedido } from './provisionar';

export function janela(html: string, altura: number, preload?: string): BrowserWindow {
  const nova = new BrowserWindow({
    width: 520,
    height: Math.min(altura, screen.getPrimaryDisplay().workAreaSize.height),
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
