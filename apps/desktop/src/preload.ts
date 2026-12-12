import { contextBridge, ipcRenderer } from 'electron';
import { CANAIS } from './ipc';

// Superfície mínima exposta ao renderer: nenhuma API do Node, apenas operações nomeadas.
contextBridge.exposeInMainWorld('mercadinho', {
  consultarSaude: () => ipcRenderer.invoke(CANAIS.consultarSaude),
});
