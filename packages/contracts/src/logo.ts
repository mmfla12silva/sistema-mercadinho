// ---------- Logotipo próprio da loja (UX-02) ----------
//
// Regras puras, sem rede nem DOM, compartilhadas pelos quatro canais. A API repete a validação (LogoService): o cliente
// só antecipa o erro antes do envio. Sem arquivo, todos os canais usam a marca padrão.

export const LOGO_TIPOS = ['image/png', 'image/svg+xml'] as const;
export type LogoTipo = (typeof LOGO_TIPOS)[number];
/** Tamanho máximo do arquivo (antes do base64). */
export const LOGO_TAMANHO_MAXIMO = 512 * 1024;
/** Maior lado aceito para PNG, em pixels. */
export const LOGO_LADO_MAXIMO_PX = 2048;

/** Logotipo vigente da loja. `tipo` e `dados` (arquivo em base64) são nulos quando a loja usa a marca padrão. */
export interface Logo {
  /** 0 enquanto a loja nunca gravou; cada gravação ou restauração incrementa. */
  versao: number;
  tipo: LogoTipo | null;
  dados: string | null;
  personalizado: boolean;
  atualizadoEm: string | null;
}

export const LOGO_PADRAO: Logo = { versao: 0, tipo: null, dados: null, personalizado: false, atualizadoEm: null };

export const ehTipoLogo = (t: unknown): t is LogoTipo => typeof t === 'string' && (LOGO_TIPOS as readonly string[]).includes(t);

/** Confere tipo e tamanho do arquivo escolhido antes de enviar. O conteúdo (SVG seguro, dimensões do PNG) é conferido pela API. */
export function avaliarArquivoLogo(arquivo: { tipo: string; tamanho: number }): { valido: true } | { valido: false; motivo: string } {
  if (!ehTipoLogo(arquivo.tipo)) return { valido: false, motivo: 'Envie o logotipo em PNG ou SVG.' };
  if (arquivo.tamanho <= 0) return { valido: false, motivo: 'O arquivo está vazio.' };
  if (arquivo.tamanho > LOGO_TAMANHO_MAXIMO) {
    return { valido: false, motivo: `O arquivo tem ${Math.ceil(arquivo.tamanho / 1024)} KB; o máximo é ${LOGO_TAMANHO_MAXIMO / 1024} KB.` };
  }
  return { valido: true };
}

/** Endereço `data:` para exibir o logotipo como imagem (nunca como documento): SVG assim não executa script. Sem arquivo, null. */
export function urlDoLogo(logo: Pick<Logo, 'tipo' | 'dados'> | null | undefined): string | null {
  if (!logo || !ehTipoLogo(logo.tipo) || typeof logo.dados !== 'string' || !/^[A-Za-z0-9+/]+={0,2}$/.test(logo.dados)) return null;
  return `data:${logo.tipo};base64,${logo.dados}`;
}

interface LogoLocal {
  lojaId: string;
  versao: number;
  /** Nulo = a loja usa a marca padrão (também vale sem rede). */
  tipo: LogoTipo | null;
  dados: string | null;
  salvoEm: string;
}

export function serializarLogoLocal(lojaId: string, logo: Pick<Logo, 'versao' | 'tipo' | 'dados'>, agora: Date = new Date()): string {
  const l: LogoLocal = { lojaId, versao: logo.versao, tipo: logo.tipo, dados: logo.dados, salvoEm: agora.toISOString() };
  return JSON.stringify(l);
}

/**
 * Lê a cópia local. Cópia corrompida, de outra loja, de tipo desconhecido, acima do limite ou com base64 inválido é
 * descartada (null) e o canal usa a marca padrão: nunca se desenha um arquivo que a API recusaria.
 */
export function interpretarLogoLocal(bruto: string | null, lojaId: string): Pick<Logo, 'versao' | 'tipo' | 'dados'> | null {
  if (!bruto) return null;
  try {
    const l = JSON.parse(bruto) as Partial<LogoLocal>;
    if (l.lojaId !== lojaId || typeof l.versao !== 'number' || !Number.isInteger(l.versao) || l.versao < 0) return null;
    if (l.tipo == null && l.dados == null) return { versao: l.versao, tipo: null, dados: null };
    if (!ehTipoLogo(l.tipo) || typeof l.dados !== 'string' || !urlDoLogo({ tipo: l.tipo, dados: l.dados })) return null;
    if (l.dados.length > Math.ceil(LOGO_TAMANHO_MAXIMO / 3) * 4) return null;
    return { versao: l.versao, tipo: l.tipo, dados: l.dados };
  } catch {
    return null;
  }
}

/** Chave da cópia local do logotipo de uma loja; não leva o usuário (a marca da loja não é dado pessoal). */
export const chaveLogoLocal = (lojaId: string) => `mercadinho:logo:v1:${encodeURIComponent(lojaId)}`;
