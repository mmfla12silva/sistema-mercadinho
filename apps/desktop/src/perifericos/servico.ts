import type { ComprovanteDados, ResultadoPeriferico, StatusPerifericos } from '@mercadinho/contracts';
import { lerPesoDaBalanca, type AbrirSerial, abrirSerialWindows } from './balanca';
import type { ConfigPerifericos } from './config';
import { FalhaPeriferico, comLimite, normalizarFalha } from './falha';
import { PULSO_GAVETA, INICIAR, montarComprovante, montarPaginaDeTeste } from './escpos';
import { transporteDaImpressora, type TransporteImpressora } from './transporte';

export interface DependenciasPerifericos {
  transporte: (destino: NonNullable<ConfigPerifericos['impressora']>) => TransporteImpressora;
  abrirSerial: AbrirSerial;
  limiteImpressaoMs: number;
}

const PADRAO: DependenciasPerifericos = { transporte: transporteDaImpressora, abrirSerial: abrirSerialWindows, limiteImpressaoMs: 8000 };

export interface OpcoesImpressao {
  /** Segunda via da mesma venda: nunca abre a gaveta. */
  reimpressao: boolean;
  /** Pedido da venda em dinheiro; só vale se a gaveta estiver configurada. */
  abrirGaveta: boolean;
}

const naoConfigurado = (nome: string): FalhaPeriferico => new FalhaPeriferico('NAO_CONFIGURADO', `${nome} não configurada neste terminal.`);

/**
 * Operações dos periféricos do caixa. Cada chamada devolve um resultado (nunca lança): a venda já foi registrada
 * pela API e uma falha aqui só afeta o cupom, a gaveta ou o peso. Os envios à impressora seguem em fila, um por vez.
 */
export function criarPerifericos(cfg: ConfigPerifericos, dep: DependenciasPerifericos = PADRAO) {
  let fila: Promise<unknown> = Promise.resolve();
  const emFila = <T>(trabalho: () => Promise<T>): Promise<T> => {
    const proxima = fila.then(trabalho, trabalho);
    fila = proxima.catch(() => undefined);
    return proxima;
  };

  const transporte = cfg.impressora ? dep.transporte(cfg.impressora) : null;
  const enviar = (bytes: Uint8Array): Promise<void> => {
    if (!transporte) return Promise.reject(naoConfigurado('Impressora'));
    // O limite vale aqui, para qualquer transporte: um equipamento travado não prende a fila nem a venda.
    return emFila(() =>
      comLimite(transporte.enviar(bytes, dep.limiteImpressaoMs), dep.limiteImpressaoMs, 'Impressora').catch((e: unknown) => {
        throw normalizarFalha(e, 'Impressora');
      }),
    );
  };

  async function resultado(trabalho: () => Promise<void>): Promise<ResultadoPeriferico> {
    try {
      await trabalho();
      return { ok: true };
    } catch (e) {
      const f = e instanceof FalhaPeriferico ? e : normalizarFalha(e, 'Periférico');
      return { ok: false, codigo: f.codigo, mensagem: f.message };
    }
  }

  return {
    status(): StatusPerifericos {
      return {
        impressora: cfg.impressora ? 'CONFIGURADO' : 'NAO_CONFIGURADO',
        gaveta: cfg.gaveta ? 'CONFIGURADO' : 'NAO_CONFIGURADO',
        balanca: cfg.balanca ? 'CONFIGURADO' : 'NAO_CONFIGURADO',
        colunas: cfg.colunas,
      };
    },

    imprimirComprovante(dados: ComprovanteDados, opcoes: OpcoesImpressao): Promise<ResultadoPeriferico> {
      return resultado(() =>
        enviar(
          montarComprovante(dados, {
            colunas: cfg.colunas,
            paginaCodigo: cfg.paginaCodigo,
            reimpressao: opcoes.reimpressao,
            abrirGaveta: cfg.gaveta && opcoes.abrirGaveta && !opcoes.reimpressao,
          }),
        ),
      );
    },

    imprimirTeste: (): Promise<ResultadoPeriferico> => resultado(() => enviar(montarPaginaDeTeste(cfg.colunas, cfg.paginaCodigo))),

    abrirGaveta: (): Promise<ResultadoPeriferico> =>
      resultado(() => {
        if (!cfg.gaveta) return Promise.reject(naoConfigurado('Gaveta'));
        return enviar(Uint8Array.from([...INICIAR(cfg.paginaCodigo), ...PULSO_GAVETA]));
      }),

    async lerPeso(): Promise<ResultadoPeriferico<number>> {
      if (!cfg.balanca) return { ok: false, codigo: 'NAO_CONFIGURADO', mensagem: 'Balança não configurada neste terminal.' };
      try {
        return { ok: true, valor: await lerPesoDaBalanca(cfg.balanca, dep.abrirSerial) };
      } catch (e) {
        const f = e instanceof FalhaPeriferico ? e : normalizarFalha(e, 'Balança');
        return { ok: false, codigo: f.codigo, mensagem: f.message };
      }
    },
  };
}

export type Perifericos = ReturnType<typeof criarPerifericos>;
