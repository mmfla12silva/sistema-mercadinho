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
    titulo: { fontSize: 22, fontWeight: '700', color: cores.texto },
    subtitulo: { fontSize: 16, fontWeight: '600', color: cores.texto },
    texto: { fontSize: 15, color: cores.texto },
    suave: { fontSize: 13, color: cores.suave },
    cartao: { backgroundColor: cores.superficie, borderRadius: 10, borderWidth: 1, borderColor: cores.borda, padding: 12, gap: 8 },
    campo: { borderWidth: 1, borderColor: cores.suave, borderRadius: 8, paddingHorizontal: 12, paddingVertical: 10, fontSize: 16, backgroundColor: cores.superficie, minHeight: 48, color: cores.texto },
    botao: { backgroundColor: cores.primaria, borderRadius: 8, minHeight: 48, paddingHorizontal: 16, alignItems: 'center', justifyContent: 'center' },
    botaoTexto: { color: cores.sobrePrimaria, fontWeight: '600', fontSize: 16 },
    botaoSecundario: { borderWidth: 1, borderColor: cores.primaria, borderRadius: 8, minHeight: 48, paddingHorizontal: 16, alignItems: 'center', justifyContent: 'center' },
    botaoSecundarioTexto: { color: cores.primaria, fontWeight: '600', fontSize: 16 },
    linha: { flexDirection: 'row', gap: 8, alignItems: 'center' },
    erro: { color: cores.erro, fontSize: 14 },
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
