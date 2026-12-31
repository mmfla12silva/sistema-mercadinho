import { useRef, type ReactNode } from 'react';
import { useJanelaModal } from './useJanelaModal';

/**
 * Janela central para editar um item aberto a partir de um cartão (layout F). Fecha com Esc, com o botão ou clicando
 * fora; o foco vai para a janela ao abrir, fica preso nela e volta ao cartão de origem ao fechar.
 */
export function Janela({ titulo, aoFechar, children }: { titulo: string; aoFechar: () => void; children: ReactNode }) {
  const caixa = useRef<HTMLDivElement>(null);
  useJanelaModal(caixa);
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
