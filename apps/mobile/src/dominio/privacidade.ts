import { chaveEscopo, type Armazenamento, type Escopo } from './armazenamento';

/** Catálogo guardado no aparelho: a API devolve de novo, então sai quando o operador sai. */
const CACHES_DERIVADOS = ['catalogo'] as const;

export interface ResultadoLimpeza {
  removidas: number;
  /** Operações ainda não enviadas, que ficam guardadas só para o dono delas. */
  pendencias: number;
}

async function pendenciasDaFila(arm: Armazenamento, chave: string): Promise<number> {
  const bruto = await arm.obter(chave);
  if (!bruto) return 0;
  try {
    const operacoes = (JSON.parse(bruto) as { operacoes?: unknown }).operacoes;
    if (!Array.isArray(operacoes)) return 1; // formato desconhecido: não arrisca perder trabalho
    return operacoes.filter((o) => (o as { estado?: string })?.estado !== 'ENVIADA').length;
  } catch {
    return 1;
  }
}

/** Apaga o catálogo do escopo e a fila sem pendências. Mantém a fila com pendências, isolada por loja e usuário. */
export async function limparDadosLocais(arm: Armazenamento, escopo: Escopo): Promise<ResultadoLimpeza> {
  let removidas = 0;
  for (const nome of CACHES_DERIVADOS) {
    await arm.remover(chaveEscopo(escopo, nome));
    removidas++;
  }
  const chaveFila = chaveEscopo(escopo, 'fila');
  const pendencias = await pendenciasDaFila(arm, chaveFila);
  if (pendencias === 0) {
    await arm.remover(chaveFila);
    removidas++;
  }
  return { removidas, pendencias };
}

/** Limpa os dados de todos os outros usuários ou lojas que usaram o aparelho sem sair pelo logout. */
export async function limparEscoposAlheios(arm: Armazenamento, atual: Escopo): Promise<ResultadoLimpeza> {
  const total: ResultadoLimpeza = { removidas: 0, pendencias: 0 };
  const vistos = new Set<string>();
  for (const chave of await arm.chaves()) {
    const partes = chave.split(':');
    if (partes.length !== 5 || partes[0] !== 'mercadinho' || partes[1] !== 'v1') continue; // sem escopo (ex.: sessão)
    const escopo = { lojaId: decodeURIComponent(partes[2]!), usuarioId: decodeURIComponent(partes[3]!) };
    if (escopo.lojaId === atual.lojaId && escopo.usuarioId === atual.usuarioId) continue;
    const id = `${partes[2]}:${partes[3]}`;
    if (vistos.has(id)) continue;
    vistos.add(id);
    const r = await limparDadosLocais(arm, escopo);
    total.removidas += r.removidas;
    total.pendencias += r.pendencias;
  }
  return total;
}
