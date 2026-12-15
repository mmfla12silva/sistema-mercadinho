import { COR_ESCURA, COR_FUNDO_CLARO, COR_PRIMARIA_PADRAO, ESTADOS_SEMANTICOS, paletaDoTema } from '@mercadinho/contracts';
import { createContext, useContext, useMemo } from 'react';
import { StyleSheet, useWindowDimensions } from 'react-native';

/** Cores do canal. Só `primaria`, `sobrePrimaria`, `selecionado` e `foco` vêm do tema da loja; o resto é fixo. */
export function criarCores(corPrimaria: string) {
  const p = paletaDoTema(corPrimaria);
  return {
    fundo: COR_FUNDO_CLARO, superficie: '#ffffff', texto: COR_ESCURA, suave: '#475569', borda: '#cbd5e1',
    primaria: p.primaria, sobrePrimaria: p.sobrePrimaria, selecionado: p.selecionadoFundo, foco: p.foco, cabecalho: p.cabecalho,
    erro: ESTADOS_SEMANTICOS.erro.cor, aviso: ESTADOS_SEMANTICOS.alerta.cor, ok: ESTADOS_SEMANTICOS.sucesso.cor,
    // Fundos suaves dos estados (mesmos do Web) e texto sobre o cabeçalho escuro. Sempre acompanham texto ou ícone.
    fundoErro: '#fdecea', fundoAviso: '#fdf3e0', fundoOk: '#eaf6ee', sobreCabecalho: '#ffffff', sobreCabecalhoSuave: '#cbd5e1',
  };
}
export type Cores = ReturnType<typeof criarCores>;

/** Celular até 767 dp; tablet a partir de 768 dp (duas colunas). */
export function useLayout() {
  const { width } = useWindowDimensions();
  return { tablet: width >= 768, largura: width };
}

export function criarEstilos(cores: Cores) {
  return StyleSheet.create({
    tela: { flex: 1, backgroundColor: cores.fundo },
    conteudo: { padding: 16, gap: 12 },
    // Mesma escala do Web (apps/web/src/styles.css): títulos com hierarquia, cartões de 12 dp com sombra leve,
    // campos e botões de 8 dp, botão secundário com borda de 2 dp e peso 600 nos textos de ação.
    titulo: { fontSize: 24, fontWeight: '700', color: cores.texto },
    subtitulo: { fontSize: 18, fontWeight: '600', color: cores.texto },
    texto: { fontSize: 15, color: cores.texto },
    suave: { fontSize: 14, color: cores.suave },
    cartao: { backgroundColor: cores.superficie, borderRadius: 12, borderWidth: 1, borderColor: cores.borda, padding: 16, gap: 8, elevation: 1, shadowColor: '#0f172a', shadowOpacity: 0.08, shadowRadius: 3, shadowOffset: { width: 0, height: 1 } },
    campo: { borderWidth: 2, borderColor: cores.suave, borderRadius: 8, paddingHorizontal: 12, paddingVertical: 10, fontSize: 16, backgroundColor: cores.superficie, minHeight: 48, color: cores.texto },
    botao: { backgroundColor: cores.primaria, borderRadius: 8, minHeight: 48, paddingHorizontal: 16, alignItems: 'center', justifyContent: 'center', elevation: 1 },
    botaoTexto: { color: cores.sobrePrimaria, fontWeight: '600', fontSize: 16 },
    botaoSecundario: { borderWidth: 2, borderColor: cores.primaria, borderRadius: 8, minHeight: 48, paddingHorizontal: 16, alignItems: 'center', justifyContent: 'center' },
    botaoSecundarioTexto: { color: cores.primaria, fontWeight: '600', fontSize: 16 },
    linha: { flexDirection: 'row', gap: 8, alignItems: 'center' },
    erro: { color: cores.erro, fontSize: 14, fontWeight: '600' },
    // Ação destrutiva (descartar): cor semântica fixa, não segue o tema da loja.
    botaoPerigo: { borderColor: cores.erro },
    botaoPerigoTexto: { color: cores.erro, fontWeight: '600', fontSize: 16 },
    // Cabeçalho escuro, faixa de conexão e barra inferior (mesma estrutura do shell do Web).
    // Filete da loja: a cor do tema sob o cabeçalho escuro, como no Web.
    cabecalho: { paddingHorizontal: 12, paddingVertical: 8, minHeight: 52, justifyContent: 'space-between', backgroundColor: cores.cabecalho, borderBottomWidth: 3, borderBottomColor: cores.primaria },
    cabecalhoTitulo: { color: cores.sobreCabecalho, fontWeight: '700', fontSize: 15 },
    cabecalhoSub: { color: cores.sobreCabecalhoSuave, fontSize: 12 },
    cabecalhoBotao: { minHeight: 40, borderColor: cores.sobreCabecalho },
    cabecalhoBotaoTexto: { color: cores.sobreCabecalho, fontWeight: '600', fontSize: 14 },
    faixaConexao: { paddingHorizontal: 12, paddingVertical: 6 },
    barraInferior: { flexDirection: 'row', alignItems: 'center', backgroundColor: cores.superficie, borderTopWidth: 2, borderTopColor: cores.primaria },
    navItem: { flex: 1, minHeight: 56, alignItems: 'center', justifyContent: 'center', gap: 2, borderTopWidth: 3, borderTopColor: 'transparent' },
    navItemAtivo: { backgroundColor: cores.selecionado, borderTopColor: cores.primaria },
    navRotulo: { fontSize: 12, color: cores.texto, fontWeight: '500' },
    navRotuloAtivo: { fontWeight: '700' },
    // Operação da fila: cartão com barra de estado à esquerda (cor + texto/ícone, nunca só cor).
    operacao: { borderWidth: 1, borderColor: cores.borda, borderLeftWidth: 4, borderRadius: 8, padding: 10, gap: 4, backgroundColor: cores.superficie },
    operacaoOk: { borderLeftColor: cores.ok },
    operacaoPendente: { borderLeftColor: cores.aviso },
    operacaoProblema: { borderLeftColor: cores.erro },
    centro: { alignItems: 'center', gap: 4 },
  });
}

export interface TemaVisual {
  cores: Cores;
  estilos: ReturnType<typeof criarEstilos>;
}

export const criarTemaVisual = (corPrimaria: string): TemaVisual => {
  const cores = criarCores(corPrimaria);
  return { cores, estilos: criarEstilos(cores) };
};

export const TemaContext = createContext<TemaVisual>(criarTemaVisual(COR_PRIMARIA_PADRAO));

/** Cores e estilos do tema da loja em uso. Os componentes leem daqui, nunca de constantes do módulo. */
export const useTemaVisual = () => useContext(TemaContext);

/** Provedor memoizado por cor: trocar de tema reconstrói os estilos uma vez. */
export function useCriarTemaVisual(corPrimaria: string): TemaVisual {
  return useMemo(() => criarTemaVisual(corPrimaria), [corPrimaria]);
}
