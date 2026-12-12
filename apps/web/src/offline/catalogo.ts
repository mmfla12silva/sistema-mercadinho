import { ErroApi, type Produto } from '@mercadinho/contracts';
import { gravarJson, lerJson, type Armazenamento, type Escopo } from './armazenamento';

export interface CatalogoSalvo {
  produtos: Produto[];
  atualizadoEm: string;
}

/** Subconjunto de clienteCatalogo usado aqui (facilita testar sem rede). */
export interface ApiCatalogo {
  buscar(filtro: { q?: string; limite?: number; deslocamento?: number }): Promise<Produto[]>;
  porCodigo(codigo: string): Promise<Produto>;
}

const TAMANHO_PAGINA = 200;

/** Erro de transporte (sem resposta da API): é o que autoriza o uso do catálogo local. */
export function ehFalhaDeRede(erro: unknown): boolean {
  return !(erro instanceof ErroApi);
}

export const lerCatalogo = (arm: Armazenamento, escopo: Escopo) => lerJson<CatalogoSalvo>(arm, escopo, 'catalogo');

/**
 * Baixa todos os produtos ativos da loja e grava no armazenamento do usuário e da loja. A API ainda não
 * oferece filtro por alteração, então cada sincronização substitui o catálogo inteiro (só depois de
 * concluir: uma falha no meio não apaga o catálogo anterior).
 */
export async function sincronizarCatalogo(
  api: ApiCatalogo,
  arm: Armazenamento,
  escopo: Escopo,
  agora: () => Date = () => new Date(),
): Promise<CatalogoSalvo> {
  const produtos: Produto[] = [];
  for (let deslocamento = 0; ; deslocamento += TAMANHO_PAGINA) {
    const pagina = await api.buscar({ limite: TAMANHO_PAGINA, deslocamento });
    produtos.push(...pagina);
    if (pagina.length < TAMANHO_PAGINA) break;
  }
  const salvo: CatalogoSalvo = { produtos, atualizadoEm: agora().toISOString() };
  await gravarJson(arm, escopo, 'catalogo', salvo);
  return salvo;
}

const normalizar = (s: string) => s.normalize('NFD').replace(/[̀-ͯ]/g, '').toLowerCase();

/** Busca no catálogo local: código de barras ou SKU exatos primeiro; senão, trecho da descrição, SKU ou código. */
export function buscarLocal(produtos: Produto[], termo: string): Produto[] {
  const t = termo.trim();
  if (!t) return [];
  const exato = produtos.filter((p) => p.sku.toLowerCase() === t.toLowerCase() || p.codigos.some((c) => c.codigo === t));
  if (exato.length > 0) return exato;
  const n = normalizar(t);
  return produtos.filter(
    (p) => normalizar(p.descricao).includes(n) || p.sku.toLowerCase().includes(n) || p.codigos.some((c) => c.codigo.includes(t)),
  );
}

export class SemCatalogoLocal extends Error {
  constructor() {
    super('Sem conexão e sem catálogo salvo neste aparelho. Conecte-se ao menos uma vez para sincronizar.');
    this.name = 'SemCatalogoLocal';
  }
}

/**
 * Catálogo que prefere a API e só usa o salvo quando não há rede. Erro da API (404, 403, 401) nunca cai
 * no catálogo local: um produto que a API nega não pode reaparecer pelo cache. `aoUsarLocal` avisa a tela
 * de que a resposta veio do aparelho (e pode estar desatualizada).
 */
export function catalogoComReserva(
  api: ApiCatalogo,
  arm: Armazenamento,
  escopo: Escopo,
  aoUsarLocal: (atualizadoEm: string) => void = () => undefined,
): ApiCatalogo {
  const local = async (termo: string, exato: boolean): Promise<Produto[]> => {
    const salvo = await lerCatalogo(arm, escopo);
    if (!salvo) throw new SemCatalogoLocal();
    aoUsarLocal(salvo.atualizadoEm);
    const achados = buscarLocal(salvo.produtos, termo);
    return exato ? achados.slice(0, 1) : achados;
  };
  return {
    async porCodigo(codigo) {
      try {
        return await api.porCodigo(codigo);
      } catch (e) {
        if (!ehFalhaDeRede(e)) throw e;
        const [produto] = await local(codigo, true);
        if (!produto) throw new ErroApi(404, 'PRODUTO_NAO_ENCONTRADO', 'Produto não encontrado no catálogo salvo');
        return produto;
      }
    },
    async buscar(filtro) {
      try {
        return await api.buscar(filtro);
      } catch (e) {
        if (!ehFalhaDeRede(e)) throw e;
        return (await local(filtro.q ?? '', false)).slice(0, filtro.limite ?? 20);
      }
    },
  };
}
