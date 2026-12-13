import { ErroApi } from '@mercadinho/contracts';
import { useState } from 'react';
import { ActivityIndicator, Pressable, SafeAreaView, ScrollView, Text, TextInput } from 'react-native';
import { fazerLogin, type SessaoLocal } from '../dominio/sessao';
import { API_URL, armazenamentoLocal, armazenamentoSeguro } from '../plataforma';
import { useTemaVisual } from '../tema';
import { Marca } from './Marca';

function mensagem(e: unknown): string {
  if (e instanceof ErroApi) {
    if (e.codigo === 'CREDENCIAIS_INVALIDAS') return 'E-mail ou senha inválidos.';
    return e.message;
  }
  return 'Não foi possível falar com o servidor. O primeiro acesso exige conexão; verifique a rede e tente de novo.';
}

export function Login({ aviso, aoEntrar }: { aviso?: string; aoEntrar: (s: SessaoLocal) => void }) {
  const { estilos } = useTemaVisual();
  const [email, setEmail] = useState('');
  const [senha, setSenha] = useState('');
  const [lojaId, setLojaId] = useState('');
  const [erro, setErro] = useState<string | null>(null);
  const [carregando, setCarregando] = useState(false);

  async function enviar() {
    setErro(null);
    setCarregando(true);
    try {
      aoEntrar(await fazerLogin({ email: email.trim(), senha, ...(lojaId.trim() ? { lojaId: lojaId.trim() } : {}) }, API_URL, armazenamentoSeguro, fetch, armazenamentoLocal));
    } catch (e) {
      setErro(mensagem(e));
    } finally {
      setCarregando(false);
    }
  }

  return (
    <SafeAreaView style={estilos.tela}>
      <ScrollView contentContainerStyle={[estilos.conteudo, { maxWidth: 480, width: '100%', alignSelf: 'center' }]} keyboardShouldPersistTaps="handled">
        <Marca variante="completa" tamanho={40} />
        <Text style={estilos.titulo} accessibilityRole="header">Estoque</Text>
        {aviso && <Text style={estilos.erro} accessibilityLiveRegion="polite">{aviso}</Text>}
        <TextInput style={estilos.campo} placeholder="E-mail" accessibilityLabel="E-mail" autoCapitalize="none" keyboardType="email-address" autoComplete="email" value={email} onChangeText={setEmail} />
        <TextInput style={estilos.campo} placeholder="Senha" accessibilityLabel="Senha" secureTextEntry autoComplete="current-password" value={senha} onChangeText={setSenha} onSubmitEditing={() => void enviar()} />
        <TextInput style={estilos.campo} placeholder="Código da loja (só se tiver mais de uma)" accessibilityLabel="Código da loja" autoCapitalize="none" value={lojaId} onChangeText={setLojaId} />
        {erro && <Text style={estilos.erro} accessibilityLiveRegion="assertive">{erro}</Text>}
        <Pressable accessibilityRole="button" accessibilityState={{ disabled: carregando || !email || !senha }} disabled={carregando || !email || !senha} style={[estilos.botao, (carregando || !email || !senha) && { opacity: 0.5 }]} onPress={() => void enviar()}>
          {carregando ? <ActivityIndicator color="#fff" /> : <Text style={estilos.botaoTexto}>Entrar</Text>}
        </Pressable>
      </ScrollView>
    </SafeAreaView>
  );
}
