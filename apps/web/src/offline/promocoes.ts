import type { Promocao } from '@mercadinho/contracts';
import { gravarJson, lerJson, type Armazenamento, type Escopo } from './armazenamento';
import { ehFalhaDeRede } from './catalogo';

export interface PromocoesSalvas {
  promocoes: Promocao[];
  atualizadoEm: string;
}

/** Subconjunto de clientePromocoes usado aqui (facilita testar sem rede). */
export interface ApiPromocoes {
  paraPdv(): Promise<Promocao[]>;
}

export const lerPromocoes = (arm: Armazenamento, escopo: Escopo) => lerJson<PromocoesSalvas>(arm, escopo, 'promocoes');

/**
 * Baixa as promoções vigentes e agendadas da loja e grava no armazenamento do usuário e da loja, junto do catálogo.
 * Só depois de baixar tudo a lista anterior é substituída: uma falha no meio não apaga o que já estava salvo.
 */
export async function sincronizarPromocoes(
  api: ApiPromocoes,
  arm: Armazenamento,
  escopo: Escopo,
  agora: () => Date = () => new Date(),
): Promise<PromocoesSalvas> {
  const salvo: PromocoesSalvas = { promocoes: await api.paraPdv(), atualizadoEm: agora().toISOString() };
  await gravarJson(arm, escopo, 'promocoes', salvo);
  return salvo;
}

export interface PromocoesDoPdv extends PromocoesSalvas {
  /** `local`: lista guardada no aparelho por falta de rede; os preços podem estar desatualizados. */
  origem: 'api' | 'local';
}

/**
 * Lista para o PDV: prefere a API (e a guarda) e só usa a salva quando não há rede. Erro da API nunca cai na lista
 * local, como no catálogo. Sem rede e sem lista salva devolve `null`: o PDV não aplica promoções e não as envia como
 * esperadas, e a API aplica as vigentes ao receber a venda.
 */
export async function carregarPromocoes(api: ApiPromocoes, arm: Armazenamento, escopo: Escopo): Promise<PromocoesDoPdv | null> {
  try {
    return { ...(await sincronizarPromocoes(api, arm, escopo)), origem: 'api' };
  } catch (e) {
    if (!ehFalhaDeRede(e)) throw e;
    const salvo = await lerPromocoes(arm, escopo);
    return salvo ? { ...salvo, origem: 'local' } : null;
  }
}

/**
 * Lista para o PDV a cada mudança de conexão. Com a conexão já dada como perdida (`online` falso), nem tenta a API:
 * lê a lista do aparelho. Sem isso, um proxy ou balanceador que responde 5xx com a API fora do ar contava como "erro
 * da API" e a lista sumia justo quando a loja precisava dela. Sem lista salva devolve `null`, como `carregarPromocoes`.
 */
export async function promocoesDoPdv(
  api: ApiPromocoes,
  arm: Armazenamento,
  escopo: Escopo,
  online: boolean,
): Promise<PromocoesDoPdv | null> {
  if (online) return carregarPromocoes(api, arm, escopo);
  const salvo = await lerPromocoes(arm, escopo);
  return salvo ? { ...salvo, origem: 'local' } : null;
}
