import { contextBridge, ipcRenderer } from 'electron';
import { CANAIS } from './ipc';

// Superfície mínima exposta ao renderer: nenhuma API do Node, apenas operações nomeadas.
// A validação e a autorização de cada uma ficam no processo principal (main.ts).
contextBridge.exposeInMainWorld('mercadinho', {
  consultarSaude: () => ipcRenderer.invoke(CANAIS.consultarSaude),
  sessao: {
    ler: () => ipcRenderer.invoke(CANAIS.sessaoLer),
    guardar: (sessao: { token: string; expiraEm: string }) => ipcRenderer.invoke(CANAIS.sessaoGuardar, sessao),
    limpar: () => ipcRenderer.invoke(CANAIS.sessaoLimpar),
  },
});
