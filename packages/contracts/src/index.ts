/**
 * Contratos compartilhados entre Web/PWA, Desktop e Mobile.
 * Espelham os DTOs da API (apps/api) publicados em /v3/api-docs.
 */

/** Resposta de GET /api/v1/saude. */
export interface SaudeResposta {
  status: 'UP' | 'DEGRADED';
  banco: 'UP' | 'DOWN';
}

export const CAMINHO_SAUDE = '/api/v1/saude';

/** Consulta a saúde da API. `baseUrl` vazio usa a mesma origem (proxy em dev). */
export async function consultarSaude(
  baseUrl = '',
  fetchImpl: typeof fetch = fetch,
): Promise<SaudeResposta> {
  const resposta = await fetchImpl(`${baseUrl}${CAMINHO_SAUDE}`);
  // 503 também traz corpo válido (DEGRADED); outros erros não.
  if (!resposta.ok && resposta.status !== 503) {
    throw new Error(`API respondeu ${resposta.status}`);
  }
  return (await resposta.json()) as SaudeResposta;
}
