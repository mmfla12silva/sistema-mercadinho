import {
  CHAVE_ULTIMA_LOJA,
  COR_PRIMARIA_PADRAO,
  chaveTemaLocal,
  interpretarTemaLocal,
  paletaDoTema,
  serializarTemaLocal,
  variaveisCss,
  type Tema,
} from '@mercadinho/contracts';
import type { Armazenamento } from '../offline/armazenamento';

/** Aplica a cor primária ao documento. Cor sem contraste cai no padrão (ver paletaDoTema). */
export function aplicarCorPrimaria(cor: string | null | undefined, raiz: HTMLElement = document.documentElement): string {
  const paleta = paletaDoTema(cor);
  for (const [nome, valor] of Object.entries(variaveisCss(paleta))) raiz.style.setProperty(nome, valor);
  document.querySelector('meta[name="theme-color"]')?.setAttribute('content', paleta.cabecalho);
  return paleta.primaria;
}

/** Última versão válida guardada no aparelho para a loja; null sem cópia ou com cópia inválida (volta ao padrão). */
export async function lerTemaGuardado(arm: Armazenamento, lojaId: string): Promise<Pick<Tema, 'versao' | 'corPrimaria'> | null> {
  const t = interpretarTemaLocal(await arm.obter(chaveTemaLocal(lojaId)).catch(() => null), lojaId);
  return t ? { versao: t.versao, corPrimaria: t.corPrimaria } : null;
}

/** Só uma resposta com cor válida substitui a cópia: a última versão válida nunca é trocada por uma inválida. */
export async function guardarTema(arm: Armazenamento, lojaId: string, tema: Pick<Tema, 'versao' | 'corPrimaria'>): Promise<void> {
  if (!interpretarTemaLocal(serializarTemaLocal(lojaId, tema), lojaId)) return;
  await arm.gravar(chaveTemaLocal(lojaId), serializarTemaLocal(lojaId, tema)).catch(() => undefined);
  await arm.gravar(CHAVE_ULTIMA_LOJA, lojaId).catch(() => undefined);
}

/** Tema da última loja que usou o aparelho: a tela de entrada ainda não sabe a loja do usuário. */
export async function lerTemaDaUltimaLoja(arm: Armazenamento): Promise<string> {
  const loja = await arm.obter(CHAVE_ULTIMA_LOJA).catch(() => null);
  if (!loja) return COR_PRIMARIA_PADRAO;
  return (await lerTemaGuardado(arm, loja))?.corPrimaria ?? COR_PRIMARIA_PADRAO;
}
