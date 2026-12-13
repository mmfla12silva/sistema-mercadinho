import { clienteCatalogo, clienteEstoque, ErroApi, temPermissao, type Produto } from '@mercadinho/contracts';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { ActivityIndicator, Alert, AppState, KeyboardAvoidingView, Platform, Pressable, SafeAreaView, ScrollView, Text, TextInput, View } from 'react-native';
import { lerCatalogo, localizarProduto, sincronizarCatalogo } from '../dominio/catalogo';
import { FilaOperacoes, type OperacaoFila } from '../dominio/fila';
import { enviadorEstoque, novaContagem, novoRecebimento } from '../dominio/operacoes';
import { interpretarQuantidade } from '../dominio/quantidade';
import { escopoDe, revalidarSessao, type SessaoLocal } from '../dominio/sessao';
import { API_URL, armazenamentoLocal, armazenamentoSeguro, novaChaveOperacao } from '../plataforma';
import { useLayout, useTemaVisual } from '../tema';
import { LeitorCamera } from './Camera';
import { Marca } from './Marca';

type Modo = 'CONTAGEM' | 'RECEBIMENTO';

const ROTULO_ESTADO: Record<OperacaoFila['estado'], string> = {
  PENDENTE: 'Pendente de envio',
  ENVIANDO: 'Enviando…',
  ENVIADA: 'Enviada',
  REJEITADA: 'Rejeitada pela API',
  CONFLITO: 'Conflito',
  SEM_PERMISSAO: 'Sem permissão',
};

const quando = (iso?: string) => (iso ? new Date(iso).toLocaleString('pt-BR') : 'nunca');

interface Props {
  sessao: SessaoLocal;
  aoAtualizarSessao: (s: SessaoLocal) => void;
  aoExpirar: () => void;
  aoSair: (trocarLoja?: boolean) => void;
}

export function Estoque({ sessao, aoAtualizarSessao, aoExpirar, aoSair }: Props) {
  const { tablet } = useLayout();
  const { cores, estilos } = useTemaVisual();
  /** Telas estreitas mostram um painel por vez (barra inferior); tablets mostram operação e fila lado a lado. */
  const [painel, setPainel] = useState<'operacao' | 'fila'>('operacao');
  const escopo = useMemo(() => escopoDe(sessao), [sessao.sessao.loja.id, sessao.sessao.usuario.id]);
  const fila = useMemo(() => new FilaOperacoes(armazenamentoLocal, escopo), [escopo]);
  const [pronta, setPronta] = useState(false);
  const [, redesenhar] = useState(0);
  const [online, setOnline] = useState<boolean | null>(null);
  const [sincronizando, setSincronizando] = useState(false);
  const [catalogoEm, setCatalogoEm] = useState<string | undefined>();

  const [modo, setModo] = useState<Modo>('CONTAGEM');
  const [camera, setCamera] = useState(false);
  const [termo, setTermo] = useState('');
  const [buscando, setBuscando] = useState(false);
  const [resultados, setResultados] = useState<Produto[]>([]);
  const [origem, setOrigem] = useState<'rede' | 'local' | null>(null);
  const [produto, setProduto] = useState<Produto | null>(null);
  const [quantidade, setQuantidade] = useState('');
  const [motivo, setMotivo] = useState('');
  const [custo, setCusto] = useState('');
  const [documento, setDocumento] = useState('');
  const [mensagem, setMensagem] = useState<{ texto: string; erro?: boolean } | null>(null);

  const sessaoRef = useRef(sessao);
  sessaoRef.current = sessao;

  const podeContar = temPermissao(sessao.sessao, 'CONTAGEM_REGISTRAR');
  const podeReceber = temPermissao(sessao.sessao, 'ESTOQUE_MOVIMENTAR');
  const modoEfetivo: Modo = modo === 'CONTAGEM' && !podeContar && podeReceber ? 'RECEBIMENTO' : modo;

  const catalogoApi = () => clienteCatalogo(sessaoRef.current.sessao.loja.id, sessaoRef.current.token, API_URL);
  const estoqueApi = () => clienteEstoque(sessaoRef.current.sessao.loja.id, sessaoRef.current.token, API_URL);

  useEffect(() => {
    let ativo = true;
    void (async () => {
      await fila.carregar();
      const cat = await lerCatalogo(armazenamentoLocal, escopo);
      if (!ativo) return;
      setCatalogoEm(cat?.atualizadoEm);
      setPronta(true);
    })();
    return () => {
      ativo = false;
    };
  }, [fila, escopo]);

  /** Revalida a sessão, envia a fila (mesmas chaves, sem duplicar) e atualiza o catálogo local. */
  const sincronizar = useCallback(async () => {
    setSincronizando(true);
    try {
      const rev = await revalidarSessao(sessaoRef.current, API_URL, armazenamentoSeguro);
      if (rev === 'expirada') {
        aoExpirar();
        return;
      }
      if (rev === 'offline') {
        setOnline(false);
        return;
      }
      setOnline(true);
      aoAtualizarSessao(rev);
      const r = await fila.sincronizar(enviadorEstoque(estoqueApi()));
      if (r.interrompidaPor === 'sessao') {
        aoExpirar();
        return;
      }
      if (r.interrompidaPor === 'rede') setOnline(false);
      else {
        try {
          const cat = await sincronizarCatalogo(catalogoApi(), armazenamentoLocal, escopo);
          setCatalogoEm(cat.atualizadoEm);
        } catch {
          // o catálogo antigo continua valendo
        }
      }
    } finally {
      setSincronizando(false);
      redesenhar((n) => n + 1);
    }
  }, [fila, escopo]);

  useEffect(() => {
    if (!pronta) return;
    void sincronizar();
    const intervalo = setInterval(() => void sincronizar(), 30_000);
    const assinatura = AppState.addEventListener('change', (e) => e === 'active' && void sincronizar());
    return () => {
      clearInterval(intervalo);
      assinatura.remove();
    };
  }, [pronta, sincronizar]);

  async function buscar(texto: string) {
    const t = texto.trim();
    if (!t) return;
    setBuscando(true);
    setMensagem(null);
    setProduto(null);
    try {
      const r = await localizarProduto(catalogoApi(), armazenamentoLocal, escopo, t);
      setOrigem(r.origem);
      setResultados(r.produtos);
      setOnline(r.origem === 'rede' ? true : false);
      if (r.produtos.length === 1) setProduto(r.produtos[0] ?? null);
      else if (r.produtos.length === 0) setMensagem({ texto: `Nenhum produto encontrado para "${t}".`, erro: true });
    } catch (e) {
      if (e instanceof ErroApi && e.status === 401) return aoExpirar();
      setResultados([]);
      setMensagem({ texto: e instanceof ErroApi && e.status === 403 ? 'Seu perfil não tem acesso ao catálogo.' : (e as Error).message, erro: true });
    } finally {
      setBuscando(false);
    }
  }

  async function confirmar() {
    if (!produto) return;
    const q = interpretarQuantidade(quantidade, produto.unidade, { permitirZero: modoEfetivo === 'CONTAGEM' });
    if (!q.ok) return setMensagem({ texto: q.erro, erro: true });
    let operacao;
    if (modoEfetivo === 'CONTAGEM') {
      const m = motivo.trim();
      if (m && (m.length < 3 || m.length > 200)) return setMensagem({ texto: 'O motivo deve ter de 3 a 200 caracteres.', erro: true });
      operacao = novaContagem(novaChaveOperacao(), produto, q.valor, m);
    } else {
      const c = Number(custo.replace(',', '.'));
      if (!/^\d+([.,]\d{1,4})?$/.test(custo.trim()) || !Number.isFinite(c)) return setMensagem({ texto: 'Informe o custo unitário (até 4 casas).', erro: true });
      operacao = novoRecebimento(novaChaveOperacao(), produto, q.valor, c, documento);
    }
    // Primeiro grava na fila do aparelho (sobrevive a queda e reinício); depois tenta enviar.
    const op = await fila.enfileirar(operacao);
    setQuantidade('');
    setMotivo('');
    setCusto('');
    setProduto(null);
    setResultados([]);
    setTermo('');
    setMensagem({ texto: 'Registrado no aparelho. Enviando…' });
    redesenhar((n) => n + 1);
    await sincronizar();
    const atual = fila.listar().find((o) => o.chaveOperacao === op.chaveOperacao);
    if (atual?.estado === 'ENVIADA') setMensagem({ texto: `API: ${atual.retorno}` });
    else if (atual && atual.estado !== 'PENDENTE' && atual.estado !== 'ENVIANDO') setMensagem({ texto: `${ROTULO_ESTADO[atual.estado]}: ${atual.erro ?? ''}`, erro: true });
    else setMensagem({ texto: 'Sem conexão: a operação ficou na fila e será enviada ao reconectar.' });
  }

  function sair(trocarLoja = false) {
    const { pendentes, comProblema } = fila.resumo();
    const aviso = pendentes + comProblema > 0
      ? `Há ${pendentes + comProblema} operação(ões) não concluída(s). Elas continuam guardadas neste aparelho apenas para ${sessao.sessao.usuario.nome} e serão enviadas no próximo acesso. Sair mesmo assim?`
      : 'Encerrar a sessão neste aparelho?';
    Alert.alert(trocarLoja ? 'Trocar de loja' : 'Sair', aviso, [{ text: 'Cancelar', style: 'cancel' }, { text: trocarLoja ? 'Trocar' : 'Sair', style: 'destructive', onPress: () => aoSair(trocarLoja) }]);
  }

  const resumo = fila.resumo();
  const operacoes = [...fila.listar()].reverse();

  const painelOperacao = (
    <View style={estilos.cartao}>
      <Text style={estilos.subtitulo} accessibilityRole="header">{modoEfetivo === 'CONTAGEM' ? 'Contagem de estoque' : 'Recebimento de mercadoria'}</Text>
      {!podeContar && !podeReceber && <Text style={estilos.erro}>Seu perfil não pode registrar contagem nem recebimento. Peça acesso a um gerente.</Text>}

      {(podeContar || podeReceber) && (
        <>
          {camera ? (
            <LeitorCamera
              aoFechar={() => setCamera(false)}
              aoLer={(codigo) => {
                setCamera(false);
                setTermo(codigo);
                void buscar(codigo);
              }}
            />
          ) : (
            <Pressable accessibilityRole="button" style={estilos.botao} onPress={() => setCamera(true)}>
              <Text style={estilos.botaoTexto}>Ler código com a câmera</Text>
            </Pressable>
          )}
          <View style={estilos.linha}>
            <TextInput style={[estilos.campo, { flex: 1 }]} placeholder="Digite código de barras, SKU ou nome" accessibilityLabel="Buscar produto" value={termo} onChangeText={setTermo} onSubmitEditing={() => void buscar(termo)} returnKeyType="search" autoCapitalize="none" />
            <Pressable accessibilityRole="button" accessibilityLabel="Buscar" style={estilos.botaoSecundario} onPress={() => void buscar(termo)}>
              <Text style={estilos.botaoSecundarioTexto}>Buscar</Text>
            </Pressable>
          </View>
          {buscando && <ActivityIndicator />}
          {origem === 'local' && <Text style={{ color: cores.aviso, fontSize: 13 }}>Sem conexão: resultado do catálogo salvo em {quando(catalogoEm)}. Preço e cadastro podem estar desatualizados.</Text>}

          {!produto && resultados.length > 1 && resultados.map((p) => (
            <Pressable key={p.id} accessibilityRole="button" style={[estilos.cartao, { minHeight: 48 }]} onPress={() => setProduto(p)}>
              <Text style={estilos.texto}>{p.descricao}</Text>
              <Text style={estilos.suave}>{p.sku} · {p.unidade}</Text>
            </Pressable>
          ))}

          {produto && (
            <View style={{ gap: 8 }}>
              <Text style={estilos.subtitulo}>{produto.descricao}</Text>
              <Text style={estilos.suave}>SKU {produto.sku} · unidade {produto.unidade}{produto.ativo ? '' : ' · INATIVO'}</Text>
              <TextInput style={estilos.campo} placeholder={modoEfetivo === 'CONTAGEM' ? `Quantidade contada (${produto.unidade})` : `Quantidade recebida (${produto.unidade})`} accessibilityLabel="Quantidade" keyboardType="decimal-pad" value={quantidade} onChangeText={setQuantidade} />
              {modoEfetivo === 'CONTAGEM' ? (
                <TextInput style={estilos.campo} placeholder="Motivo (opcional, 3 a 200 caracteres)" accessibilityLabel="Motivo" value={motivo} onChangeText={setMotivo} maxLength={200} />
              ) : (
                <>
                  <TextInput style={estilos.campo} placeholder="Custo unitário (R$)" accessibilityLabel="Custo unitário" keyboardType="decimal-pad" value={custo} onChangeText={setCusto} />
                  <TextInput style={estilos.campo} placeholder="Documento / nota (opcional)" accessibilityLabel="Documento" value={documento} onChangeText={setDocumento} />
                </>
              )}
            </View>
          )}
        </>
      )}
      {mensagem && <Text accessibilityLiveRegion="polite" style={mensagem.erro ? estilos.erro : { color: cores.ok, fontSize: 14 }}>{mensagem.texto}</Text>}
    </View>
  );

  const painelFila = (
    <View style={estilos.cartao}>
      <Text style={estilos.subtitulo}>Sincronização</Text>
      <Text style={estilos.texto}>
        {resumo.pendentes} pendente(s) · {resumo.comProblema} com problema · última sincronização: {quando(fila.ultimaSincronizacaoEm)}
      </Text>
      <Text style={estilos.suave}>Catálogo local: {quando(catalogoEm)}</Text>
      <Pressable accessibilityRole="button" disabled={sincronizando} style={[estilos.botaoSecundario, sincronizando && { opacity: 0.5 }]} onPress={() => void sincronizar()}>
        {sincronizando ? <ActivityIndicator /> : <Text style={estilos.botaoSecundarioTexto}>Sincronizar agora</Text>}
      </Pressable>
      {operacoes.length === 0 && <Text style={estilos.suave}>Nenhuma operação registrada neste aparelho.</Text>}
      {operacoes.map((o) => {
        const problema = o.estado === 'REJEITADA' || o.estado === 'CONFLITO' || o.estado === 'SEM_PERMISSAO';
        return (
          <View key={o.chaveOperacao} style={{ borderTopWidth: 1, borderTopColor: cores.borda, paddingTop: 8, gap: 4 }}>
            <Text style={estilos.texto}>{o.descricao}</Text>
            <Text style={{ fontSize: 13, color: problema ? cores.erro : o.estado === 'ENVIADA' ? cores.ok : cores.aviso }}>
              {problema ? '⚠ ' : o.estado === 'ENVIADA' ? '✔ ' : '⏳ '}{ROTULO_ESTADO[o.estado]} · {quando(o.criadoEm)}
            </Text>
            {o.retorno && <Text style={estilos.suave}>{o.retorno}</Text>}
            {o.erro && <Text style={estilos.erro}>{o.erro}</Text>}
            {problema && (
              <View style={estilos.linha}>
                {(o.estado === 'REJEITADA' || o.estado === 'SEM_PERMISSAO') && (
                  <Pressable accessibilityRole="button" style={estilos.botaoSecundario} onPress={() => void fila.reenfileirar(o.chaveOperacao).then(() => sincronizar())}>
                    <Text style={estilos.botaoSecundarioTexto}>Tentar de novo</Text>
                  </Pressable>
                )}
                <Pressable accessibilityRole="button" style={estilos.botaoSecundario} onPress={() => Alert.alert('Descartar', 'Descartar esta operação? Ela não será enviada.', [{ text: 'Cancelar', style: 'cancel' }, { text: 'Descartar', style: 'destructive', onPress: () => void fila.descartar(o.chaveOperacao).then(() => redesenhar((n) => n + 1)) }])}>
                  <Text style={estilos.botaoSecundarioTexto}>Descartar</Text>
                </Pressable>
              </View>
            )}
          </View>
        );
      })}
    </View>
  );

  const nomeAcao = modoEfetivo === 'CONTAGEM' ? 'Enviar contagem' : 'Confirmar recebimento';
  const emTarefa = !!produto && painel === 'operacao' && (podeContar || podeReceber);
  const itensNav: { id: string; rotulo: string; icone: string; ativo: boolean; aoPressionar: () => void }[] = [
    ...(podeContar ? [{ id: 'CONTAGEM', rotulo: 'Contagem', icone: '📦', ativo: painel === 'operacao' && modoEfetivo === 'CONTAGEM', aoPressionar: () => { setModo('CONTAGEM'); setPainel('operacao'); } }] : []),
    ...(podeReceber ? [{ id: 'RECEBIMENTO', rotulo: 'Recebimento', icone: '🚚', ativo: painel === 'operacao' && modoEfetivo === 'RECEBIMENTO', aoPressionar: () => { setModo('RECEBIMENTO'); setPainel('operacao'); } }] : []),
    ...(!tablet ? [{ id: 'FILA', rotulo: resumo.pendentes + resumo.comProblema > 0 ? `Fila (${resumo.pendentes + resumo.comProblema})` : 'Fila', icone: '⏳', ativo: painel === 'fila', aoPressionar: () => setPainel('fila') }] : []),
  ];
  const estadoConexao = online === null ? '… Verificando conexão' : online ? '✔ Online' : '⏸ Offline: as operações ficam na fila e são enviadas ao reconectar';
  const pendencias = resumo.pendentes > 0 ? ` · ⚠ ${resumo.pendentes} pendente(s)` : '';

  return (
    <SafeAreaView style={estilos.tela}>
      <View style={[estilos.linha, { paddingHorizontal: 12, paddingVertical: 8, minHeight: 52, justifyContent: 'space-between', backgroundColor: cores.cabecalho }]}>
        <View style={[estilos.linha, { flexShrink: 1 }]}>
          <Marca variante="compacta" tamanho={30} />
          <View style={{ flexShrink: 1 }}>
            <Text style={{ color: '#ffffff', fontWeight: '700', fontSize: 15 }} accessibilityRole="header" numberOfLines={1}>{sessao.sessao.loja.nome}</Text>
            <Text style={{ color: '#cbd5e1', fontSize: 12 }} numberOfLines={1}>{sessao.sessao.usuario.nome} · {sessao.sessao.perfil.nome}</Text>
          </View>
        </View>
        <View style={estilos.linha}>
          <Pressable accessibilityRole="button" accessibilityLabel="Trocar de loja" style={[estilos.botaoSecundario, { minHeight: 40, borderColor: '#ffffff' }]} onPress={() => sair(true)}>
            <Text style={[estilos.botaoSecundarioTexto, { color: '#ffffff' }]}>Trocar loja</Text>
          </Pressable>
          <Pressable accessibilityRole="button" accessibilityLabel="Sair" style={[estilos.botaoSecundario, { minHeight: 40, borderColor: '#ffffff' }]} onPress={() => sair()}>
            <Text style={[estilos.botaoSecundarioTexto, { color: '#ffffff' }]}>Sair</Text>
          </Pressable>
        </View>
      </View>
      <View accessibilityLiveRegion="polite" style={{ paddingHorizontal: 12, paddingVertical: 6, backgroundColor: online === false ? '#fff3cd' : online ? '#e3f4ea' : cores.fundo }}>
        <Text style={{ fontSize: 13, color: online === false ? cores.aviso : cores.ok }}>
          {estadoConexao}
          {pendencias}
        </Text>
      </View>
      <KeyboardAvoidingView style={{ flex: 1 }} behavior={Platform.OS === 'ios' ? 'padding' : undefined}>
        {!pronta ? (
          <ActivityIndicator style={{ marginTop: 24 }} />
        ) : (
          <ScrollView style={{ flex: 1 }} contentContainerStyle={[estilos.conteudo, tablet && { flexDirection: 'row', alignItems: 'flex-start' }]} keyboardShouldPersistTaps="handled">
            {(tablet || painel === 'operacao') && <View style={tablet ? { flex: 1, gap: 12 } : { gap: 12 }}>{painelOperacao}</View>}
            {(tablet || painel === 'fila') && <View style={tablet ? { flex: 1, gap: 12 } : { gap: 12 }}>{painelFila}</View>}
          </ScrollView>
        )}
        {/* Barra inferior fixa, fora da rolagem: não encobre conteúdo e acompanha o teclado e a área segura. Na tarefa
            (produto escolhido) mostra a ação principal; fora dela, a navegação. */}
        {pronta && emTarefa ? (
          <View style={[estilos.linha, { padding: 8, gap: 8, backgroundColor: cores.superficie, borderTopWidth: 2, borderTopColor: cores.primaria }]}>
            <Pressable accessibilityRole="button" style={[estilos.botaoSecundario, { flex: 1 }]} onPress={() => setProduto(null)}>
              <Text style={estilos.botaoSecundarioTexto}>Cancelar</Text>
            </Pressable>
            <Pressable accessibilityRole="button" style={[estilos.botao, { flex: 2 }]} onPress={() => void confirmar()}>
              <Text style={estilos.botaoTexto}>{nomeAcao}</Text>
            </Pressable>
          </View>
        ) : (
          pronta && itensNav.length > 0 && (
            <View accessibilityRole="tablist" style={[estilos.linha, { backgroundColor: cores.superficie, borderTopWidth: 2, borderTopColor: cores.primaria, gap: 0 }]}>
              {itensNav.map((i) => (
                <Pressable key={i.id} accessibilityRole="tab" accessibilityState={{ selected: i.ativo }} accessibilityLabel={i.rotulo} onPress={i.aoPressionar} style={{ flex: 1, minHeight: 56, alignItems: 'center', justifyContent: 'center', backgroundColor: i.ativo ? cores.selecionado : 'transparent', borderTopWidth: 3, borderTopColor: i.ativo ? cores.primaria : 'transparent' }}>
                  <Text style={{ fontSize: 18 }} importantForAccessibility="no">{i.icone}</Text>
                  <Text style={{ fontSize: 12, color: cores.texto, fontWeight: i.ativo ? '700' : '400' }}>{i.rotulo}</Text>
                </Pressable>
              ))}
            </View>
          )
        )}
      </KeyboardAvoidingView>
    </SafeAreaView>
  );
}
