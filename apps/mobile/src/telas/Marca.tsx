import { createContext, useContext } from 'react';
import { Image, Text, View } from 'react-native';
import { useTemaVisual } from '../tema';

/** Endereço `data:` do PNG da loja; null = marca padrão. Fornecido pelo App depois de carregar o logotipo (UX-02). */
export const LogoContext = createContext<string | null>(null);

/**
 * Marca padrão (mesmo símbolo do Web): compacta (só o símbolo) no cabeçalho e completa (símbolo + nome) na entrada.
 * O símbolo usa a cor primária do tema da loja. Com logotipo próprio da loja (PNG), a imagem substitui o símbolo sobre uma
 * placa clara, sem distorcer (resizeMode contain): quadrada na versão compacta, mais larga na completa.
 */
export function Marca({ variante, tamanho = 32 }: { variante: 'completa' | 'compacta'; tamanho?: number }) {
  const { cores } = useTemaVisual();
  const logo = useContext(LogoContext);
  if (logo) {
    const largura = variante === 'compacta' ? tamanho : tamanho * 3;
    return (
      <View style={{ backgroundColor: '#ffffff', borderRadius: 8, padding: 4 }}>
        <Image source={{ uri: logo }} accessibilityRole="image" accessibilityLabel="Logotipo da loja" resizeMode="contain" style={{ width: largura, height: tamanho }} />
      </View>
    );
  }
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
