import type { SaudeResposta } from '@mercadinho/contracts';

declare global {
  interface Window {
    /** Exposto pelo preload do Desktop (IPC restrito). Ausente na Web/PWA. */
    mercadinho?: {
      consultarSaude: () => Promise<SaudeResposta>;
      /** Sessão do operador guardada cifrada pelo Desktop; um único registro por terminal. */
      sessao: {
        ler: () => Promise<{ token: string; expiraEm: string } | null>;
        guardar: (sessao: { token: string; expiraEm: string }) => Promise<boolean>;
        limpar: () => Promise<void>;
      };
    };
  }
}
