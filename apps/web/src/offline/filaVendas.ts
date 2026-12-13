import { ErroApi, type DocumentoFiscal, type NovaVenda, type VendaRegistrada } from '@mercadinho/contracts';
import { gravarJson, lerJson, type Armazenamento, type Escopo } from './armazenamento';
import { ehFalhaDeRede } from './catalogo';

/**
 * Fila persistente das vendas concluídas sem rede (PDV-04). A venda guardada leva a `chaveOperacao` gerada uma vez e
 * reutilizada em todo reenvio, então a API nunca cobra, baixa estoque ou lança no caixa duas vezes. Nada some em
 * silêncio: conflito, rejeição e pagamento incerto ficam na fila com a mensagem da API até alguém decidir.
 */

export type EstadoVenda =
  | 'PENDENTE'
  | 'ENVIANDO'
  | 'ENVIADA'
  /** A API recusou por uma condição que pode mudar (estoque, preço, turno fechado): trate e tente de novo. */
  | 'CONFLITO'
  /** Cartão ou Pix cuja transação já consta em outra venda, ou cujo retorno ficou incerto: conferir antes de repetir. */
  | 'PAGAMENTO_INCERTO'
  /** A API recusou por regra (política, terminal, meio, desconto): a venda não foi registrada. */
  | 'REJEITADA'
  | 'SEM_PERMISSAO'
  /** Decisão consciente de não registrar; fica no histórico com o motivo e o valor. */
  | 'DESCARTADA';

export type ClasseConflito = 'ESTOQUE' | 'PRECO' | 'TURNO' | 'PAGAMENTO' | 'POLITICA' | 'OUTRO';

export interface FiscalDaVenda {
  situacao: 'NAO_EMITIDO' | 'AUTORIZADO' | 'REJEITADO' | 'INCERTO' | 'NAO_CONFIGURADO';
  motivo?: string;
}

export interface VendaGuardada {
  chaveOperacao: string;
  /** Número local, só para o operador se referir à venda enquanto ela não tem o número oficial. */
  numeroLocal: number;
  turnoId: string;
  terminal: string;
  venda: NovaVenda;
  /** Total e resumo gravados na hora, para a interface não recalcular. */
  totalCentavos: number;
  resumo: string;
  meios: string[];
  /** Versão da política de contingência que valia quando a venda foi feita. */
  versaoPolitica: number;
  realizadaEm: string;
  estado: EstadoVenda;
  tentativas: number;
  erro?: string;
  codigoErro?: string;
  classe?: ClasseConflito;
  /** Venda oficial devolvida pela API quando enviada. */
  registrada?: Pick<VendaRegistrada, 'id' | 'numero' | 'total' | 'troco' | 'criadoEm'>;
  fiscal?: FiscalDaVenda;
  motivoDescarte?: string;
}

export interface NovaVendaGuardada {
  venda: NovaVenda;
  terminal: string;
  totalCentavos: number;
  resumo: string;
  meios: string[];
  versaoPolitica: number;
}

/** Operações da API usadas no envio. A venda sempre vai com `contingencia.realizadaEm`. */
export interface ApiEnvioVendas {
  finalizar(venda: NovaVenda): Promise<VendaRegistrada>;
  localizarPorReferencia(referencia: string): Promise<VendaRegistrada | null>;
  /** Emite o documento fiscal da venda enviada. Opcional: sem ele a venda fica com o fiscal `NAO_EMITIDO`. */
  emitirFiscal?(vendaId: string): Promise<DocumentoFiscal>;
}

export interface ResultadoEnvioVendas {
  enviadas: number;
  falhas: number;
  interrompidaPor?: 'rede' | 'sessao';
}

export interface ResumoVendas {
  pendentes: number;
  comProblema: number;
  enviadas: number;
  descartadas: number;
  /** Totais em centavos, para evidenciar a diferença que cada grupo representa no caixa. */
  valorPendente: number;
  valorComProblema: number;
  valorDescartado: number;
  fiscalComProblema: number;
}

const ESTADOS_PROBLEMA: readonly EstadoVenda[] = ['CONFLITO', 'PAGAMENTO_INCERTO', 'REJEITADA', 'SEM_PERMISSAO'];
const MAX_HISTORICO = 100;

interface Salvo {
  vendas: VendaGuardada[];
  proximoNumero: number;
}

export function classeDoErro(codigo?: string): ClasseConflito {
  switch (codigo) {
    case 'ESTOQUE_INSUFICIENTE':
    case 'ITEM_VENCIDO':
    case 'PRODUTO_INATIVO':
      return 'ESTOQUE';
    case 'PRECO_ALTERADO':
    case 'PROMOCAO_ALTERADA':
      return 'PRECO';
    case 'TURNO_FECHADO':
    case 'TURNO_NAO_ENCONTRADO':
      return 'TURNO';
    case 'REFERENCIA_PAGAMENTO_JA_REGISTRADA':
      return 'PAGAMENTO';
    case 'CONTINGENCIA_NAO_PERMITIDA':
    case 'CONTINGENCIA_TERMINAL_NAO_PERMITIDO':
    case 'CONTINGENCIA_MEIO_NAO_PERMITIDO':
    case 'CONTINGENCIA_DESCONTO_NAO_PERMITIDO':
    case 'MEIO_PAGAMENTO_INATIVO':
      return 'POLITICA';
    default:
      return 'OUTRO';
  }
}

/** O que o operador deve fazer em cada tipo de ocorrência. */
export const ORIENTACAO: Record<ClasseConflito, string> = {
  ESTOQUE: 'Conferir o estoque físico e o recebimento do produto; depois tentar de novo. A venda já aconteceu na loja.',
  PRECO: 'O preço ou a promoção mudou desde a venda. O gerente decide: registrar com o preço atual não é possível; descarte com motivo e ajuste no caixa.',
  TURNO: 'O turno já está fechado na API. Procure o gerente: a venda segue guardada aqui e aparece como diferença do turno original.',
  PAGAMENTO: 'A transação de cartão ou Pix já consta em uma venda. Consulte a venda original antes de qualquer nova tentativa (conciliação).',
  POLITICA: 'A regra da loja não aceita esta venda em contingência. O gerente decide o tratamento; a venda não foi registrada.',
  OUTRO: 'Leia a mensagem da API e procure o gerente.',
};

export class FilaVendas {
  private vendas: VendaGuardada[] = [];
  private proximoNumero = 1;
  private enviando = false;
  private ouvintes = new Set<() => void>();
  private gravacao: Promise<void> = Promise.resolve();

  constructor(
    private readonly arm: Armazenamento,
    private readonly escopo: Escopo,
    private readonly agora: () => Date = () => new Date(),
  ) {}

  async carregar(): Promise<void> {
    const salvo = (await lerJson<Salvo>(this.arm, this.escopo, 'fila-vendas')) ?? { vendas: [], proximoNumero: 1 };
    // Venda que estava em envio quando o aparelho reiniciou volta a pendente: o reenvio usa a mesma chave.
    this.vendas = (salvo.vendas ?? []).map((v) => (v.estado === 'ENVIANDO' ? { ...v, estado: 'PENDENTE' as const } : v));
    this.proximoNumero = salvo.proximoNumero ?? this.vendas.reduce((m, v) => Math.max(m, v.numeroLocal), 0) + 1;
    this.avisar();
  }

  assinar(ouvinte: () => void): () => void {
    this.ouvintes.add(ouvinte);
    return () => this.ouvintes.delete(ouvinte);
  }

  private avisar() {
    this.ouvintes.forEach((o) => o());
  }

  private persistir(): Promise<void> {
    const enviadas = this.vendas.filter((v) => v.estado === 'ENVIADA' && v.fiscal?.situacao !== 'REJEITADO' && v.fiscal?.situacao !== 'INCERTO');
    const excedente = enviadas.length - MAX_HISTORICO;
    if (excedente > 0) {
      const descartar = new Set(enviadas.slice(0, excedente).map((v) => v.chaveOperacao));
      this.vendas = this.vendas.filter((v) => !descartar.has(v.chaveOperacao));
    }
    const salvo: Salvo = { vendas: this.vendas, proximoNumero: this.proximoNumero };
    this.avisar();
    this.gravacao = this.gravacao.then(() => gravarJson(this.arm, this.escopo, 'fila-vendas', salvo));
    return this.gravacao;
  }

  listar(): readonly VendaGuardada[] {
    return this.vendas;
  }

  /** Vendas que ainda impedem fechar o turno: não enviadas e não descartadas com motivo. */
  doTurno(turnoId: string): VendaGuardada[] {
    return this.vendas.filter((v) => v.turnoId === turnoId && v.estado !== 'ENVIADA' && v.estado !== 'DESCARTADA');
  }

  resumo(): ResumoVendas {
    const soma = (lista: VendaGuardada[]) => lista.reduce((t, v) => t + v.totalCentavos, 0);
    const pendentes = this.vendas.filter((v) => v.estado === 'PENDENTE' || v.estado === 'ENVIANDO');
    const problemas = this.vendas.filter((v) => ESTADOS_PROBLEMA.includes(v.estado));
    const descartadas = this.vendas.filter((v) => v.estado === 'DESCARTADA');
    return {
      pendentes: pendentes.length,
      comProblema: problemas.length,
      enviadas: this.vendas.filter((v) => v.estado === 'ENVIADA').length,
      descartadas: descartadas.length,
      valorPendente: soma(pendentes),
      valorComProblema: soma(problemas),
      valorDescartado: soma(descartadas),
      fiscalComProblema: this.vendas.filter((v) => v.estado === 'ENVIADA' && (v.fiscal?.situacao === 'REJEITADO' || v.fiscal?.situacao === 'INCERTO')).length,
    };
  }

  async enfileirar(nova: NovaVendaGuardada): Promise<VendaGuardada> {
    const chave = nova.venda.chaveOperacao;
    if (this.vendas.some((v) => v.chaveOperacao === chave)) throw new Error('Esta venda já está guardada neste aparelho.');
    if (!nova.venda.contingencia) throw new Error('A venda de contingência precisa do horário em que foi concluída.');
    const guardada: VendaGuardada = {
      chaveOperacao: chave,
      numeroLocal: this.proximoNumero++,
      turnoId: nova.venda.turnoId,
      terminal: nova.terminal,
      venda: nova.venda,
      totalCentavos: nova.totalCentavos,
      resumo: nova.resumo,
      meios: nova.meios,
      versaoPolitica: nova.versaoPolitica,
      realizadaEm: nova.venda.contingencia.realizadaEm,
      estado: 'PENDENTE',
      tentativas: 0,
    };
    this.vendas = [...this.vendas, guardada];
    await this.persistir();
    return guardada;
  }

  private atualizar(chave: string, mudanca: Partial<VendaGuardada>): Promise<void> {
    this.vendas = this.vendas.map((v) => (v.chaveOperacao === chave ? { ...v, ...mudanca } : v));
    return this.persistir();
  }

  /** Devolve à fila uma venda que o gerente tratou (estoque recebido, pagamento conferido...). Mantém a chave. */
  async tentarDeNovo(chave: string): Promise<void> {
    const v = this.vendas.find((x) => x.chaveOperacao === chave);
    if (!v || !ESTADOS_PROBLEMA.includes(v.estado)) return;
    await this.atualizar(chave, { estado: 'PENDENTE', erro: undefined, codigoErro: undefined, classe: undefined });
  }

  /**
   * Decide não registrar a venda. Exige o motivo e fica no histórico com o valor: a diferença no caixa do turno
   * original continua visível, nada é apagado.
   */
  async descartar(chave: string, motivo: string): Promise<void> {
    const v = this.vendas.find((x) => x.chaveOperacao === chave);
    const texto = motivo.trim();
    if (!v || !ESTADOS_PROBLEMA.includes(v.estado)) return;
    if (texto.length < 5) throw new Error('Informe o motivo do descarte (ao menos 5 caracteres).');
    await this.atualizar(chave, { estado: 'DESCARTADA', motivoDescarte: texto });
  }

  /** Envia as pendentes em ordem de conclusão. Uma execução por vez; chamadas simultâneas voltam sem enviar. */
  async sincronizar(api: ApiEnvioVendas): Promise<ResultadoEnvioVendas> {
    const resultado: ResultadoEnvioVendas = { enviadas: 0, falhas: 0 };
    if (this.enviando) return resultado;
    this.enviando = true;
    try {
      const pendentes = this.vendas.filter((v) => v.estado === 'PENDENTE').sort((a, b) => a.realizadaEm.localeCompare(b.realizadaEm) || a.numeroLocal - b.numeroLocal);
      for (const v of pendentes) {
        await this.atualizar(v.chaveOperacao, { estado: 'ENVIANDO', tentativas: v.tentativas + 1 });
        try {
          // Após uma tentativa sem resposta, cartão e Pix são localizados pela referência antes de qualquer reenvio.
          let registrada: VendaRegistrada | null = null;
          const referencia = v.venda.pagamentos.find((p) => p.referenciaExterna)?.referenciaExterna;
          if (v.tentativas > 0 && referencia) registrada = await api.localizarPorReferencia(referencia).catch(() => null);
          if (registrada && registrada.id && !(await this.mesmaVenda(registrada, v))) {
            // A transação pertence a outra venda: não é a nossa. A API recusará com REFERENCIA_PAGAMENTO_JA_REGISTRADA.
            registrada = null;
          }
          registrada ??= await api.finalizar(v.venda);
          this.ultima = this.agora().toISOString();
          await this.atualizar(v.chaveOperacao, {
            estado: 'ENVIADA',
            erro: undefined,
            codigoErro: undefined,
            classe: undefined,
            registrada: { id: registrada.id, numero: registrada.numero, total: registrada.total, troco: registrada.troco, criadoEm: registrada.criadoEm },
          });
          resultado.enviadas++;
          await this.emitirFiscal(v.chaveOperacao, registrada.id, api);
        } catch (e) {
          if (e instanceof ErroApi && e.status === 401) {
            await this.atualizar(v.chaveOperacao, { estado: 'PENDENTE' });
            resultado.interrompidaPor = 'sessao';
            break;
          }
          if (ehFalhaDeRede(e) || (e instanceof ErroApi && e.status >= 500)) {
            await this.atualizar(v.chaveOperacao, { estado: 'PENDENTE', erro: 'Sem conexão com o servidor. Será reenviada.' });
            resultado.interrompidaPor = 'rede';
            break;
          }
          const erro = e as ErroApi;
          const classe = classeDoErro(erro.codigo);
          const estado: EstadoVenda =
            erro.status === 403
              ? 'SEM_PERMISSAO'
              : classe === 'PAGAMENTO'
                ? 'PAGAMENTO_INCERTO'
                : classe === 'POLITICA' || erro.status === 400
                  ? 'REJEITADA'
                  : 'CONFLITO';
          await this.atualizar(v.chaveOperacao, { estado, erro: erro.message, codigoErro: erro.codigo, classe });
          resultado.falhas++;
        }
      }
    } finally {
      this.enviando = false;
    }
    return resultado;
  }

  ultima?: string;

  private async mesmaVenda(registrada: VendaRegistrada, v: VendaGuardada): Promise<boolean> {
    // A venda localizada pela referência é a nossa se saiu deste turno com o mesmo total (a chave não vem na resposta).
    return registrada.turnoId === v.turnoId && Math.round(registrada.total * 100) === v.totalCentavos;
  }

  /** Emite o documento fiscal de uma venda já enviada. Falha fiscal nunca desfaz a venda: fica sinalizada na fila. */
  private async emitirFiscal(chave: string, vendaId: string, api: ApiEnvioVendas): Promise<void> {
    if (!api.emitirFiscal) {
      await this.atualizar(chave, { fiscal: { situacao: 'NAO_EMITIDO' } });
      return;
    }
    try {
      const doc = await api.emitirFiscal(vendaId);
      const situacao = doc.situacao === 'AUTORIZADO' ? 'AUTORIZADO' : doc.situacao === 'REJEITADO' ? 'REJEITADO' : 'INCERTO';
      await this.atualizar(chave, { fiscal: { situacao, motivo: doc.motivo ?? undefined } });
    } catch (e) {
      if (e instanceof ErroApi && e.codigo === 'FISCAL_NAO_CONFIGURADO') {
        await this.atualizar(chave, { fiscal: { situacao: 'NAO_CONFIGURADO' } });
      } else if (e instanceof ErroApi && e.codigo === 'RETORNO_INCERTO') {
        await this.atualizar(chave, { fiscal: { situacao: 'INCERTO', motivo: e.message } });
      } else if (e instanceof ErroApi && e.status < 500) {
        await this.atualizar(chave, { fiscal: { situacao: 'REJEITADO', motivo: e.message } });
      } else {
        await this.atualizar(chave, { fiscal: { situacao: 'INCERTO', motivo: 'Sem resposta do emissor. Consulte antes de emitir de novo.' } });
      }
    }
  }

  /** Tenta de novo o fiscal de uma venda enviada cujo documento foi rejeitado ou ficou incerto. */
  async reemitirFiscal(chave: string, api: ApiEnvioVendas): Promise<void> {
    const v = this.vendas.find((x) => x.chaveOperacao === chave);
    if (!v || v.estado !== 'ENVIADA' || !v.registrada) return;
    if (v.fiscal?.situacao !== 'REJEITADO' && v.fiscal?.situacao !== 'INCERTO') return;
    await this.emitirFiscal(chave, v.registrada.id, api);
  }
}
