import { useEffect, useRef, type ReactNode } from 'react';

/**
 * Janela central para editar um item aberto a partir de um cartão (layout F). Fecha com Esc, com o botão ou clicando
 * fora; o foco vai para a janela ao abrir e volta ao cartão de origem ao fechar. Não substitui o modal do PDV.
 */
export function Janela({ titulo, aoFechar, children }: { titulo: string; aoFechar: () => void; children: ReactNode }) {
  const caixa = useRef<HTMLDivElement>(null);
  useEffect(() => {
    const anterior = document.activeElement as HTMLElement | null;
    caixa.current?.focus();
    return () => anterior?.focus?.();
  }, []);
  return (
    <div className="janela" onMouseDown={(e) => e.target === e.currentTarget && aoFechar()}>
      <div
        ref={caixa}
        className="janela__caixa"
        role="dialog"
        aria-modal="true"
        aria-label={titulo}
        tabIndex={-1}
        onKeyDown={(e) => {
          if (e.key === 'Escape') {
            e.stopPropagation();
            aoFechar();
          }
        }}
      >
        <div className="janela__topo">
          <h3>{titulo}</h3>
          <button type="button" onClick={aoFechar}>
            Fechar ✕
          </button>
        </div>
        {children}
      </div>
    </div>
  );
}
