import { consultarSaude } from '@mercadinho/contracts';
import { app, BrowserWindow, dialog, ipcMain, net, protocol, safeStorage, session, type IpcMainInvokeEvent } from 'electron';
import fs from 'node:fs';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { iniciarApiLocal } from './api-local';
import { arquivoDaInterface } from './arquivos';
import { criarCofreDeSessao } from './cofre';
import {
  CABECALHOS_NAO_ENCAMINHADOS,
  CANAIS,
  CSP,
  ESQUEMA,
  HOST_INTERFACE,
  ORIGEM_INTERFACE,
  escolherApiUrl,
  origemConfiavel,
  urlDaApi,
  validarPedidoImpressao,
  validarSessaoGuardada,
} from './ipc';
import { lerConfigPerifericos } from './perifericos/config';
import { criarPerifericos } from './perifericos/servico';

// Interface empacotada localmente (extraResources) ou o build do Web em desenvolvimento.
const raizInterface = app.isPackaged
  ? path.join(process.resourcesPath, 'web')
  : path.join(__dirname, '..', '..', 'web', 'dist');

/** config.json da pasta de dados do aplicativo do terminal; ausente ou ilegível, vale o padrão. */
function lerConfig(): unknown {
  try {
    return JSON.parse(fs.readFileSync(path.join(app.getPath('userData'), 'config.json'), 'utf8'));
  } catch {
    return undefined;
  }
}

// O esquema próprio dá à interface uma origem estável (https-like) e permite encaminhar /api/ para a API
// sem CORS e sem abrir file: ou http: no renderer. Precisa ser registrado antes do app ficar pronto.
protocol.registerSchemesAsPrivileged([
  { scheme: ESQUEMA, privileges: { standard: true, secure: true, supportFetchAPI: true } },
]);

let janelaPrincipal: BrowserWindow | null = null;

function respostaSegura(resposta: Response): Response {
  const cabecalhos = new Headers(resposta.headers);
  cabecalhos.set('Content-Security-Policy', CSP);
  cabecalhos.set('X-Content-Type-Options', 'nosniff');
  return new Response(resposta.body, { status: resposta.status, statusText: resposta.statusText, headers: cabecalhos });
}

function registrarInterface(apiUrl: string): void {
  protocol.handle(ESQUEMA, async (requisicao) => {
    const url = new URL(requisicao.url);
    if (url.host !== HOST_INTERFACE) return new Response(null, { status: 404 });

    const destinoApi = urlDaApi(requisicao.url, apiUrl);
    if (destinoApi) {
      const cabecalhos = new Headers(requisicao.headers);
      for (const nome of CABECALHOS_NAO_ENCAMINHADOS) cabecalhos.delete(nome);
      const comCorpo = requisicao.method !== 'GET' && requisicao.method !== 'HEAD';
      try {
        const resposta = await net.fetch(destinoApi, {
          method: requisicao.method,
          headers: cabecalhos,
          body: comCorpo ? requisicao.body : undefined,
          ...(comCorpo ? { duplex: 'half' } : {}),
          bypassCustomProtocolHandlers: true,
        } as RequestInit);
        return respostaSegura(resposta);
      } catch {
        // API fora do ar ou sem rede: o renderer trata como falha de rede (modo offline).
        return Response.error();
      }
    }

    const arquivo = arquivoDaInterface(raizInterface, url.pathname);
    if (!arquivo || !fs.existsSync(arquivo) || !fs.statSync(arquivo).isFile()) {
      return respostaSegura(new Response('Não encontrado', { status: 404 }));
    }
    return respostaSegura(await net.fetch(pathToFileURL(arquivo).toString(), { bypassCustomProtocolHandlers: true }));
  });
}

function criarJanela(): void {
  const janela = new BrowserWindow({
    width: 1280,
    height: 800,
    show: false,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      webSecurity: true,
      webviewTag: false,
      allowRunningInsecureContent: false,
    },
  });
  janelaPrincipal = janela;
  janela.once('ready-to-show', () => janela.show());
  janela.on('closed', () => {
    janelaPrincipal = null;
  });
  void janela.loadURL(`${ORIGEM_INTERFACE}/index.html`);
  // Bloqueia navegação e novas janelas fora da interface local.
  janela.webContents.on('will-navigate', (e, destino) => {
    if (!origemConfiavel(destino)) e.preventDefault();
  });
  janela.webContents.setWindowOpenHandler(() => ({ action: 'deny' }));
}

/** Só aceita chamadas vindas da interface empacotada, no quadro principal. */
function confiavel(evento: IpcMainInvokeEvent): boolean {
  return origemConfiavel(evento.senderFrame?.url) && evento.senderFrame === evento.sender.mainFrame;
}

function registrarIpc(apiUrl: string, config: unknown): void {
  const perifericos = criarPerifericos(lerConfigPerifericos(config));
  const cofre = criarCofreDeSessao(path.join(app.getPath('userData'), 'sessao.bin'), {
    disponivel: () => safeStorage.isEncryptionAvailable(),
    cifrar: (texto) => safeStorage.encryptString(texto),
    decifrar: (dados) => safeStorage.decryptString(dados),
  });
  const negar = (): never => {
    throw new Error('Chamada IPC não autorizada');
  };

  ipcMain.handle(CANAIS.consultarSaude, (e) => (confiavel(e) ? consultarSaude(apiUrl) : negar()));
  ipcMain.handle(CANAIS.sessaoLer, (e) => (confiavel(e) ? cofre.ler() : negar()));
  ipcMain.handle(CANAIS.sessaoGuardar, (e, valor: unknown) => {
    if (!confiavel(e)) return negar();
    const sessao = validarSessaoGuardada(valor);
    if (!sessao) throw new Error('Sessão inválida');
    return cofre.guardar(sessao);
  });
  ipcMain.handle(CANAIS.sessaoLimpar, (e) => (confiavel(e) ? cofre.limpar() : negar()));

  // Periféricos: a venda já foi registrada pela API; cada operação devolve um resultado e nunca derruba a venda.
  ipcMain.handle(CANAIS.perifericosStatus, (e) => (confiavel(e) ? perifericos.status() : negar()));
  ipcMain.handle(CANAIS.imprimirComprovante, (e, valor: unknown) => {
    if (!confiavel(e)) return negar();
    const pedido = validarPedidoImpressao(valor);
    if (!pedido) return { ok: false, codigo: 'DADOS_INVALIDOS', mensagem: 'Dados do comprovante inválidos.' };
    return perifericos.imprimirComprovante(pedido.comprovante, { reimpressao: pedido.reimpressao, abrirGaveta: pedido.abrirGaveta });
  });
  ipcMain.handle(CANAIS.imprimirTeste, (e) => (confiavel(e) ? perifericos.imprimirTeste() : negar()));
  ipcMain.handle(CANAIS.abrirGaveta, (e) => (confiavel(e) ? perifericos.abrirGaveta() : negar()));
  ipcMain.handle(CANAIS.lerPeso, (e) => (confiavel(e) ? perifericos.lerPeso() : negar()));
}

// Uma instância por terminal: a segunda abertura só traz a janela existente para a frente.
if (!app.requestSingleInstanceLock()) {
  app.quit();
} else {
  app.on('second-instance', () => {
    if (janelaPrincipal) {
      if (janelaPrincipal.isMinimized()) janelaPrincipal.restore();
      janelaPrincipal.focus();
    }
  });

  let apiLocal: ReturnType<typeof iniciarApiLocal> | undefined;
  app.on('before-quit', (evento) => {
    if (!apiLocal) return;
    evento.preventDefault();
    const processo = apiLocal;
    void processo.parar().finally(() => {
      apiLocal = undefined;
      app.quit();
    });
  });

  void app.whenReady().then(async () => {
    const config = lerConfig();
    const dados = app.getPath('userData');
    const pacote = path.join(process.resourcesPath, 'api-local');
    const externa = process.env.MERCADINHO_API_URL ||
      (config && typeof config === 'object' && 'apiUrl' in config && config.apiUrl);
    let apiUrl = escolherApiUrl(process.env.MERCADINHO_API_URL, config);
    if (app.isPackaged && process.platform === 'win32' && !externa && fs.existsSync(pacote)) {
      fs.mkdirSync(dados, { recursive: true });
      apiLocal = iniciarApiLocal(pacote, dados);
      apiUrl = await apiLocal.aguardar();
    }
    // Sem permissões de dispositivo para o renderer (câmera, geolocalização etc.).
    session.defaultSession.setPermissionRequestHandler((_wc, _perm, cb) => cb(false));
    session.defaultSession.setPermissionCheckHandler(() => false);
    registrarInterface(apiUrl);
    registrarIpc(apiUrl, config);
    criarJanela();
    app.on('activate', () => {
      if (BrowserWindow.getAllWindows().length === 0) criarJanela();
    });
  }).catch((erro: unknown) => {
    const mensagem = erro instanceof SyntaxError ? 'O arquivo api-local.json contém JSON inválido.' :
      'Confira a configuração da API e se o serviço PostgreSQL está em execução.';
    dialog.showErrorBox('Sistema Mercadinho — falha ao iniciar', mensagem + '\n\nPasta de configuração e log:\n' + app.getPath('userData'));
    app.quit();
  });

  app.on('window-all-closed', () => {
    if (process.platform !== 'darwin') app.quit();
  });
}
