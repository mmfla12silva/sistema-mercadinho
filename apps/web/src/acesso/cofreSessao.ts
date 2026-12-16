import type { SessaoResposta } from '@mercadinho/contracts';

/** Sessão guardada; `sessao` é a última resposta de /auth/sessao aceita pela API. */
export interface SessaoGuardada {
  token: string;
  expiraEm: string;
  sessao?: SessaoResposta;
}

export interface CofreSessao {
  ler: () => Promise<SessaoGuardada | null>;
  guardar: (sessao: SessaoGuardada) => Promise<boolean | void>;
  limpar: () => Promise<void>;
}

const CHAVE = 'mercadinho.sessao';

/**
 * Cofre da Web/PWA (decisão padrão da loja): a sessão sobrevive ao F5 na mesma aba e acaba ao fechar a aba
 * (`sessionStorage`). Não é compartilhada entre abas nem fica no aparelho depois de fechado. A API revalida o token a
 * cada reabertura; token vencido é descartado aqui mesmo, sem consultar a rede.
 */
function cofreDaAba(): CofreSessao | null {
  let armazem: Storage;
  try {
    armazem = window.sessionStorage;
    if (!armazem) return null;
  } catch {
    return null; // navegador com o armazenamento bloqueado: a sessão fica só em memória
  }
  return {
    ler: async () => {
      try {
        const bruto = armazem.getItem(CHAVE);
        if (!bruto) return null;
        const guardada = JSON.parse(bruto) as SessaoGuardada;
        if (typeof guardada.token !== 'string' || !guardada.token || Number.isNaN(Date.parse(guardada.expiraEm)) || Date.parse(guardada.expiraEm) <= Date.now()) {
          armazem.removeItem(CHAVE);
          return null;
        }
        return guardada;
      } catch {
        armazem.removeItem(CHAVE);
        return null;
      }
    },
    guardar: async (sessao) => {
      try {
        armazem.setItem(CHAVE, JSON.stringify(sessao));
        return true;
      } catch {
        return false;
      }
    },
    limpar: async () => {
      try {
        armazem.removeItem(CHAVE);
      } catch {
        /* sem armazenamento: nada a limpar */
      }
    },
  };
}

/** No Desktop, o cofre cifrado do terminal; na Web/PWA, o da aba. Nulo quando nenhum está disponível. */
export function cofreDeSessao(): CofreSessao | null {
  return window.mercadinho?.sessao ?? cofreDaAba();
}
