import type { SaudeResposta } from '@mercadinho/contracts';

declare global {
  interface Window {
    /** Exposto pelo preload do Desktop (IPC restrito). Ausente na Web/PWA. */
    mercadinho?: { consultarSaude: () => Promise<SaudeResposta> };
  }
}
