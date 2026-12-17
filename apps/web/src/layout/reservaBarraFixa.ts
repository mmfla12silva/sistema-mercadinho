import { useEffect } from 'react';

/**
 * Reserva, no fim da página, o espaço de uma barra fixa de altura variável (por exemplo, o total do PDV, que quebra em
 * mais linhas no tablet), para o último item nunca ficar escondido atrás dela. Grava a altura na variável CSS dada, no
 * ancestral que casa com `raizSeletor`; vale `0px` quando a barra não é fixa (layout de duas colunas).
 */
export function useReservaBarraFixa(barra: HTMLElement | null, raizSeletor: string, variavel: string): void {
  useEffect(() => {
    const raiz = barra?.closest<HTMLElement>(raizSeletor);
    if (!barra || !raiz) return;
    const medir = () => raiz.style.setProperty(variavel, getComputedStyle(barra).position === 'fixed' ? `${barra.offsetHeight}px` : '0px');
    medir();
    window.addEventListener('resize', medir);
    const observador = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(medir);
    observador?.observe(barra);
    return () => {
      window.removeEventListener('resize', medir);
      observador?.disconnect();
      raiz.style.removeProperty(variavel);
    };
  }, [barra, raizSeletor, variavel]);
}
