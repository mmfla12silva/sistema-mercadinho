import { consultarSaude } from '@mercadinho/contracts';
import { app, BrowserWindow, dialog, ipcMain, Menu, net, protocol, safeStorage, session, shell, type IpcMainInvokeEvent, type MessageBoxOptions } from 'electron';
import fs from 'node:fs';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { garantirConfiguracao, iniciarApiLocal, lerConfiguracao } from './api-local';
import { arquivoDaInterface } from './arquivos';
import { fazerBackup, restaurarEmBancoNovo, type Conexao } from './backup-banco';
import { identificarPacote } from './backup';
import { abrirJanelaDeBackup } from './backup-janela';
import { criarServicoDeBackup } from './backup-servico';
import { assistirConfiguracao, mostrarInicializacao } from './assistente';
import { criarCofreDeSessao } from './cofre';
import { criarControleApi } from './controle-api';
import { apagarSenhaInicial, explicarFalha, precisaConfigurar, trocarBanco } from './provisionar';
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
import { criarAcoesDoSistema, criarRestricao, modeloDoMenu } from './sistema';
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

/** `obterApi` devolve nulo enquanto a API local está parada; a porta muda a cada reinício. */
function registrarInterface(obterApi: () => string | null): void {
  protocol.handle(ESQUEMA, async (requisicao) => {
    const url = new URL(requisicao.url);
    if (url.host !== HOST_INTERFACE) return new Response(null, { status: 404 });

    const apiUrl = obterApi();
    const destinoApi = urlDaApi(requisicao.url, apiUrl ?? '');
    if (destinoApi) {
      if (apiUrl === null) return Response.error();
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

function registrarIpc(obterApi: () => string | null, config: unknown, restricao: ReturnType<typeof criarRestricao>): void {
  const perifericos = criarPerifericos(lerConfigPerifericos(config));
  const cofre = criarCofreDeSessao(path.join(app.getPath('userData'), 'sessao.bin'), {
    disponivel: () => safeStorage.isEncryptionAvailable(),
    cifrar: (texto) => safeStorage.encryptString(texto),
    decifrar: (dados) => safeStorage.decryptString(dados),
  });
  const negar = (): never => {
    throw new Error('Chamada IPC não autorizada');
  };

  ipcMain.handle(CANAIS.consultarSaude, (e) => {
    if (!confiavel(e)) return negar();
    const apiUrl = obterApi();
    if (apiUrl === null) {
      restricao.informarApi(false);
      throw new Error('A API local está parada.');
    }
    // o resultado também diz ao menu se há como entrar no sistema
    return consultarSaude(apiUrl).then(
      (saude) => {
        restricao.informarApi(saude.banco === 'UP');
        return saude;
      },
      (erro: unknown) => {
        restricao.informarApi(false);
        throw erro;
      },
    );
  });
  ipcMain.handle(CANAIS.informarPerfil, (e, valor: unknown) => (confiavel(e) ? restricao.informarPerfil(valor) : negar()));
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

  let apiLocal: ReturnType<typeof criarControleApi> | undefined;
  let preparando = false;
  app.on('before-quit', (evento) => {
    if (!apiLocal) return;
    evento.preventDefault();
    const controle = apiLocal;
    void controle.parar().finally(() => {
      apiLocal = undefined;
      app.quit();
    });
  });

  const titulo = 'Sistema Mercadinho';
  const caixaDeMensagem = (opcoes: MessageBoxOptions) =>
    janelaPrincipal ? dialog.showMessageBox(janelaPrincipal, opcoes) : dialog.showMessageBox(opcoes);
  const avisar = async (mensagem: string) => {
    await caixaDeMensagem({ type: 'warning', title: titulo, message: mensagem, buttons: ['OK'] });
  };
  const confirmar = async (mensagem: string) =>
    (await caixaDeMensagem({ type: 'question', title: titulo, message: mensagem, buttons: ['Reiniciar', 'Cancelar'], defaultId: 1, cancelId: 1 })).response === 0;

  /** Cria o controle da API embutida e o menu Sistema que o opera. */
  function montarSistema(pacote: string, dados: string, local: boolean, motivo: string) {
    let reiniciando = false;
    let jaEsteveNoAr = false;
    const controle = local
      ? criarControleApi({
          preparar: () => {
            const env = lerConfiguracao(dados);
            return () => iniciarApiLocal(pacote, dados, env);
          },
          aoCair: () => void acoes.reiniciar('A API local parou de responder. Reiniciar agora?\n\nO registro da falha fica em Sistema > Ver logs.'),
        })
      : undefined;
    const conexao = (): Conexao => {
      const env = lerConfiguracao(dados);
      const [, porta, banco] = /:(\d+)\/(\w+)$/.exec(env.DB_URL!)!;
      return { porta: Number(porta), banco: banco!, usuario: env.DB_USER!, senha: env.DB_PASSWORD! };
    };
    const backup = criarServicoDeBackup({
      dados,
      versao: identificarPacote(app.getVersion(), path.join(pacote, 'mercadinho-api.jar')),
      agora: () => new Date(),
      cifra: {
        disponivel: () => safeStorage.isEncryptionAvailable(),
        cifrar: (texto) => safeStorage.encryptString(texto),
        decifrar: (bytes) => safeStorage.decryptString(bytes),
      },
      fazer: (pasta, frase, versao, agora) => fazerBackup(conexao(), pasta, frase, versao, agora),
    });
    const abrirBackup = () => abrirJanelaDeBackup({
      servico: backup,
      restaurar: (arquivo, frase, senhaAdmin) => restaurarEmBancoNovo(arquivo, frase, conexao(), senhaAdmin, dados, new Date()),
      adotar: async (banco) => {
        const r = await caixaDeMensagem({
          type: 'question', title: titulo, buttons: ['Usar a cópia restaurada', 'Manter o banco atual'], defaultId: 1, cancelId: 1,
          message: `Passar a usar o banco restaurado (${banco})?\n\nO que foi registrado depois da cópia não aparece nele. O banco atual continua guardado no PostgreSQL.\n\nO sistema reinicia em até 2 minutos.`,
        });
        if (r.response !== 0) return false;
        trocarBanco(dados, banco);
        await controle!.reiniciar();
        janelaPrincipal?.webContents.reload();
        return true;
      },
    });
    const acoes = criarAcoesDoSistema({
      pasta: dados,
      garantirConfiguracao: () => garantirConfiguracao(dados),
      existe: fs.existsSync,
      abrir: (arquivo) => shell.openPath(arquivo),
      avisar,
      confirmar,
      reiniciarApi: async () => {
        const resultado = await controle!.reiniciar();
        // Aberta sem API, a interface ficou na tela de erro: recarrega uma única vez, quando a API sobe.
        if (resultado === 'ok' && !jaEsteveNoAr) {
          jaEsteveNoAr = true;
          janelaPrincipal?.webContents.reload();
        }
        return resultado;
      },
      aoMudarEstado: (valor) => {
        reiniciando = valor;
        restricao.informarReinicio(valor);
        janelaPrincipal?.setProgressBar(valor ? 2 : -1);
        montarMenu();
      },
    });
    const restricao = criarRestricao(() => montarMenu());
    function montarMenu() {
      Menu.setApplicationMenu(Menu.buildFromTemplate(modeloDoMenu({
        indisponivel: local ? null : motivo,
        reiniciando,
        desenvolvimento: !app.isPackaged,
        restrito: restricao.restrito(),
        abrirConfiguracao: () => void acoes.abrirConfiguracao(),
        verLogs: () => void acoes.verLogs(),
        reiniciar: () => void acoes.reiniciar(),
        backup: () => void abrirBackup(),
      })));
    }
    montarMenu();
    /** Antes de a API subir, que é quando as migrações de uma versão nova alteram o banco. */
    async function protegerAntesDeIniciar(): Promise<boolean> {
      if (!backup.configurado()) {
        const r = await caixaDeMensagem({
          type: 'warning', title: titulo, buttons: ['Configurar backup', 'Agora não'], defaultId: 0, cancelId: 1,
          message: 'O backup ainda não está configurado.\n\nSem ele, um disco com defeito ou uma atualização que falhe pode apagar vendas e estoque.',
        });
        if (r.response === 0) await abrirBackup();
        return true;
      }
      try {
        await backup.rodarSeNecessario();
        return true;
      } catch (erro) {
        const r = await caixaDeMensagem({
          type: 'warning', title: titulo, buttons: ['Sair', 'Continuar sem a cópia'], defaultId: 0, cancelId: 0,
          message: `Não foi possível fazer o backup antes de iniciar.\n\n${erro instanceof Error ? erro.message : ''}`,
        });
        return r.response === 1;
      }
    }
    /** Cópia diária com o sistema aberto; avisa uma falha no máximo uma vez por dia. */
    function agendarBackup() {
      let avisadoEm = '';
      setInterval(() => {
        void backup.rodarSeNecessario().catch(async (erro: unknown) => {
          const hoje = new Date().toDateString();
          if (avisadoEm === hoje) return;
          avisadoEm = hoje;
          await avisar(`O backup automático falhou.\n\n${erro instanceof Error ? erro.message : ''}\n\nUm Administrador confere em Sistema > Backup e restauração.`);
        });
      }, 3_600_000);
    }
    return { controle, restricao, marcarNoAr: () => (jaEsteveNoAr = true), protegerAntesDeIniciar, agendarBackup };
  }

  void app.whenReady().then(async () => {
    const config = lerConfig();
    const dados = app.getPath('userData');
    const pacote = path.join(process.resourcesPath, 'api-local');
    const externa = process.env.MERCADINHO_API_URL ||
      (config && typeof config === 'object' && 'apiUrl' in config && config.apiUrl);
    const urlFixa = escolherApiUrl(process.env.MERCADINHO_API_URL, config);
    const local = app.isPackaged && process.platform === 'win32' && !externa && fs.existsSync(pacote);
    const sistema = montarSistema(pacote, dados, local,
      externa ? 'API compartilhada: atalhos locais indisponíveis' : 'Sem API embutida: atalhos locais indisponíveis');
    apiLocal = sistema.controle;
    const controle = sistema.controle;
    const obterApi = controle ? () => controle.url() : () => urlFixa;
    // Sem permissões de dispositivo para o renderer (câmera, geolocalização etc.).
    session.defaultSession.setPermissionRequestHandler((_wc, _perm, cb) => cb(false));
    session.defaultSession.setPermissionCheckHandler(() => false);
    registrarInterface(obterApi);
    registrarIpc(obterApi, config, sistema.restricao);
    if (sistema.controle) {
      preparando = true;
      if (precisaConfigurar(dados) && !(await assistirConfiguracao(dados))) {
        app.quit();
        return;
      }
      // No primeiro uso o banco acabou de ser criado: não há o que copiar antes de subir a API.
      if (!(await sistema.protegerAntesDeIniciar())) {
        app.quit();
        return;
      }
      const inicializando = mostrarInicializacao();
      try {
        await sistema.controle.reiniciar();
        sistema.marcarNoAr();
        try {
          apagarSenhaInicial(dados);
        } catch {
          // Não impede o uso: a senha sai do arquivo na próxima abertura.
        }
        criarJanela();
        inicializando.destroy();
      } catch (erro) {
        inicializando.destroy();
        const registro = path.join(dados, 'api-local.log');
        const causa = explicarFalha(fs.existsSync(registro) ? fs.readFileSync(registro, 'utf8') : '');
        // A janela abre assim mesmo, para o menu Sistema permitir corrigir a configuração e tentar de novo.
        await avisar(`${causa ?? (erro instanceof Error ? erro.message : 'Falha ao iniciar a API local.')}\n\nCorrija em Sistema > Abrir configurações e use Sistema > Reiniciar API local.\n\nPasta: ${dados}`);
      }
    }
    if (!janelaPrincipal) criarJanela();
    preparando = false;
    if (sistema.controle) sistema.agendarBackup();
    app.on('activate', () => {
      if (BrowserWindow.getAllWindows().length === 0) criarJanela();
    });
  }).catch(() => {
    dialog.showErrorBox('Sistema Mercadinho — falha ao iniciar', 'Confira a configuração da API.\n\nPasta de configuração e log:\n' + app.getPath('userData'));
    app.quit();
  });

  app.on('window-all-closed', () => {
    // Durante a preparação não há janela principal: fechar o assistente não pode encerrar o que vem depois.
    if (!preparando && process.platform !== 'darwin') app.quit();
  });
}
