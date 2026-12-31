import { useEffect, type RefObject } from 'react';

const FOCAVEIS = 'a[href], button, input, select, textarea, summary, [tabindex]';

function focaveis(caixa: HTMLElement) {
  return [...caixa.querySelectorAll<HTMLElement>(FOCAVEIS)].filter(
    (e) => e.tabIndex >= 0 && !e.matches(':disabled') && !e.closest('details:not([open]) > :not(summary)'),
  );
}

/**
 * Comportamento comum das janelas modais: enquanto `ativa`, o resto da tela fica inerte (sem foco, clique nem leitor
 * de tela), o Tab circula dentro da caixa e, ao fechar, o foco volta para onde estava.
 */
export function useJanelaModal(ref: RefObject<HTMLElement | null>, ativa = true) {
  useEffect(() => {
    const caixa = ref.current;
    if (!ativa || !caixa) return;
    const anterior = document.activeElement as HTMLElement | null;
    // Inerte em tudo que não é ancestral da caixa. Só desfaz o que esta janela marcou (há janela sobre janela).
    const marcados: Element[] = [];
    for (let no: Element = caixa; no !== document.body && no.parentElement; no = no.parentElement) {
      for (const irmao of no.parentElement.children) {
        if (irmao !== no && !irmao.hasAttribute('inert')) {
          irmao.setAttribute('inert', '');
          marcados.push(irmao);
        }
      }
    }
    if (!caixa.contains(document.activeElement)) caixa.focus();

    function circular(e: KeyboardEvent) {
      if (e.key !== 'Tab') return;
      const lista = focaveis(caixa!);
      const atual = lista.indexOf(document.activeElement as HTMLElement);
      // Sem item atual (foco na própria caixa): Tab segue para o primeiro, Shift+Tab para o último.
      const saindo = e.shiftKey ? atual <= 0 : atual === lista.length - 1;
      if (lista.length === 0 || !saindo) return;
      e.preventDefault();
      lista[e.shiftKey ? lista.length - 1 : 0]!.focus();
    }
    caixa.addEventListener('keydown', circular);

    return () => {
      caixa.removeEventListener('keydown', circular);
      marcados.forEach((e) => e.removeAttribute('inert'));
      anterior?.focus?.();
    };
  }, [ref, ativa]);
}
