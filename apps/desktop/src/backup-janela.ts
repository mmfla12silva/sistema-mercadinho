/** Janela "Backup e restauração" e a ponte dela com o serviço. Os caminhos só vêm das caixas do sistema. */
import { join, parse } from 'node:path';
import { app, dialog, ipcMain } from 'electron';
import { janela } from './assistente';
import { HTML_BACKUP } from './assistente-html';
import type { restaurarEmBancoNovo } from './backup-banco';
import type { ServicoDeBackup } from './backup-servico';

let aberta: Promise<void> | null = null;
let trazer: (() => void) | null = null;

export function textoDaSituacao(s: ReturnType<ServicoDeBackup['situacao']>, discoDoSistema: string): string {
  if (!s.pasta) return 'O backup ainda não está configurado.';
  const quando = s.ultimoOk ? new Date(s.ultimoOk).toLocaleString('pt-BR') : 'nenhuma ainda';
  return [
    `Pasta: ${s.pasta}`,
    `Última cópia: ${quando}`,
    ...(s.ultimaFalha ? [`✖ A última tentativa falhou: ${s.ultimaFalha}`] : []),
    ...(parse(s.pasta).root.toUpperCase().startsWith(discoDoSistema.toUpperCase())
      ? ['⚠ A pasta está no mesmo disco do sistema: se o disco falhar, a cópia se perde junto.']
      : []),
  ].join('\n');
}

export function abrirJanelaDeBackup(deps: {
  servico: ServicoDeBackup;
  restaurar: (arquivo: string, frase: string, senhaAdmin: string) => ReturnType<typeof restaurarEmBancoNovo>;
  /** Pergunta se o sistema deve passar a usar o banco restaurado e, se sim, troca e reinicia a API. */
  adotar: (banco: string) => Promise<boolean>;
}): Promise<void> {
  if (aberta) {
    trazer?.();
    return aberta;
  }
  const tela = janela(HTML_BACKUP, 900, join(app.getAppPath(), 'dist', 'preload-backup.js'));
  trazer = () => tela.focus();
  let pasta = '';
  let arquivo = '';
  let ocupado = false;
  const estado = () => textoDaSituacao(deps.servico.situacao(), process.env.SystemDrive ?? 'C:');

  async function atender(acao: string, dados: Record<string, string>) {
    if (acao === 'estado') return { estado: estado() };
    if (acao === 'escolherPasta') {
      const r = await dialog.showOpenDialog(tela, { title: 'Pasta das cópias', properties: ['openDirectory', 'createDirectory'] });
      pasta = r.filePaths[0] ?? pasta;
      return { caminho: pasta || undefined };
    }
    if (acao === 'escolherArquivo') {
      const r = await dialog.showOpenDialog(tela, { title: 'Cópia a restaurar', properties: ['openFile'], filters: [{ name: 'Backup do Mercadinho', extensions: ['mbk'] }] });
      arquivo = r.filePaths[0] ?? arquivo;
      return { caminho: arquivo || undefined };
    }
    if (acao === 'configurar') {
      if (!pasta) throw new Error('Escolha a pasta das cópias.');
      deps.servico.configurar(pasta, dados.frase ?? '');
      await deps.servico.executar();
      return { mensagem: 'Backup configurado e primeira cópia gravada.' };
    }
    if (acao === 'agora') {
      await deps.servico.executar();
      return { mensagem: 'Cópia gravada.' };
    }
    if (acao === 'restaurar') {
      if (!arquivo) throw new Error('Escolha o arquivo da cópia.');
      if (!dados.senhaPostgres) throw new Error('Informe a senha do administrador do PostgreSQL.');
      const r = await deps.restaurar(arquivo, dados.frase ?? '', dados.senhaPostgres);
      if (r.diferencas.length) throw new Error(`As contagens não conferem em: ${r.diferencas.join(', ')}. O banco ${r.banco} ficou criado para análise.`);
      const registros = Object.values(r.contagens).reduce((a, b) => a + b, 0);
      const resumo = `Restaurado e conferido no banco ${r.banco}: ${Object.keys(r.contagens).length} tabelas, ${registros} registros.`;
      return { mensagem: (await deps.adotar(r.banco)) ? `${resumo} O sistema passou a usá-lo.` : `${resumo} O sistema continua no banco anterior.` };
    }
    throw new Error('Pedido desconhecido.');
  }

  ipcMain.handle('backup:pedir', async (evento, acao: string, dados: unknown) => {
    if (evento.sender !== tela.webContents) return { erro: 'Chamada não autorizada.' };
    if (ocupado) return { erro: 'Aguarde a operação anterior terminar.' };
    ocupado = true;
    try {
      const r = await atender(acao, (dados ?? {}) as Record<string, string>);
      return { estado: estado(), ...r };
    } catch (erro) {
      return { erro: erro instanceof Error ? erro.message : 'Não foi possível concluir.', estado: estado() };
    } finally {
      ocupado = false;
    }
  });
  aberta = new Promise((resolve) => {
    tela.once('closed', () => {
      ipcMain.removeHandler('backup:pedir');
      aberta = null;
      trazer = null;
      resolve();
    });
  });
  return aberta;
}
