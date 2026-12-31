import type { MenuItemConstructorOptions } from 'electron';
import { join } from 'node:path';
import type { ResultadoReinicio } from './controle-api';

/** Menu nativo do aplicativo, com o menu Sistema da API local (#142). Substitui o menu padrão do Electron. */
export function modeloDoMenu(o: {
  /** Motivo para os atalhos locais ficarem desativados; nulo quando a API embutida está em uso. */
  indisponivel: string | null;
  reiniciando: boolean;
  desenvolvimento: boolean;
  abrirConfiguracao: () => void;
  verLogs: () => void;
  reiniciar: () => void;
  backup: () => void;
}): MenuItemConstructorOptions[] {
  const local = !o.indisponivel;
  return [
    {
      label: 'Sistema',
      submenu: [
        { label: 'Abrir configurações', enabled: local, click: o.abrirConfiguracao },
        { label: 'Ver logs', enabled: local, click: o.verLogs },
        { label: o.reiniciando ? 'Reiniciando a API local…' : 'Reiniciar API local', enabled: local && !o.reiniciando, click: o.reiniciar },
        { label: 'Backup e restauração…', enabled: local, click: o.backup },
        ...(o.indisponivel ? [{ label: o.indisponivel, enabled: false }] : []),
        { type: 'separator' },
        { label: 'Sair', role: 'quit' },
      ],
    },
    {
      label: 'Editar',
      submenu: [
        { label: 'Desfazer', role: 'undo' },
        { label: 'Refazer', role: 'redo' },
        { type: 'separator' },
        { label: 'Recortar', role: 'cut' },
        { label: 'Copiar', role: 'copy' },
        { label: 'Colar', role: 'paste' },
        { label: 'Selecionar tudo', role: 'selectAll' },
      ],
    },
    {
      label: 'Exibir',
      submenu: [
        { label: 'Aumentar zoom', role: 'zoomIn' },
        { label: 'Diminuir zoom', role: 'zoomOut' },
        { label: 'Tamanho padrão', role: 'resetZoom' },
        { label: 'Tela cheia', role: 'togglefullscreen' },
        ...(o.desenvolvimento
          ? ([{ label: 'Recarregar', role: 'reload' }, { label: 'Ferramentas de desenvolvedor', role: 'toggleDevTools' }] as MenuItemConstructorOptions[])
          : []),
      ],
    },
  ];
}

/** Ações do menu. Os caminhos são fixos do terminal; a interface não participa (não há canal IPC para isto). */
export function criarAcoesDoSistema(deps: {
  pasta: string;
  garantirConfiguracao: () => string;
  existe: (arquivo: string) => boolean;
  /** Como `shell.openPath`: devolve a mensagem de erro, ou vazio. */
  abrir: (arquivo: string) => Promise<string>;
  avisar: (mensagem: string) => Promise<void>;
  confirmar: (mensagem: string) => Promise<boolean>;
  reiniciarApi: () => Promise<ResultadoReinicio>;
  aoMudarEstado: (reiniciando: boolean) => void;
}) {
  let emAndamento = false;

  async function abrirArquivo(arquivo: string) {
    if (await deps.abrir(arquivo)) await deps.avisar(`Não foi possível abrir o arquivo. Abra pela pasta:\n${deps.pasta}`);
  }

  return {
    async abrirConfiguracao() {
      await abrirArquivo(deps.garantirConfiguracao());
    },
    async verLogs() {
      const log = join(deps.pasta, 'api-local.log');
      if (!deps.existe(log)) await deps.avisar(`Ainda não há registro da API local. Ele aparece na pasta:\n${deps.pasta}`);
      else await abrirArquivo(log);
    },
    async reiniciar(pergunta = 'Reiniciar a API local?\n\nO sistema fica indisponível por até 2 minutos. Conclua a venda em andamento antes.') {
      if (emAndamento) return;
      emAndamento = true;
      try {
        if (!(await deps.confirmar(pergunta))) return;
        deps.aoMudarEstado(true);
        try {
          await deps.reiniciarApi();
        } finally {
          deps.aoMudarEstado(false);
        }
      } catch (erro) {
        await deps.avisar(erro instanceof Error ? erro.message : 'Falha ao reiniciar a API local.');
      } finally {
        emAndamento = false;
      }
    },
  };
}
