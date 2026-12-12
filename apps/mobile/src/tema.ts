import { StyleSheet, useWindowDimensions } from 'react-native';

export const cores = {
  fundo: '#f5f6f8', superficie: '#ffffff', texto: '#1b1f24', suave: '#5b6470', borda: '#d3d8de',
  primaria: '#0b6b3a', sobrePrimaria: '#ffffff', erro: '#b3261e', aviso: '#8a5a00', ok: '#0b6b3a',
};

/** Celular até 767 dp; tablet a partir de 768 dp (duas colunas). */
export function useLayout() {
  const { width } = useWindowDimensions();
  return { tablet: width >= 768, largura: width };
}

export const estilos = StyleSheet.create({
  tela: { flex: 1, backgroundColor: cores.fundo },
  conteudo: { padding: 16, gap: 12 },
  titulo: { fontSize: 22, fontWeight: '700', color: cores.texto },
  subtitulo: { fontSize: 16, fontWeight: '600', color: cores.texto },
  texto: { fontSize: 15, color: cores.texto },
  suave: { fontSize: 13, color: cores.suave },
  cartao: { backgroundColor: cores.superficie, borderRadius: 10, borderWidth: 1, borderColor: cores.borda, padding: 12, gap: 8 },
  campo: { borderWidth: 1, borderColor: cores.borda, borderRadius: 8, paddingHorizontal: 12, paddingVertical: 10, fontSize: 16, backgroundColor: cores.superficie, minHeight: 48, color: cores.texto },
  botao: { backgroundColor: cores.primaria, borderRadius: 8, minHeight: 48, paddingHorizontal: 16, alignItems: 'center', justifyContent: 'center' },
  botaoTexto: { color: cores.sobrePrimaria, fontWeight: '600', fontSize: 16 },
  botaoSecundario: { borderWidth: 1, borderColor: cores.primaria, borderRadius: 8, minHeight: 48, paddingHorizontal: 16, alignItems: 'center', justifyContent: 'center' },
  botaoSecundarioTexto: { color: cores.primaria, fontWeight: '600', fontSize: 16 },
  linha: { flexDirection: 'row', gap: 8, alignItems: 'center' },
  erro: { color: cores.erro, fontSize: 14 },
});
