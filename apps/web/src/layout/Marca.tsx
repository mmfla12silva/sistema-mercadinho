/**
 * Marca padrão do sistema, usada quando a loja não fornece arquivo próprio. Duas versões com a mesma proporção do
 * símbolo: completa (símbolo + nome) para cabeçalhos largos e tela de entrada, compacta (só o símbolo) para
 * cabeçalhos estreitos, barra do Mobile e ícone do aplicativo. Cores pela variável do tema, com `cor` fixa só no
 * ícone do aplicativo (public/icons/icon.svg).
 */
export function Simbolo({ tamanho = 32, fundo = 'var(--cor-primaria)', traco = '#FFFFFF' }: { tamanho?: number; fundo?: string; traco?: string }) {
  return (
    <svg width={tamanho} height={tamanho} viewBox="0 0 64 64" role="img" aria-label="Mercadinho" focusable="false">
      <rect width="64" height="64" rx="14" fill={fundo} />
      <path d="M14 48V18h8l10 17 10-17h8v30h-7V31l-8 13h-6l-8-13v17z" fill={traco} />
    </svg>
  );
}

export function Marca({ variante, nomeLoja }: { variante: 'completa' | 'compacta'; nomeLoja?: string }) {
  if (variante === 'compacta') return <Simbolo />;
  return (
    <span className="marca">
      <Simbolo />
      <span className="marca__nome">
        <strong>Mercadinho</strong>
        {nomeLoja && <small>{nomeLoja}</small>}
      </span>
    </span>
  );
}
