import { Text, View } from 'react-native';
import { useTemaVisual } from '../tema';

/**
 * Marca padrão (mesmo símbolo do Web): compacta (só o símbolo) no cabeçalho e completa (símbolo + nome) na entrada.
 * O símbolo usa a cor primária do tema da loja.
 */
export function Marca({ variante, tamanho = 32 }: { variante: 'completa' | 'compacta'; tamanho?: number }) {
  const { cores } = useTemaVisual();
  const simbolo = (
    <View accessibilityRole="image" accessibilityLabel="Mercadinho" style={{ width: tamanho, height: tamanho, borderRadius: tamanho * 0.22, backgroundColor: cores.primaria, alignItems: 'center', justifyContent: 'center' }}>
      <Text style={{ color: cores.sobrePrimaria, fontWeight: '800', fontSize: tamanho * 0.62, lineHeight: tamanho * 0.75, includeFontPadding: false }}>M</Text>
    </View>
  );
  if (variante === 'compacta') return simbolo;
  return (
    <View style={{ flexDirection: 'row', alignItems: 'center', gap: 10 }}>
      {simbolo}
      <Text style={{ color: cores.texto, fontWeight: '700', fontSize: tamanho * 0.6 }}>Mercadinho</Text>
    </View>
  );
}
