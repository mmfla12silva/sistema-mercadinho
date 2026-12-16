/** Cor estável por texto para ícones de produto: o catálogo ainda não tem foto nem categoria. */
export function coresDoTexto(texto: string): { background: string; color: string } {
  let h = 0;
  for (const c of texto) h = (h * 31 + c.charCodeAt(0)) % 360;
  return { background: `hsl(${h} 70% 91%)`, color: `hsl(${h} 60% 26%)` };
}
