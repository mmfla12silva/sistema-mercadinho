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
    informarPerfil: (perfil: string | null) => ipcRenderer.invoke(CANAIS.informarPerfil, perfil),
  },
  // Periféricos do caixa (DESK-02): operações nomeadas; formato e limites são validados no processo principal.
  perifericos: {
    status: () => ipcRenderer.invoke(CANAIS.perifericosStatus),
    imprimirComprovante: (pedido: unknown) => ipcRenderer.invoke(CANAIS.imprimirComprovante, pedido),
    imprimirTeste: () => ipcRenderer.invoke(CANAIS.imprimirTeste),
    abrirGaveta: () => ipcRenderer.invoke(CANAIS.abrirGaveta),
    lerPeso: () => ipcRenderer.invoke(CANAIS.lerPeso),
  },
});
