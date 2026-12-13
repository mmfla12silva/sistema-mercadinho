import { chaveEscopo, type Armazenamento, type Escopo } from './armazenamento';

/**
 * Dados locais que a API devolve de novo (catálogo, promoções, política de contingência, turno e rascunhos). Saem do
 * aparelho quando o operador sai, troca de usuário ou a sessão é encerrada, para que o próximo usuário do mesmo
 * aparelho não tenha como ler nada do anterior (nem pelo navegador, nem pelo disco).
 */
export const CACHES_DERIVADOS = [
  'catalogo',
  'promocoes',
  'contingencia-politica',
  'turno-aberto',
  'rascunho-contagem',
  'rascunho-carrinho',
] as const;

/** Filas de operações: só saem quando não restam pendências; senão ficam guardadas, isoladas por loja e usuário. */
const FILAS = [
  { nome: 'fila', campo: 'operacoes', encerrados: ['ENVIADA'] },
  { nome: 'fila-vendas', campo: 'vendas', encerrados: ['ENVIADA', 'DESCARTADA'] },
] as const;

const PREFIXO = 'mercadinho:v1:';

export interface ResultadoLimpeza {
  /** Chaves apagadas. */
  removidas: number;
  /** Operações e vendas ainda não enviadas, que permanecem no aparelho para o dono delas. */
  pendencias: number;
}

async function pendenciasDaFila(arm: Armazenamento, chave: string, campo: string, encerrados: readonly string[]): Promise<number> {
  const bruto = await arm.obter(chave);
  if (!bruto) return 0;
  try {
    const itens = (JSON.parse(bruto) as Record<string, unknown>)[campo];
    if (!Array.isArray(itens)) return 1; // formato desconhecido: não arrisca perder trabalho
    return itens.filter((i) => !encerrados.includes((i as { estado?: string })?.estado ?? '')).length;
  } catch {
    return 1;
  }
}

/** Apaga os caches do escopo e as filas sem pendência. Falha em uma chave não impede a limpeza das demais. */
export async function limparDadosLocais(arm: Armazenamento, escopo: Escopo): Promise<ResultadoLimpeza> {
  let removidas = 0;
  let pendencias = 0;
  const remover = async (chave: string) => {
    try {
      await arm.remover(chave);
      removidas++;
    } catch {
      // segue com as demais; a próxima limpeza tenta de novo
    }
  };
  for (const nome of CACHES_DERIVADOS) await remover(chaveEscopo(escopo, nome));
  for (const fila of FILAS) {
    const chave = chaveEscopo(escopo, fila.nome);
    const n = await pendenciasDaFila(arm, chave, fila.campo, fila.encerrados);
    if (n === 0) await remover(chave);
    else pendencias += n;
  }
  return { removidas, pendencias };
}

/**
 * Limpa os dados locais de todos os outros escopos (outros usuários ou lojas que usaram este aparelho e não saíram
 * pelo logout, por exemplo ao fechar a janela). As pendências deles continuam guardadas para eles.
 */
export async function limparEscoposAlheios(arm: Armazenamento, atual: Escopo): Promise<ResultadoLimpeza> {
  const total: ResultadoLimpeza = { removidas: 0, pendencias: 0 };
  const vistos = new Set<string>();
  for (const chave of await arm.chaves()) {
    if (!chave.startsWith(PREFIXO)) continue;
    const [loja, usuario, nome] = chave.slice(PREFIXO.length).split(':');
    if (!loja || !usuario || !nome) continue; // chaves sem escopo (ex.: sessão) não são desta limpeza
    const escopo = { lojaId: decodeURIComponent(loja), usuarioId: decodeURIComponent(usuario) };
    if (escopo.lojaId === atual.lojaId && escopo.usuarioId === atual.usuarioId) continue;
    const id = `${loja}:${usuario}`;
    if (vistos.has(id)) continue;
    vistos.add(id);
    const r = await limparDadosLocais(arm, escopo);
    total.removidas += r.removidas;
    total.pendencias += r.pendencias;
  }
  return total;
}
