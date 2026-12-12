import type { ComprovanteDados, ResultadoPeriferico, SaudeResposta, StatusPerifericos } from '@mercadinho/contracts';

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
      /** Periféricos do caixa (DESK-02). Falha de equipamento volta como resultado, nunca derruba a venda. */
      perifericos: {
        status: () => Promise<StatusPerifericos>;
        imprimirComprovante: (pedido: {
          comprovante: ComprovanteDados;
          reimpressao: boolean;
          abrirGaveta: boolean;
        }) => Promise<ResultadoPeriferico>;
        imprimirTeste: () => Promise<ResultadoPeriferico>;
        abrirGaveta: () => Promise<ResultadoPeriferico>;
        lerPeso: () => Promise<ResultadoPeriferico<number>>;
      };
    };
  }
}
