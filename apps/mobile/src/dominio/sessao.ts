import { ErroApi, consultarSessao, entrar, sair, type LoginRequisicao, type SessaoResposta } from '@mercadinho/contracts';
import { ehFalhaDeRede } from './catalogo';
import type { Armazenamento, Escopo } from './armazenamento';
import { limparDadosLocais, limparEscoposAlheios } from './privacidade';

export interface SessaoLocal {
  token: string;
  expiraEm: string;
  sessao: SessaoResposta;
}

const CHAVE = 'mercadinho:v1:sessao';

export const escopoDe = (s: SessaoLocal): Escopo => ({ lojaId: s.sessao.loja.id, usuarioId: s.sessao.usuario.id });

/** O primeiro login exige a API; credencial inválida chega como ErroApi (CREDENCIAIS_INVALIDAS). */
export async function fazerLogin(
  dados: LoginRequisicao,
  baseUrl: string,
  seguro: Armazenamento,
  fetchImpl: typeof fetch = fetch,
  /** Dados locais do aparelho: ao entrar, o que ficou de outro usuário ou loja é apagado (as pendências dele ficam). */
  armazenamentoLocal?: Armazenamento,
): Promise<SessaoLocal> {
  const r = await entrar(dados, baseUrl, fetchImpl);
  const local: SessaoLocal = { token: r.token, expiraEm: r.expiraEm, sessao: r.sessao };
  await seguro.gravar(CHAVE, JSON.stringify(local));
  if (armazenamentoLocal) await limparEscoposAlheios(armazenamentoLocal, escopoDe(local)).catch(() => undefined);
  return local;
}

export type Restauracao =
  | { situacao: 'sem-sessao' }
  | { situacao: 'ativa'; sessao: SessaoLocal }
  /** API inacessível: segue com a sessão já verificada; a fila só envia depois de revalidar. */
  | { situacao: 'offline'; sessao: SessaoLocal }
  | { situacao: 'expirada' };

async function lerSessao(seguro: Armazenamento): Promise<SessaoLocal | null> {
  const bruto = await seguro.obter(CHAVE);
  if (!bruto) return null;
  try {
    return JSON.parse(bruto) as SessaoLocal;
  } catch {
    return null;
  }
}

/** Revalida o token guardado. Sessão vencida ou revogada apaga o token e pede novo login. */
export async function restaurarSessao(
  baseUrl: string,
  seguro: Armazenamento,
  fetchImpl: typeof fetch = fetch,
  agora: () => Date = () => new Date(),
): Promise<Restauracao> {
  const salva = await lerSessao(seguro);
  if (!salva) return { situacao: 'sem-sessao' };
  if (new Date(salva.expiraEm) <= agora()) {
    await seguro.remover(CHAVE);
    return { situacao: 'expirada' };
  }
  const revalidada = await revalidarSessao(salva, baseUrl, seguro, fetchImpl);
  if (revalidada === 'expirada') return { situacao: 'expirada' };
  if (revalidada === 'offline') return { situacao: 'offline', sessao: salva };
  return { situacao: 'ativa', sessao: revalidada };
}

/** Consulta perfil e permissões atuais. Use antes de enviar a fila ao reconectar. */
export async function revalidarSessao(
  atual: SessaoLocal,
  baseUrl: string,
  seguro: Armazenamento,
  fetchImpl: typeof fetch = fetch,
): Promise<SessaoLocal | 'expirada' | 'offline'> {
  try {
    const sessao = await consultarSessao(atual.token, baseUrl, fetchImpl);
    const nova = { ...atual, sessao };
    await seguro.gravar(CHAVE, JSON.stringify(nova));
    return nova;
  } catch (e) {
    if (e instanceof ErroApi && e.status === 401) {
      await seguro.remover(CHAVE);
      return 'expirada';
    }
    if (ehFalhaDeRede(e) || (e instanceof ErroApi && e.status >= 500)) return 'offline';
    throw e;
  }
}

/**
 * Encerra a sessão no servidor (se houver rede) e sempre apaga o token do aparelho. Com `armazenamentoLocal`, apaga
 * também o catálogo do usuário; só a fila com pendências permanece, isolada pelo escopo e enviada quando ele voltar.
 */
export async function encerrarSessao(
  atual: SessaoLocal,
  baseUrl: string,
  seguro: Armazenamento,
  fetchImpl: typeof fetch = fetch,
  armazenamentoLocal?: Armazenamento,
): Promise<void> {
  await seguro.remover(CHAVE);
  if (armazenamentoLocal) await limparDadosLocais(armazenamentoLocal, escopoDe(atual)).catch(() => undefined);
  try {
    await sair(atual.token, baseUrl, fetchImpl);
  } catch {
    // sem rede ou token já inválido: o token local foi apagado de qualquer forma
  }
}
