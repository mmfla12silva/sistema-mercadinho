import { CHAVE_ULTIMA_LOJA, chaveLogoLocal, clienteLogo, interpretarLogoLocal, serializarLogoLocal, urlDoLogo, type Logo } from '@mercadinho/contracts';
import type { Armazenamento } from './armazenamento';

/**
 * Logotipo da loja no Mobile (UX-02). Só carrega: quem tem LOJA_CONFIGURAR envia o arquivo pela Web/PWA/Desktop.
 *
 * O componente Image do React Native não desenha SVG sem uma biblioteca nativa. Por isso o Mobile exibe só o PNG da loja;
 * com um SVG, usa a marca padrão (o arquivo continua guardado e valendo nos outros canais).
 */
export interface LogoCarregado {
  versao: number;
  /** Endereço `data:` do PNG; null = marca padrão (sem arquivo, ou SVG, que o Mobile não desenha). */
  url: string | null;
  origem: 'api' | 'local' | 'padrao';
}

const PADRAO: LogoCarregado = { versao: 0, url: null, origem: 'padrao' };

export const urlLogoMobile = (l: Pick<Logo, 'tipo' | 'dados'>): string | null => (l.tipo === 'image/png' ? urlDoLogo(l) : null);

export async function lerLogoGuardado(arm: Armazenamento, lojaId: string): Promise<LogoCarregado | null> {
  const l = interpretarLogoLocal(await arm.obter(chaveLogoLocal(lojaId)).catch(() => null), lojaId);
  return l ? { versao: l.versao, url: urlLogoMobile(l), origem: 'local' } : null;
}

/** Guarda só resposta com arquivo válido: a última versão válida nunca é trocada por uma inválida. */
export async function guardarLogo(arm: Armazenamento, lojaId: string, logo: Pick<Logo, 'versao' | 'tipo' | 'dados'>): Promise<boolean> {
  const bruto = serializarLogoLocal(lojaId, logo);
  if (!interpretarLogoLocal(bruto, lojaId)) return false;
  await arm.gravar(chaveLogoLocal(lojaId), bruto).catch(() => undefined);
  return true;
}

/** Tela de entrada: ainda sem loja, usa o logotipo da última loja do aparelho. */
export async function logoDaUltimaLoja(arm: Armazenamento): Promise<LogoCarregado> {
  const loja = await arm.obter(CHAVE_ULTIMA_LOJA).catch(() => null);
  return (loja ? await lerLogoGuardado(arm, loja) : null) ?? PADRAO;
}

/**
 * Logotipo da loja da sessão: devolve primeiro a cópia do aparelho (para pintar sem esperar a rede) e depois, se a API
 * responder, a versão salva na loja. Falha de rede ou resposta inválida mantém a cópia (ou a marca padrão).
 */
export async function carregarLogo(
  opcoes: { arm: Armazenamento; lojaId: string; token: string; baseUrl: string; fetchImpl?: typeof fetch },
  aoAtualizar: (l: LogoCarregado) => void,
): Promise<void> {
  const { arm, lojaId, token, baseUrl, fetchImpl = fetch } = opcoes;
  aoAtualizar((await lerLogoGuardado(arm, lojaId)) ?? PADRAO);
  try {
    const api = await clienteLogo(lojaId, token, baseUrl, fetchImpl).obter();
    if (await guardarLogo(arm, lojaId, api)) aoAtualizar({ versao: api.versao, url: urlLogoMobile(api), origem: 'api' });
  } catch {
    // sem rede, o logotipo do aparelho continua valendo
  }
}
