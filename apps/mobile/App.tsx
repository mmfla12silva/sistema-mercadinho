import { consultarSaude, type SaudeResposta } from '@mercadinho/contracts';
import { useEffect, useState } from 'react';
import { SafeAreaView, StyleSheet, Text } from 'react-native';

// 10.0.2.2 é o host da máquina vista pelo emulador Android.
const API_URL = process.env.EXPO_PUBLIC_API_URL ?? 'http://10.0.2.2:8080';

export default function App() {
  const [saude, setSaude] = useState<SaudeResposta | null>(null);
  const [erro, setErro] = useState<string | null>(null);

  useEffect(() => {
    consultarSaude(API_URL)
      .then(setSaude)
      .catch((e: unknown) => setErro(e instanceof Error ? e.message : 'Falha desconhecida'));
  }, []);

  return (
    <SafeAreaView style={styles.tela}>
      <Text style={styles.titulo}>Sistema Mercadinho</Text>
      {saude && <Text>✔ API: {saude.status} · Banco: {saude.banco}</Text>}
      {erro && <Text>✖ API indisponível: {erro}</Text>}
      {!saude && !erro && <Text>Verificando API…</Text>}
    </SafeAreaView>
  );
}

const styles = StyleSheet.create({
  tela: { flex: 1, padding: 24, justifyContent: 'center' },
  titulo: { fontSize: 24, fontWeight: '600', marginBottom: 16 },
});
