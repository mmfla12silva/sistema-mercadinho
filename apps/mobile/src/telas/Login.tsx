import { classificarFalhaDeAcesso, type FalhaDeAcesso } from '@mercadinho/contracts';
import { useState } from 'react';
import { ActivityIndicator, Pressable, SafeAreaView, ScrollView, Text, TextInput } from 'react-native';
import { fazerLogin, type SessaoLocal } from '../dominio/sessao';
import { API_URL, armazenamentoLocal, armazenamentoSeguro } from '../plataforma';
import { estilos } from '../tema';

interface Props {
  aviso?: string;
  /** Pede a loja desde o início (troca de loja); sem isso o campo aparece só quando a API o exige. */
  pedirLoja?: boolean;
  aoEntrar: (s: SessaoLocal) => void;
}

/**
 * Entrada do app de estoque (AUTH-02). O primeiro acesso exige a API: sem rede ou com a API fora do ar nada é liberado
 * e o que foi digitado fica na tela para tentar de novo. A API decide quem entra e em qual loja.
 */
export function Login({ aviso, pedirLoja = false, aoEntrar }: Props) {
  const [email, setEmail] = useState('');
  const [senha, setSenha] = useState('');
  const [lojaId, setLojaId] = useState('');
  const [mostrarLoja, setMostrarLoja] = useState(pedirLoja);
  const [falha, setFalha] = useState<FalhaDeAcesso | null>(null);
  const [carregando, setCarregando] = useState(false);
  const bloqueado = carregando || !email || !senha || (mostrarLoja && !lojaId.trim());

  async function enviar() {
    if (bloqueado) return;
    setFalha(null);
    setCarregando(true);
    try {
      const sessao = await fazerLogin(
        { email: email.trim(), senha, ...(lojaId.trim() ? { lojaId: lojaId.trim() } : {}) },
        API_URL,
        armazenamentoSeguro,
        fetch,
        armazenamentoLocal,
      );
      setSenha('');
      aoEntrar(sessao);
    } catch (e) {
      const f = classificarFalhaDeAcesso(e, { noLogin: true });
      if (f.tipo === 'loja-obrigatoria' || f.tipo === 'sem-acesso') setMostrarLoja(true);
      if (f.tipo === 'credenciais') setSenha('');
      setFalha(f);
    } finally {
      setCarregando(false);
    }
  }

  return (
    <SafeAreaView style={estilos.tela}>
      <ScrollView contentContainerStyle={[estilos.conteudo, { maxWidth: 480, width: '100%', alignSelf: 'center' }]} keyboardShouldPersistTaps="handled">
        <Text style={estilos.titulo} accessibilityRole="header">Mercadinho · Estoque</Text>
        {aviso && <Text style={estilos.erro} accessibilityLiveRegion="polite">{aviso}</Text>}
        <TextInput style={estilos.campo} placeholder="E-mail" accessibilityLabel="E-mail" autoCapitalize="none" keyboardType="email-address" autoComplete="email" value={email} onChangeText={setEmail} />
        <TextInput style={estilos.campo} placeholder="Senha" accessibilityLabel="Senha" secureTextEntry autoComplete="current-password" value={senha} onChangeText={setSenha} onSubmitEditing={() => void enviar()} />
        {mostrarLoja && (
          <TextInput style={estilos.campo} placeholder="Código da loja" accessibilityLabel="Código da loja" autoCapitalize="none" autoCorrect={false} value={lojaId} onChangeText={setLojaId} onSubmitEditing={() => void enviar()} />
        )}
        {falha && <Text style={estilos.erro} accessibilityLiveRegion="assertive">{falha.mensagem}</Text>}
        <Pressable accessibilityRole="button" accessibilityState={{ disabled: bloqueado, busy: carregando }} disabled={bloqueado} style={[estilos.botao, bloqueado && { opacity: 0.5 }]} onPress={() => void enviar()}>
          {carregando ? <ActivityIndicator color="#fff" accessibilityLabel="Entrando" /> : <Text style={estilos.botaoTexto}>{falha?.podeTentarDeNovo ? 'Tentar novamente' : 'Entrar'}</Text>}
        </Pressable>
      </ScrollView>
    </SafeAreaView>
  );
}
