import { CameraView, useCameraPermissions } from 'expo-camera';
import { useRef } from 'react';
import { Pressable, Text, View } from 'react-native';
import { useTemaVisual } from '../tema';

/** Lê código de barras com a câmera. Ignora leituras repetidas do mesmo código em sequência. */
export function LeitorCamera({ aoLer, aoFechar }: { aoLer: (codigo: string) => void; aoFechar: () => void }) {
  const { estilos } = useTemaVisual();
  const [permissao, pedir] = useCameraPermissions();
  const ultimo = useRef<{ codigo: string; em: number } | null>(null);

  if (!permissao) return <Text style={estilos.suave}>Verificando permissão da câmera…</Text>;
  if (!permissao.granted) {
    return (
      <View style={estilos.cartao}>
        <Text style={estilos.texto}>A câmera é necessária para ler códigos de barras. Você pode digitar o código no lugar.</Text>
        <Pressable accessibilityRole="button" style={estilos.botao} onPress={() => void pedir()}>
          <Text style={estilos.botaoTexto}>Permitir câmera</Text>
        </Pressable>
        <Pressable accessibilityRole="button" style={estilos.botaoSecundario} onPress={aoFechar}>
          <Text style={estilos.botaoSecundarioTexto}>Digitar o código</Text>
        </Pressable>
      </View>
    );
  }
  return (
    <View style={{ gap: 8 }}>
      <CameraView
        style={{ height: 240, borderRadius: 10, overflow: 'hidden' }}
        facing="back"
        barcodeScannerSettings={{ barcodeTypes: ['ean13', 'ean8', 'upc_a', 'upc_e', 'code128', 'code39'] }}
        onBarcodeScanned={({ data }) => {
          const agora = Date.now();
          if (ultimo.current && ultimo.current.codigo === data && agora - ultimo.current.em < 2000) return;
          ultimo.current = { codigo: data, em: agora };
          aoLer(data);
        }}
      />
      <Pressable accessibilityRole="button" style={estilos.botaoSecundario} onPress={aoFechar}>
        <Text style={estilos.botaoSecundarioTexto}>Fechar câmera</Text>
      </Pressable>
    </View>
  );
}
