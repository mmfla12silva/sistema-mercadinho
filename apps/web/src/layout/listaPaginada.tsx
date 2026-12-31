import { useCallback, useEffect, useRef, useState } from 'react';

export const TAMANHO_PAGINA = 50;

/** Busca uma fatia da lista na API, sempre na mesma ordem. Memorize com `useCallback`: mudar a função recomeça a lista. */
export type BuscarPagina<T> = (limite: number, deslocamento: number) => Promise<T[]>;

/** Lista que a tela precisa inteira (totais, nomes, títulos em aberto): vêm todas as páginas de uma vez. */
export interface FonteInteira<T> {
  todas: () => Promise<T[]>;
}

/** Cabe no teto de todas as listas da API (o menor é 100). */
const LOTE_TOTAL = 100;

export async function buscarTodas<T extends { id: string }>(buscar: BuscarPagina<T>): Promise<T[]> {
  const itens = new Map<string, T>();
  for (let deslocamento = 0; ; deslocamento += LOTE_TOTAL) {
    const pagina = await buscar(LOTE_TOTAL, deslocamento);
    const antes = itens.size;
    for (const item of pagina) itens.set(item.id, item);
    // página incompleta é o fim; nada novo significa que o deslocamento não andou
    if (pagina.length < LOTE_TOTAL || itens.size === antes) return [...itens.values()];
  }
}

interface Carregado<T> {
  lista: T[] | null;
  /** Quantos registros já vieram da API: é o deslocamento da próxima página. */
  proximo: number;
  temMais: boolean;
  /** A busca que produziu a lista exibida; "Carregar mais" continua nela. */
  buscar: Fonte<T>;
}

type Fonte<T> = BuscarPagina<T> | FonteInteira<T>;

/**
 * Lista carregada em páginas. Pede um registro além da página para saber se há mais, sem depender de contagem.
 * Resposta de um pedido já substituído (busca ou filtro novo) é descartada.
 */
export function useListaPaginada<T extends { id: string }>(buscarPagina: Fonte<T>) {
  const [carregado, setCarregado] = useState<Carregado<T>>({ lista: null, proximo: 0, temMais: false, buscar: buscarPagina });
  const [carregando, setCarregando] = useState(true);
  const [falha, setFalha] = useState<unknown>(null);
  const pedido = useRef(0);

  /** Acrescenta páginas a `anteriores`, a partir de `inicio`, até alcançar `ate` registros ou o fim. */
  const carregar = useCallback(async (buscar: Fonte<T>, anteriores: T[], inicio: number, ate: number) => {
    const atual = ++pedido.current;
    setCarregando(true);
    setFalha(null);
    try {
      if (typeof buscar !== 'function') {
        const todas = await buscar.todas();
        if (atual !== pedido.current) return;
        setCarregado({ lista: todas, proximo: todas.length, temMais: false, buscar });
        setCarregando(false);
        return;
      }
      let lista = anteriores;
      let proximo = inicio;
      let temMais: boolean;
      do {
        const resposta = await buscar(TAMANHO_PAGINA + 1, proximo);
        if (atual !== pedido.current) return;
        const pagina = resposta.slice(0, TAMANHO_PAGINA);
        temMais = resposta.length > TAMANHO_PAGINA;
        proximo += pagina.length;
        // um cadastro feito entre duas páginas desloca a lista; o mesmo registro não entra duas vezes
        const vistos = new Set(lista.map((item) => item.id));
        lista = [...lista, ...pagina.filter((item) => !vistos.has(item.id))];
      } while (temMais && proximo < ate);
      setCarregado({ lista, proximo, temMais, buscar });
    } catch (e) {
      if (atual === pedido.current) setFalha(e);
    }
    if (atual === pedido.current) setCarregando(false);
  }, []);

  useEffect(() => {
    void carregar(buscarPagina, [], 0, 1);
  }, [buscarPagina, carregar]);

  const { lista, proximo, temMais, buscar } = carregado;
  return {
    lista,
    temMais,
    carregando,
    falha,
    carregarMais: () => void carregar(buscar, lista ?? [], proximo, proximo + 1),
    /** Relê desde o início, mantendo a quantidade de páginas que já estava na tela. */
    recarregar: () => void carregar(buscarPagina, [], 0, proximo),
  };
}

export function AvisoListaParcial({ pagina, nome }: { pagina: ReturnType<typeof useListaPaginada>; nome: string }) {
  if (!pagina.temMais || !pagina.lista) return null;
  return (
    <div className="gestao__barra">
      <p aria-live="polite">
        ⚠ Lista parcial: mostrando {pagina.lista.length} {nome}. Há mais — carregue ou refine a busca.
      </p>
      <button type="button" disabled={pagina.carregando} onClick={pagina.carregarMais}>
        {pagina.carregando ? 'Carregando…' : 'Carregar mais'}
      </button>
    </div>
  );
}
