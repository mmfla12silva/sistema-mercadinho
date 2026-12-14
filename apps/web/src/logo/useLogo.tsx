import {
  CHAVE_ULTIMA_LOJA,
  chaveLogoLocal,
  clienteLogo,
  interpretarLogoLocal,
  LOGO_PADRAO,
  serializarLogoLocal,
  urlDoLogo,
  type Logo,
  type LogoTipo,
} from '@mercadinho/contracts';
import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from 'react';
import type { Armazenamento } from '../offline/armazenamento';

export interface LogoVigente {
  versao: number;
  tipo: LogoTipo | null;
  dados: string | null;
  /** De onde veio o que está aplicado: da API, da cópia do aparelho ou da marca padrão (sem cópia). */
  origem: 'api' | 'local' | 'padrao';
}

const PADRAO: LogoVigente = { versao: 0, tipo: null, dados: null, origem: 'padrao' };

/** Endereço da imagem do logotipo da loja; null = usar a marca padrão. A Marca lê daqui, sem receber o arquivo por propriedade. */
export const LogoContext = createContext<string | null>(null);
export const useUrlLogo = () => useContext(LogoContext);

async function lerGuardado(arm: Armazenamento, lojaId: string) {
  return interpretarLogoLocal(await arm.obter(chaveLogoLocal(lojaId)).catch(() => null), lojaId);
}

/** Só uma resposta com arquivo válido substitui a cópia: a última versão válida nunca é trocada por uma inválida. */
async function guardar(arm: Armazenamento, lojaId: string, logo: Pick<Logo, 'versao' | 'tipo' | 'dados'>): Promise<boolean> {
  const bruto = serializarLogoLocal(lojaId, logo);
  if (!interpretarLogoLocal(bruto, lojaId)) return false;
  await arm.gravar(chaveLogoLocal(lojaId), bruto).catch(() => undefined);
  return true;
}

/**
 * Carrega o logotipo da loja: aplica a cópia do aparelho na hora (a interface não pisca nem espera a rede), consulta a
 * API quando há conexão e guarda a última versão válida. Sem sessão, usa o logotipo da última loja do aparelho.
 * Sem cópia e sem rede, fica a marca padrão.
 */
export function useLogo(opcoes: { arm: Armazenamento; lojaId: string | null; token: string | null; apiUrl: string; online: boolean }) {
  const { arm, lojaId, token, apiUrl, online } = opcoes;
  const [vigente, setVigente] = useState<LogoVigente>(PADRAO);
  const vigenteAtual = useRef(vigente);
  vigenteAtual.current = vigente;

  useEffect(() => {
    let ativo = true;
    void (async () => {
      const loja = lojaId ?? (await arm.obter(CHAVE_ULTIMA_LOJA).catch(() => null));
      const local = loja ? await lerGuardado(arm, loja) : null;
      if (ativo) setVigente(local ? { ...local, origem: 'local' } : PADRAO);
      if (!lojaId || !online || !token) return;
      try {
        const daApi = await clienteLogo(lojaId, token, apiUrl).obter();
        if (await guardar(arm, lojaId, daApi)) {
          if (ativo) setVigente({ versao: daApi.versao, tipo: daApi.tipo, dados: daApi.dados, origem: 'api' });
        }
      } catch {
        // sem resposta da API fica a cópia do aparelho (ou a marca padrão): o logotipo nunca bloqueia o uso
      }
    })();
    return () => {
      ativo = false;
    };
  }, [arm, lojaId, token, apiUrl, online]);

  const aplicar = useCallback(
    async (gravado: Logo): Promise<LogoVigente> => {
      if (lojaId) await guardar(arm, lojaId, gravado);
      const novo: LogoVigente = { versao: gravado.versao, tipo: gravado.tipo, dados: gravado.dados, origem: 'api' };
      setVigente(novo);
      return novo;
    },
    [arm, lojaId],
  );

  const salvar = useCallback(
    async (tipo: LogoTipo, dados: string) => {
      if (!lojaId || !token) throw new Error('Entre na loja para gravar o logotipo.');
      return aplicar(await clienteLogo(lojaId, token, apiUrl).salvar(vigenteAtual.current.versao, tipo, dados));
    },
    [aplicar, lojaId, token, apiUrl],
  );

  const restaurarPadrao = useCallback(async () => {
    if (!lojaId || !token) throw new Error('Entre na loja para restaurar a marca padrão.');
    return aplicar(await clienteLogo(lojaId, token, apiUrl).restaurarPadrao(vigenteAtual.current.versao));
  }, [aplicar, lojaId, token, apiUrl]);

  /** Relê a versão da API depois de um conflito (409). */
  const recarregar = useCallback(async () => {
    if (!lojaId || !token) return;
    await aplicar(await clienteLogo(lojaId, token, apiUrl).obter());
  }, [aplicar, lojaId, token, apiUrl]);

  const url = useMemo(() => urlDoLogo(vigente), [vigente]);
  return useMemo(() => ({ vigente, url, salvar, restaurarPadrao, recarregar }), [vigente, url, salvar, restaurarPadrao, recarregar]);
}

export { LOGO_PADRAO };

/** Endereço da imagem do logotipo vigente (null = marca padrão). */
export const urlDoLogoVigente = (v: Pick<LogoVigente, 'tipo' | 'dados'>) => urlDoLogo(v);
