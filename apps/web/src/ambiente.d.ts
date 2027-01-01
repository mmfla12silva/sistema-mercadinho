import type { ComprovanteDados, ResultadoPeriferico, SaudeResposta, SessaoResposta, StatusPerifericos } from '@mercadinho/contracts';

/** Sessão do terminal guardada cifrada; `sessao` é a última resposta de /auth/sessao aceita pela API. */
interface SessaoGuardadaDesktop {
  token: string;
  expiraEm: string;
  sessao?: SessaoResposta;
}

declare global {
  interface Window {
    /** Exposto pelo preload do Desktop (IPC restrito). Ausente na Web/PWA. */
    mercadinho?: {
      consultarSaude: () => Promise<SaudeResposta>;
      /** Sessão do operador guardada cifrada pelo Desktop; um único registro por terminal. */
      sessao: {
        ler: () => Promise<SessaoGuardadaDesktop | null>;
        guardar: (sessao: SessaoGuardadaDesktop) => Promise<boolean>;
        limpar: () => Promise<void>;
        /** Diz ao Desktop o perfil em uso, para o menu Sistema. Ausente em versões anteriores do aplicativo. */
        informarPerfil?: (perfil: string | null) => Promise<void>;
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
