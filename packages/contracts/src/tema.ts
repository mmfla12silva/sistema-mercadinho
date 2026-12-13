// ---------- Identidade visual e tema por loja (UX-02) ----------
//
// Regras puras, sem rede nem DOM, compartilhadas por Web, PWA, Desktop e Mobile. A API repete a validação da cor
// (TemaService): o cliente só antecipa o erro na prévia.

/** Verde petróleo: proposta inicial a validar com a loja. Sem tema gravado, todos os canais usam esta cor. */
export const COR_PRIMARIA_PADRAO = '#0F766E';
/** Azul-escuro: texto, cabeçalho e barra inferior. */
export const COR_ESCURA = '#0F172A';
/** Cinza-claro: fundo das telas. */
export const COR_FUNDO_CLARO = '#F8FAFC';
const BRANCO = '#FFFFFF';
/** Texto normal da WCAG 2.1 nível AA. */
export const CONTRASTE_MINIMO = 4.5;

export interface Tema {
  /** 0 enquanto a loja nunca gravou; cada gravação incrementa. */
  versao: number;
  corPrimaria: string;
  /** Falso quando a loja usa a cor padrão. */
  personalizado: boolean;
  atualizadoEm: string | null;
}

export const TEMA_PADRAO: Tema = { versao: 0, corPrimaria: COR_PRIMARIA_PADRAO, personalizado: false, atualizadoEm: null };

/** Aceita `#RRGGBB` (com ou sem `#`, qualquer caixa) e devolve `#RRGGBB` em maiúsculas; senão, null. */
export function normalizarCor(entrada: string | null | undefined): string | null {
  const t = (entrada ?? '').trim();
  const m = /^#?([0-9a-fA-F]{6})$/.exec(t);
  return m ? `#${m[1]!.toUpperCase()}` : null;
}

function canais(cor: string): [number, number, number] {
  return [1, 3, 5].map((i) => parseInt(cor.slice(i, i + 2), 16)) as [number, number, number];
}

function paraHex([r, g, b]: [number, number, number]): string {
  return `#${[r, g, b].map((c) => Math.round(Math.min(255, Math.max(0, c))).toString(16).padStart(2, '0')).join('')}`.toUpperCase();
}

/** Luminância relativa da WCAG 2.1. */
export function luminancia(cor: string): number {
  const [r, g, b] = canais(cor).map((c) => {
    const v = c / 255;
    return v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4;
  }) as [number, number, number];
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

/** Razão de contraste entre duas cores `#RRGGBB`, de 1 a 21. */
export function razaoContraste(a: string, b: string): number {
  const la = luminancia(a);
  const lb = luminancia(b);
  return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
}

export interface AvaliacaoCor {
  valida: boolean;
  /** Cor normalizada; nula quando o formato é inválido. */
  cor: string | null;
  razaoSobreBranco: number;
  razaoSobreFundo: number;
  /** Texto para a tela quando a cor não serve. */
  motivo?: string;
}

const um = (n: number) => n.toFixed(2).replace('.', ',');

/**
 * A cor primária pinta o fundo dos botões (texto branco) e o texto dos links (sobre o fundo claro): precisa de
 * contraste mínimo de 4,5:1 nos dois usos. A mesma regra vale na API.
 */
export function avaliarCorPrimaria(entrada: string | null | undefined): AvaliacaoCor {
  const cor = normalizarCor(entrada);
  if (!cor) return { valida: false, cor: null, razaoSobreBranco: 0, razaoSobreFundo: 0, motivo: 'Informe a cor no formato #RRGGBB.' };
  const razaoSobreBranco = razaoContraste(cor, BRANCO);
  const razaoSobreFundo = razaoContraste(cor, COR_FUNDO_CLARO);
  const pior = Math.min(razaoSobreBranco, razaoSobreFundo);
  if (pior < CONTRASTE_MINIMO) {
    return {
      valida: false,
      cor,
      razaoSobreBranco,
      razaoSobreFundo,
      motivo: `Cor clara demais: contraste de ${um(pior)}:1 com branco e com o fundo claro; o mínimo é 4,5:1. Escolha uma cor mais escura.`,
    };
  }
  return { valida: true, cor, razaoSobreBranco, razaoSobreFundo };
}

function misturar(a: string, b: string, parteB: number): string {
  const ca = canais(a);
  const cb = canais(b);
  return paraHex(ca.map((c, i) => c * (1 - parteB) + cb[i]! * parteB) as [number, number, number]);
}

/** Cores derivadas da primária. Só estas mudam com o tema; estados semânticos e texto não. */
export interface Paleta {
  primaria: string;
  /** Texto sobre a primária (botão preenchido). */
  sobrePrimaria: string;
  /** Primária mais escura: botão sob o mouse ou pressionado. */
  primariaHover: string;
  /** Fundo claro de item selecionado; o texto escuro mantém contraste AA sobre ele. */
  selecionadoFundo: string;
  /** Contorno de foco: a própria primária, que já tem contraste de texto contra o fundo. */
  foco: string;
  fundo: string;
  texto: string;
  cabecalho: string;
}

export function paletaDoTema(cor: string | null | undefined): Paleta {
  const avaliada = avaliarCorPrimaria(cor);
  const primaria = avaliada.valida && avaliada.cor ? avaliada.cor : COR_PRIMARIA_PADRAO;
  return {
    primaria,
    sobrePrimaria: BRANCO,
    primariaHover: misturar(primaria, COR_ESCURA, 0.25),
    selecionadoFundo: misturar(primaria, BRANCO, 0.88),
    foco: primaria,
    fundo: COR_FUNDO_CLARO,
    texto: COR_ESCURA,
    cabecalho: COR_ESCURA,
  };
}

/** Variáveis CSS (Web, PWA e Desktop). */
export function variaveisCss(p: Paleta): Record<string, string> {
  return {
    '--cor-primaria': p.primaria,
    '--cor-sobre-primaria': p.sobrePrimaria,
    '--cor-primaria-hover': p.primariaHover,
    '--cor-selecionado': p.selecionadoFundo,
    '--cor-foco': p.foco,
    '--cor-fundo': p.fundo,
    '--cor-texto': p.texto,
    '--cor-cabecalho': p.cabecalho,
  };
}

/** Estados que nunca dependem só de cor: sempre ícone e rótulo ao lado da cor, e a cor não muda com o tema da loja. */
export const ESTADOS_SEMANTICOS = {
  erro: { cor: '#B3261E', icone: '✖', rotulo: 'Erro' },
  sucesso: { cor: '#166534', icone: '✔', rotulo: 'Sucesso' },
  alerta: { cor: '#8A4B00', icone: '⚠', rotulo: 'Alerta' },
  sincronizando: { cor: '#1D4ED8', icone: '↻', rotulo: 'Sincronizando' },
  offline: { cor: '#8A4B00', icone: '⏸', rotulo: 'Sem conexão' },
} as const;
export type EstadoSemantico = keyof typeof ESTADOS_SEMANTICOS;

// ---------- cópia local (última versão válida) ----------

/** Tema guardado no aparelho, por loja. Não é dado pessoal: vale para quem quer que use a loja neste aparelho. */
export interface TemaLocal {
  lojaId: string;
  versao: number;
  corPrimaria: string;
  salvoEm: string;
}

export function serializarTemaLocal(lojaId: string, tema: Pick<Tema, 'versao' | 'corPrimaria'>, agora: Date = new Date()): string {
  const t: TemaLocal = { lojaId, versao: tema.versao, corPrimaria: tema.corPrimaria, salvoEm: agora.toISOString() };
  return JSON.stringify(t);
}

/**
 * Lê a cópia local. Cópia corrompida, de outra loja ou com cor que não passa na avaliação é descartada (null), e o
 * canal volta ao padrão: nunca se aplica um tema sem contraste.
 */
export function interpretarTemaLocal(bruto: string | null, lojaId: string): TemaLocal | null {
  if (!bruto) return null;
  try {
    const t = JSON.parse(bruto) as Partial<TemaLocal>;
    if (t.lojaId !== lojaId || typeof t.versao !== 'number' || !Number.isInteger(t.versao) || t.versao < 0) return null;
    const a = avaliarCorPrimaria(t.corPrimaria);
    if (!a.valida || !a.cor) return null;
    return { lojaId, versao: t.versao, corPrimaria: a.cor, salvoEm: String(t.salvoEm ?? '') };
  } catch {
    return null;
  }
}

/** Chave da cópia local do tema de uma loja; não leva o usuário, então não entra na limpeza por escopo. */
export const chaveTemaLocal = (lojaId: string) => `mercadinho:tema:v1:${encodeURIComponent(lojaId)}`;
/** Última loja que entrou neste aparelho: a tela de entrada, que ainda não sabe a loja, usa o tema dela. */
export const CHAVE_ULTIMA_LOJA = 'mercadinho:tema:v1:ultima-loja';
