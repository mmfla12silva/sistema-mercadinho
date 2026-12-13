import type { ComprovanteDados, MeioPagamento } from '@mercadinho/contracts';

/**
 * Comandos ESC/POS (Epson e compatíveis, comuns em impressoras térmicas de cupom).
 * A página de código padrão é a 3 (PC860, português); cada modelo homologado confirma o número (ver docs).
 */
const ESC = 0x1b;
const GS = 0x1d;
const LF = 0x0a;

const CP860: Record<string, number> = {
  'Ç': 0x80, 'ü': 0x81, 'é': 0x82, 'â': 0x83, 'ã': 0x84, 'à': 0x85, 'Á': 0x86, 'ç': 0x87, 'ê': 0x88, 'Ê': 0x89,
  'è': 0x8a, 'Í': 0x8b, 'Ô': 0x8c, 'ì': 0x8d, 'Ã': 0x8e, 'Â': 0x8f, 'É': 0x90, 'À': 0x91, 'È': 0x92, 'ô': 0x93,
  'õ': 0x94, 'ò': 0x95, 'Ú': 0x96, 'ù': 0x97, 'Ì': 0x98, 'Õ': 0x99, 'Ü': 0x9a, 'á': 0xa0, 'í': 0xa1, 'ó': 0xa2,
  'ú': 0xa3, 'ñ': 0xa4, 'Ñ': 0xa5, 'ª': 0xa6, 'º': 0xa7, '¿': 0xa8, 'Ó': 0x9f, 'Ò': 0xa9, 'Ù': 0x9d, '¡': 0xad,
};

/**
 * Converte para bytes da impressora. Caracteres de controle são descartados: nenhum texto vindo da tela pode
 * virar comando (por exemplo, o pulso da gaveta). O que não existe na página de código vira "?".
 */
export function codificar(textoLivre: string): number[] {
  const bytes: number[] = [];
  for (const c of textoLivre) {
    const cod = c.codePointAt(0) ?? 0;
    if (cod < 0x20 || cod === 0x7f) continue;
    if (cod < 0x7f) bytes.push(cod);
    else bytes.push(CP860[c] ?? 0x3f);
  }
  return bytes;
}

export const INICIAR = (paginaCodigo = 3): number[] => [ESC, 0x40, ESC, 0x74, paginaCodigo];
/** Pulso de abertura da gaveta no conector da impressora (pino 2): ESC p 0 t1 t2. */
export const PULSO_GAVETA: number[] = [ESC, 0x70, 0x00, 0x32, 0xfa];
const CORTAR: number[] = [GS, 0x56, 0x42, 0x00];
const NEGRITO = (ligado: boolean): number[] => [ESC, 0x45, ligado ? 1 : 0];
const ALINHAR = (a: 'e' | 'c' | 'd'): number[] => [ESC, 0x61, a === 'e' ? 0 : a === 'c' ? 1 : 2];
const AVANCAR = (n: number): number[] => [ESC, 0x64, n];

const NOME_MEIO: Record<MeioPagamento, string> = {
  DINHEIRO: 'Dinheiro',
  CARTAO_DEBITO: 'Cartão de débito',
  CARTAO_CREDITO: 'Cartão de crédito',
  PIX: 'Pix',
};

const centavos = (reais: number): number => Math.round(reais * 100);

export function moeda(reais: number): string {
  const c = centavos(reais);
  const sinal = c < 0 ? '-' : '';
  const abs = Math.abs(c);
  const inteiro = String(Math.floor(abs / 100)).replace(/\B(?=(\d{3})+(?!\d))/g, '.');
  return `${sinal}${inteiro},${String(abs % 100).padStart(2, '0')}`;
}

export function quantidade(valor: number): string {
  return valor.toFixed(3).replace(/0+$/, '').replace(/\.$/, '').replace('.', ',');
}

function colunas(esquerda: string, direita: string, largura: number): string {
  const folga = largura - direita.length - 1;
  const e = esquerda.length > folga ? esquerda.slice(0, Math.max(folga, 0)) : esquerda;
  return e.padEnd(Math.max(largura - direita.length, e.length + 1), ' ') + direita;
}

function quebrar(textoLongo: string, largura: number): string[] {
  const linhas: string[] = [];
  for (let i = 0; i < textoLongo.length; i += largura) linhas.push(textoLongo.slice(i, i + largura));
  return linhas.length > 0 ? linhas : [''];
}

function dataHora(iso: string): string {
  const d = new Date(iso);
  return d.toLocaleString('pt-BR', { dateStyle: 'short', timeStyle: 'short' });
}

export interface OpcoesComprovante {
  colunas: number;
  paginaCodigo?: number;
  /** Texto "REIMPRESSÃO": a segunda via traz os mesmos números da original. */
  reimpressao?: boolean;
  /** Pulso da gaveta antes de imprimir (venda em dinheiro). Reimpressão nunca abre a gaveta. */
  abrirGaveta?: boolean;
}

/** Linhas do comprovante em texto, já na largura da impressora. Também serve de pré-visualização. */
export function linhasDoComprovante(c: ComprovanteDados, largura: number, reimpressao = false): string[] {
  const linha = '-'.repeat(largura);
  const saida: string[] = [];
  saida.push(`Venda ${c.numero} · ${dataHora(c.emitidoEm)}`);
  saida.push(`Operador: ${c.operador}`);
  saida.push(`Terminal: ${c.terminal}`);
  saida.push(linha);
  for (const item of c.itens) {
    saida.push(...quebrar(item.descricao, largura));
    saida.push(colunas(`  ${quantidade(item.quantidade)} ${item.unidade} x ${moeda(item.precoUnitario)}`, moeda(item.total + item.desconto), largura));
    if (item.desconto > 0) saida.push(colunas('  Desconto', `-${moeda(item.desconto)}`, largura));
  }
  saida.push(linha);
  saida.push(colunas('Subtotal', moeda(c.subtotal), largura));
  if (c.descontoTotal > 0) saida.push(colunas('Descontos', `-${moeda(c.descontoTotal)}`, largura));
  saida.push(colunas('TOTAL', moeda(c.total), largura));
  for (const p of c.pagamentos) {
    saida.push(colunas(NOME_MEIO[p.meio], moeda(p.valor), largura));
    if (p.referenciaExterna) saida.push(...quebrar(`  Ref. ${p.referenciaExterna}`, largura));
  }
  if (c.fiado) {
    saida.push(colunas('A prazo (fiado)', moeda(c.fiado.valor), largura));
    saida.push(...quebrar(`  Cliente: ${c.fiado.cliente}`, largura));
  }
  if (c.troco > 0) saida.push(colunas('Troco', moeda(c.troco), largura));
  saida.push(linha);
  if (reimpressao) saida.push('*** REIMPRESSÃO: mesma venda ***');
  saida.push('Comprovante sem valor fiscal');
  return saida;
}

/** Bytes prontos para a impressora: iniciar, (gaveta), cabeçalho, linhas, avanço e corte. */
export function montarComprovante(c: ComprovanteDados, opcoes: OpcoesComprovante): Uint8Array {
  const bytes: number[] = [...INICIAR(opcoes.paginaCodigo)];
  if (opcoes.abrirGaveta) bytes.push(...PULSO_GAVETA);
  bytes.push(...ALINHAR('c'), ...NEGRITO(true), ...codificar(c.loja), LF, ...NEGRITO(false), ...ALINHAR('e'));
  for (const l of linhasDoComprovante(c, opcoes.colunas, opcoes.reimpressao)) bytes.push(...codificar(l), LF);
  bytes.push(...AVANCAR(4), ...CORTAR);
  return Uint8Array.from(bytes);
}

/** Só o pulso da gaveta (teste de homologação). */
export function montarPulsoGaveta(): Uint8Array {
  return Uint8Array.from([...INICIAR(), ...PULSO_GAVETA]);
}

/** Página de teste: confirma largura, acentos e corte sem tocar em nenhuma venda. */
export function montarPaginaDeTeste(largura: number, paginaCodigo = 3): Uint8Array {
  const linhas = [
    '*** TESTE DE IMPRESSÃO ***',
    '-'.repeat(largura),
    'Acentos: áéíóú âêô ãõ ç ÁÉÍÓÚ Ç',
    `Largura: ${largura} colunas`,
    '1234567890'.repeat(5).slice(0, largura),
    '-'.repeat(largura),
    'Sem valor fiscal',
  ];
  const bytes: number[] = [...INICIAR(paginaCodigo)];
  for (const l of linhas) bytes.push(...codificar(l), LF);
  bytes.push(...AVANCAR(4), ...CORTAR);
  return Uint8Array.from(bytes);
}
