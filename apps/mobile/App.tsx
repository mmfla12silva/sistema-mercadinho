import { useEffect, useState } from 'react';
import { ActivityIndicator, SafeAreaView } from 'react-native';
import { encerrarSessao, restaurarSessao, type SessaoLocal } from './src/dominio/sessao';
import { carregarLogo, logoDaUltimaLoja } from './src/dominio/logo';
import { carregarTema, temaDaUltimaLoja } from './src/dominio/tema';
import { API_URL, armazenamentoLocal, armazenamentoSeguro } from './src/plataforma';
import { TemaContext, useCriarTemaVisual } from './src/tema';
import { Estoque } from './src/telas/Estoque';
import { Login } from './src/telas/Login';
import { LogoContext } from './src/telas/Marca';
import { COR_PRIMARIA_PADRAO } from '@mercadinho/contracts';

export default function App() {
  const [carregando, setCarregando] = useState(true);
  const [sessao, setSessao] = useState<SessaoLocal | null>(null);
  const [aviso, setAviso] = useState<string | undefined>();
  const [corPrimaria, setCorPrimaria] = useState<string>(COR_PRIMARIA_PADRAO);
  const [logoUrl, setLogoUrl] = useState<string | null>(null);
  const tema = useCriarTemaVisual(corPrimaria);
  const lojaId = sessao?.sessao.loja.id;
  const token = sessao?.token;

  // Tema da loja: a cópia do aparelho pinta na hora, a API confirma quando há rede (UX-02).
  useEffect(() => {
    let ativo = true;
    if (!lojaId || !token) {
      void temaDaUltimaLoja(armazenamentoLocal).then((t) => ativo && setCorPrimaria(t.corPrimaria));
    } else {
      void carregarTema({ arm: armazenamentoLocal, lojaId, token, baseUrl: API_URL }, (t) => ativo && setCorPrimaria(t.corPrimaria));
    }
    return () => {
      ativo = false;
    };
  }, [lojaId, token]);

  // Logotipo da loja (só PNG no Mobile): mesma regra do tema, cópia do aparelho primeiro e a API confirma com rede.
  useEffect(() => {
    let ativo = true;
    if (!lojaId || !token) {
      void logoDaUltimaLoja(armazenamentoLocal).then((l) => ativo && setLogoUrl(l.url));
    } else {
      void carregarLogo({ arm: armazenamentoLocal, lojaId, token, baseUrl: API_URL }, (l) => ativo && setLogoUrl(l.url));
    }
    return () => {
      ativo = false;
    };
  }, [lojaId, token]);

  useEffect(() => {
    void restaurarSessao(API_URL, armazenamentoSeguro).then((r) => {
      if (r.situacao === 'ativa' || r.situacao === 'offline') setSessao(r.sessao);
      if (r.situacao === 'expirada') setAviso('Sua sessão expirou ou foi revogada. Entre novamente; as pendências deste aparelho foram mantidas.');
      setCarregando(false);
    });
  }, []);

  let tela;
  if (carregando) {
    tela = (
      <SafeAreaView style={tema.estilos.tela}>
        <ActivityIndicator style={{ marginTop: 48 }} accessibilityLabel="Carregando" />
      </SafeAreaView>
    );
  } else if (!sessao) {
    tela = <Login aviso={aviso} aoEntrar={(s) => { setAviso(undefined); setSessao(s); }} />;
  } else {
    tela = (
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
        setSessao(null);
      }}
    />
    );
  }
  return (
    <TemaContext.Provider value={tema}>
      <LogoContext.Provider value={logoUrl}>{tela}</LogoContext.Provider>
    </TemaContext.Provider>
  );
}
