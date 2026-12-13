import { useEffect, useRef } from 'react';

/**
 * Vigia as respostas da API: um 401 numa chamada feita com o token da sessão atual (qualquer tela: PDV, caixa,
 * contagem, sincronização) significa sessão expirada ou revogada e leva à entrada, sem depender de cada tela tratar
 * o erro. 403 não passa por aqui: acesso negado mantém a sessão. A API continua sendo quem decide.
 *
 * O vigia é instalado uma vez, na montagem do aplicativo, e não por sessão: os clientes da API capturam o `fetch`
 * vigente ao serem criados, então ele precisa existir antes da primeira tela autenticada.
 */
export function useSessaoInvalida(tokenAtual: string | null, aoInvalidar: () => void) {
  const token = useRef(tokenAtual);
  token.current = tokenAtual;
  const aviso = useRef(aoInvalidar);
  aviso.current = aoInvalidar;
  useEffect(() => {
    const original = globalThis.fetch;
    let ativo = true;
    const vigiado: typeof fetch = async (entrada, init) => {
      const resposta = await original.call(globalThis, entrada, init);
      const url = typeof entrada === 'string' ? entrada : entrada instanceof URL ? entrada.href : entrada.url;
      // o próprio logout de uma sessão já revogada responde 401 e não deve reabrir o fluxo de expiração
      if (ativo && resposta.status === 401 && token.current && !url.endsWith('/auth/logout')) {
        const cabecalhos = new Headers(init?.headers ?? (entrada instanceof Request ? entrada.headers : undefined));
        if (cabecalhos.get('Authorization') === `Bearer ${token.current}`) aviso.current();
      }
      return resposta;
    };
    globalThis.fetch = vigiado;
    return () => {
      ativo = false;
      if (globalThis.fetch === vigiado) globalThis.fetch = original;
    };
  }, []);
}
