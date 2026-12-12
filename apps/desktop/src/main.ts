import { consultarSaude } from '@mercadinho/contracts';
import { app, BrowserWindow, ipcMain, session } from 'electron';
import path from 'node:path';
import { CANAIS, resolverApiUrl } from './ipc';

const apiUrl = resolverApiUrl(process.env.MERCADINHO_API_URL);

// Interface empacotada localmente (extraResources) ou o build do Web em desenvolvimento.
const indexHtml = app.isPackaged
  ? path.join(process.resourcesPath, 'web', 'index.html')
  : path.join(__dirname, '..', '..', 'web', 'dist', 'index.html');

function criarJanela(): void {
  const janela = new BrowserWindow({
    width: 1280,
    height: 800,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      webSecurity: true,
    },
  });
  void janela.loadFile(indexHtml);
  // Bloqueia navegação e novas janelas fora da interface local.
  janela.webContents.on('will-navigate', (e) => e.preventDefault());
  janela.webContents.setWindowOpenHandler(() => ({ action: 'deny' }));
}

app.whenReady().then(() => {
  // Sem permissões de dispositivo para o renderer (câmera, geolocalização etc.).
  session.defaultSession.setPermissionRequestHandler((_wc, _perm, cb) => cb(false));
  ipcMain.handle(CANAIS.consultarSaude, () => consultarSaude(apiUrl));
  criarJanela();
  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) criarJanela();
  });
});

app.on('window-all-closed', () => {
  if (process.platform !== 'darwin') app.quit();
});
