import { clienteTema, COR_PRIMARIA_PADRAO, ErroApi } from '@mercadinho/contracts';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { Armazenamento } from '../offline/armazenamento';
import { aplicarCorPrimaria, guardarTema, lerTemaDaUltimaLoja, lerTemaGuardado } from './tema';

export interface TemaVigente {
  versao: number;
  corPrimaria: string;
  /** De onde veio o que está aplicado: da API, da cópia do aparelho ou do padrão (sem cópia). */
  origem: 'api' | 'local' | 'padrao';
}

const PADRAO: TemaVigente = { versao: 0, corPrimaria: COR_PRIMARIA_PADRAO, origem: 'padrao' };

/**
 * Carrega o tema da loja: aplica a cópia do aparelho na hora (a interface não pisca nem espera a rede), consulta a
 * API quando há conexão e guarda a última versão válida. Sem sessão, usa o tema da última loja do aparelho.
 * `previa` troca a cor só na tela, sem gravar; `null` desfaz a prévia.
 */
export function useTema(opcoes: { arm: Armazenamento; lojaId: string | null; token: string | null; apiUrl: string; online: boolean }) {
  const { arm, lojaId, token, apiUrl, online } = opcoes;
  const [vigente, setVigente] = useState<TemaVigente>(PADRAO);
  const [previa, setPrevia] = useState<string | null>(null);
  const vigenteAtual = useRef(vigente);
  vigenteAtual.current = vigente;

  useEffect(() => {
    let ativo = true;
    void (async () => {
      if (!lojaId) {
        const cor = await lerTemaDaUltimaLoja(arm);
        if (ativo) setVigente({ versao: 0, corPrimaria: cor, origem: cor === COR_PRIMARIA_PADRAO ? 'padrao' : 'local' });
        return;
      }
      const local = await lerTemaGuardado(arm, lojaId);
      if (ativo) setVigente(local ? { ...local, origem: 'local' } : PADRAO);
      if (!online || !token) return;
      try {
        const daApi = await clienteTema(lojaId, token, apiUrl).obter();
        await guardarTema(arm, lojaId, daApi);
        if (ativo) setVigente({ versao: daApi.versao, corPrimaria: daApi.corPrimaria, origem: 'api' });
      } catch {
        // sem resposta da API fica a cópia do aparelho (ou o padrão): o tema nunca bloqueia o uso
      }
    })();
    return () => {
      ativo = false;
    };
  }, [arm, lojaId, token, apiUrl, online]);

  // cor em uso = prévia (se houver) ou o tema vigente; cor sem contraste cai no padrão dentro de aplicarCorPrimaria
  const emUso = previa ?? vigente.corPrimaria;
  useEffect(() => {
    aplicarCorPrimaria(emUso);
  }, [emUso]);

  const salvar = useCallback(
    async (cor: string): Promise<TemaVigente> => {
      if (!lojaId || !token) throw new Error('Entre na loja para gravar o tema.');
      const gravado = await clienteTema(lojaId, token, apiUrl).salvar(vigenteAtual.current.versao, cor);
      await guardarTema(arm, lojaId, gravado);
      const novo: TemaVigente = { versao: gravado.versao, corPrimaria: gravado.corPrimaria, origem: 'api' };
      setVigente(novo);
      setPrevia(null);
      return novo;
    },
    [arm, lojaId, token, apiUrl],
  );

  /** Relê a versão da API depois de um conflito (409). */
  const recarregar = useCallback(async () => {
    if (!lojaId || !token) return;
    const daApi = await clienteTema(lojaId, token, apiUrl).obter();
    await guardarTema(arm, lojaId, daApi);
    setVigente({ versao: daApi.versao, corPrimaria: daApi.corPrimaria, origem: 'api' });
  }, [arm, lojaId, token, apiUrl]);

  return useMemo(() => ({ vigente, previa, definirPrevia: setPrevia, salvar, recarregar }), [vigente, previa, salvar, recarregar]);
}

export const ehConflito = (e: unknown) => e instanceof ErroApi && e.status === 409;
