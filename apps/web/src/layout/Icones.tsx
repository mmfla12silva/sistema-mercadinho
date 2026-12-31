import type { ReactNode } from 'react';

/**
 * Ícones do menu em traço simples (24x24, `currentColor`), no lugar dos emojis, que mudam de forma e cor entre
 * Windows, Android e iOS. Decorativos: o rótulo do item é quem nomeia o botão, por isso ficam com `aria-hidden`.
 * Chave = id do item de menu. Id sem ícone aqui cai no símbolo de texto que o item informar.
 */
const TRACOS: Record<string, ReactNode> = {
  pdv: (
    <>
      <path d="M3 4h2l2.2 10.2a1 1 0 0 0 1 .8h8.6a1 1 0 0 0 1-.76L20 8H6.2" />
      <circle cx="9" cy="19" r="1.4" />
      <circle cx="17" cy="19" r="1.4" />
    </>
  ),
  devolucao: (
    <>
      <path d="M9 7 4 12l5 5" />
      <path d="M4 12h10a6 6 0 0 1 6 6v1" />
    </>
  ),
  contingencia: (
    <>
      <circle cx="12" cy="12" r="8.5" />
      <path d="M12 7.5V12l3 2" />
    </>
  ),
  perifericos: (
    <>
      <path d="M7 9V4h10v5" />
      <rect x="4" y="9" width="16" height="8" rx="2" />
      <path d="M7 14h10v6H7z" />
    </>
  ),
  recebimento: (
    <>
      <path d="M2.5 6h11v10h-11zM13.5 9.5h4l3 3V16h-7" />
      <circle cx="6.5" cy="17.5" r="1.6" />
      <circle cx="17" cy="17.5" r="1.6" />
    </>
  ),
  contagem: (
    <>
      <path d="M12 3 4 7v10l8 4 8-4V7z" />
      <path d="M4 7l8 4 8-4M12 11v10" />
    </>
  ),
  produtos: (
    <>
      <path d="M3.5 12.2 12 3.7h7.5v7.5L11 19.7a1.4 1.4 0 0 1-2 0l-5.5-5.5a1.4 1.4 0 0 1 0-2z" />
      <circle cx="15.5" cy="8" r="1.2" />
    </>
  ),
  financeiro: (
    <>
      <rect x="3" y="6" width="18" height="12" rx="2" />
      <circle cx="12" cy="12" r="2.5" />
      <path d="M6.5 9.5v.01M17.5 14.5v.01" />
    </>
  ),
  painel: (
    <>
      <path d="M4 20V4M4 20h16" />
      <path d="M8 16v-4M12 16V8M16 16v-6" />
    </>
  ),
  acesso: (
    <>
      <circle cx="8" cy="12" r="3.5" />
      <path d="M11.5 12H21M17.5 12v3M20.5 12v2" />
    </>
  ),
  aparencia: (
    <>
      <path d="M12 3a9 9 0 1 0 0 18c1.3 0 2-.8 2-1.7 0-1.4-1.3-1.6-1.3-2.8 0-.9.7-1.5 1.6-1.5H17a4 4 0 0 0 4-4C21 6.6 17 3 12 3z" />
      <circle cx="7.8" cy="11" r="1" />
      <circle cx="10.5" cy="7.2" r="1" />
      <circle cx="15" cy="7.8" r="1" />
    </>
  ),
};

export function Icone({ id, alternativo }: { id: string; alternativo: string }) {
  const tracos = TRACOS[id];
  if (!tracos) return <>{alternativo}</>;
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" focusable="false" aria-hidden="true">
      {tracos}
    </svg>
  );
}
