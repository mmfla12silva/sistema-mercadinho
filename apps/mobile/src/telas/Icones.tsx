import type { ReactNode } from 'react';
import Svg, { Circle, Path } from 'react-native-svg';

/**
 * Ícones da barra inferior em traço simples (24x24), os mesmos do Web (apps/web/src/layout/Icones.tsx) no lugar dos
 * emojis, que mudam de forma e cor entre aparelhos. Decorativos: o rótulo da aba é quem nomeia o botão, por isso o
 * `Svg` fica fora da árvore de acessibilidade. Chave = id do item de navegação.
 */
const TRACOS: Record<string, (cor: string) => ReactNode> = {
  CONTAGEM: () => (
    <>
      <Path d="M12 3 4 7v10l8 4 8-4V7z" />
      <Path d="M4 7l8 4 8-4M12 11v10" />
    </>
  ),
  RECEBIMENTO: () => (
    <>
      <Path d="M3 7h11v9H3z" />
      <Path d="M14 10h4l3 3v3h-7z" />
      <Circle cx="7" cy="18" r="1.6" />
      <Circle cx="17" cy="18" r="1.6" />
    </>
  ),
  FILA: () => (
    <>
      <Circle cx="12" cy="12" r="8.5" />
      <Path d="M12 7.5V12l3 2" />
    </>
  ),
};

export function Icone({ id, cor, tamanho = 24, alternativo }: { id: string; cor: string; tamanho?: number; alternativo: string }) {
  const tracos = TRACOS[id];
  if (!tracos) return <>{alternativo}</>;
  return (
    <Svg width={tamanho} height={tamanho} viewBox="0 0 24 24" fill="none" stroke={cor} strokeWidth={1.8} strokeLinecap="round" strokeLinejoin="round" accessibilityElementsHidden importantForAccessibility="no-hide-descendants">
      {tracos(cor)}
    </Svg>
  );
}
