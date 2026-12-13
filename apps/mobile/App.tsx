import { useEffect, useState } from 'react';
import { ActivityIndicator, SafeAreaView } from 'react-native';
import { encerrarSessao, restaurarSessao, type SessaoLocal } from './src/dominio/sessao';
import { API_URL, armazenamentoLocal, armazenamentoSeguro } from './src/plataforma';
import { estilos } from './src/tema';
import { Estoque } from './src/telas/Estoque';
import { Login } from './src/telas/Login';

export default function App() {
  const [carregando, setCarregando] = useState(true);
  const [sessao, setSessao] = useState<SessaoLocal | null>(null);
  const [aviso, setAviso] = useState<string | undefined>();
  const [pedirLoja, setPedirLoja] = useState(false);

  useEffect(() => {
    void restaurarSessao(API_URL, armazenamentoSeguro).then((r) => {
      if (r.situacao === 'ativa' || r.situacao === 'offline') setSessao(r.sessao);
      if (r.situacao === 'expirada') setAviso('Sua sessão expirou ou foi revogada. Entre novamente; as pendências deste aparelho foram mantidas.');
      setCarregando(false);
    });
  }, []);

  if (carregando) {
    return (
      <SafeAreaView style={estilos.tela}>
        <ActivityIndicator style={{ marginTop: 48 }} accessibilityLabel="Carregando" />
      </SafeAreaView>
    );
  }
  if (!sessao) {
    return <Login aviso={aviso} pedirLoja={pedirLoja} aoEntrar={(s) => { setAviso(undefined); setPedirLoja(false); setSessao(s); }} />;
  }
  return (
    <Estoque
      key={`${sessao.sessao.loja.id}:${sessao.sessao.usuario.id}`}
      sessao={sessao}
      aoAtualizarSessao={setSessao}
      aoExpirar={() => {
        setAviso('Sua sessão expirou ou foi revogada. Entre novamente; as pendências deste aparelho foram mantidas.');
        setSessao(null);
      }}
      aoSair={(trocarLoja) => {
        // O logout apaga o token e o catálogo deste usuário; só a fila com pendências fica, isolada por loja e usuário.
        void encerrarSessao(sessao, API_URL, armazenamentoSeguro, fetch, armazenamentoLocal);
        setAviso(trocarLoja ? 'Informe a loja para a nova sessão.' : undefined);
        setPedirLoja(!!trocarLoja);
        setSessao(null);
      }}
    />
  );
}
