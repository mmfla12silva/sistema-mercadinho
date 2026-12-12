import { ErroApi, type Produto } from '@mercadinho/contracts';
import { chaveEscopo, type Armazenamento, type Escopo } from './armazenamento';

export interface CatalogoSalvo {
  produtos: Produto[];
  atualizadoEm: string;
}

/** Subconjunto de clienteCatalogo usado pelo app (facilita testar sem rede). */
export interface ApiCatalogo {
  buscar(filtro: { q?: string; limite?: number; deslocamento?: number }): Promise<Produto[]>;
  porCodigo(codigo: string): Promise<Produto>;
}

const TAMANHO_PAGINA = 200;

/** Erro de transporte (sem resposta da API): é o que autoriza o uso do catálogo local. */
export function ehFalhaDeRede(erro: unknown): boolean {
  return !(erro instanceof ErroApi);
}

export async function lerCatalogo(arm: Armazenamento, escopo: Escopo): Promise<CatalogoSalvo | null> {
  const bruto = await arm.obter(chaveEscopo(escopo, 'catalogo'));
  if (!bruto) return null;
  try {
    return JSON.parse(bruto) as CatalogoSalvo;
  } catch {
    return null;
  }
}

/** Baixa todos os produtos ativos da loja e grava no armazenamento do usuário e da loja. */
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
  await arm.gravar(chaveEscopo(escopo, 'catalogo'), JSON.stringify(salvo));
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

export interface ResultadoBusca {
  produtos: Produto[];
  /** `rede`: resposta da API. `local`: catálogo salvo (pode estar desatualizado). */
  origem: 'rede' | 'local';
  catalogoAtualizadoEm?: string;
}

/**
 * Localiza o produto lido pela câmera ou digitado. Com a API disponível a resposta dela vale;
 * sem rede, usa o catálogo local. Erro da API (404, 403, 401) nunca cai no catálogo local.
 */
export async function localizarProduto(
  api: ApiCatalogo,
  arm: Armazenamento,
  escopo: Escopo,
  termo: string,
): Promise<ResultadoBusca> {
  const t = termo.trim();
  try {
    try {
      return { produtos: [await api.porCodigo(t)], origem: 'rede' };
    } catch (e) {
      if (!(e instanceof ErroApi && e.status === 404)) throw e;
    }
    return { produtos: await api.buscar({ q: t, limite: 20 }), origem: 'rede' };
  } catch (e) {
    if (!ehFalhaDeRede(e)) throw e;
    const salvo = await lerCatalogo(arm, escopo);
    if (!salvo) throw new Error('Sem conexão e sem catálogo salvo neste aparelho. Sincronize com a rede ao menos uma vez.');
    return { produtos: buscarLocal(salvo.produtos, t), origem: 'local', catalogoAtualizadoEm: salvo.atualizadoEm };
  }
}
