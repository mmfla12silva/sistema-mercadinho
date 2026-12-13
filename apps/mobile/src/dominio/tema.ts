import {
  CHAVE_ULTIMA_LOJA,
  COR_PRIMARIA_PADRAO,
  chaveTemaLocal,
  clienteTema,
  interpretarTemaLocal,
  serializarTemaLocal,
  type Tema,
} from '@mercadinho/contracts';
import type { Armazenamento } from './armazenamento';

export interface TemaCarregado {
  versao: number;
  corPrimaria: string;
  /** `api` = confirmado agora; `local` = última versão válida do aparelho; `padrao` = sem cópia. */
  origem: 'api' | 'local' | 'padrao';
}

const PADRAO: TemaCarregado = { versao: 0, corPrimaria: COR_PRIMARIA_PADRAO, origem: 'padrao' };

export async function lerTemaGuardado(arm: Armazenamento, lojaId: string): Promise<TemaCarregado | null> {
  const t = interpretarTemaLocal(await arm.obter(chaveTemaLocal(lojaId)).catch(() => null), lojaId);
  return t ? { versao: t.versao, corPrimaria: t.corPrimaria, origem: 'local' } : null;
}

/** Guarda só resposta com cor que passa na avaliação: a última versão válida nunca é trocada por uma inválida. */
export async function guardarTema(arm: Armazenamento, lojaId: string, tema: Pick<Tema, 'versao' | 'corPrimaria'>): Promise<boolean> {
  const bruto = serializarTemaLocal(lojaId, tema);
  if (!interpretarTemaLocal(bruto, lojaId)) return false;
  await arm.gravar(chaveTemaLocal(lojaId), bruto).catch(() => undefined);
  await arm.gravar(CHAVE_ULTIMA_LOJA, lojaId).catch(() => undefined);
  return true;
}

/** Tela de entrada: ainda sem loja, usa o tema da última loja do aparelho. */
export async function temaDaUltimaLoja(arm: Armazenamento): Promise<TemaCarregado> {
  const loja = await arm.obter(CHAVE_ULTIMA_LOJA).catch(() => null);
  return (loja ? await lerTemaGuardado(arm, loja) : null) ?? PADRAO;
}

/**
 * Tema da loja da sessão: devolve primeiro a cópia do aparelho (para pintar a tela sem esperar a rede) e depois, se a
 * API responder, a versão salva na loja. Falha de rede ou resposta inválida mantém a cópia (ou o padrão).
 */
export async function carregarTema(
  opcoes: { arm: Armazenamento; lojaId: string; token: string; baseUrl: string; fetchImpl?: typeof fetch },
  aoAtualizar: (t: TemaCarregado) => void,
): Promise<void> {
  const { arm, lojaId, token, baseUrl, fetchImpl = fetch } = opcoes;
  const local = await lerTemaGuardado(arm, lojaId);
  aoAtualizar(local ?? PADRAO);
  try {
    const api = await clienteTema(lojaId, token, baseUrl, fetchImpl).obter();
    if (await guardarTema(arm, lojaId, api)) aoAtualizar({ versao: api.versao, corPrimaria: api.corPrimaria, origem: 'api' });
  } catch {
    // sem rede, o tema do aparelho continua valendo
  }
}
