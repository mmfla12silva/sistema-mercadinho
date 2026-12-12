import { execFile } from 'node:child_process';
import fs from 'node:fs';
import type { ConfigPerifericos, ProtocoloBalanca } from './config';
import { FalhaPeriferico, comLimite, normalizarFalha } from './falha';

const ENQ = 0x05;
const STX = 0x02;
const ETX = 0x03;

/**
 * Interpreta a resposta da balança e devolve o peso em kg (3 casas) ou lança `LEITURA_INVALIDA`.
 *
 * - `toledo-prix`: após ENQ, resposta `STX` + 5 dígitos em gramas + `ETX` ("01250" = 1,250 kg);
 *   `IIIII` indica peso instável e `NNNNN`/`SSSSS`, peso negativo ou sobrecarga.
 * - `texto`: linha como "  1,250 kg", "1.250" ou "250 g" (sem unidade, kg).
 *
 * O layout de cada modelo da loja ainda precisa ser confirmado no manual durante a homologação (ver docs).
 */
export function interpretarPeso(protocolo: ProtocoloBalanca, bruto: Uint8Array): number {
  const t = Buffer.from(bruto).toString('latin1');
  if (protocolo === 'toledo-prix') {
    const ini = t.indexOf(String.fromCharCode(STX));
    const fim = t.indexOf(String.fromCharCode(ETX), ini + 1);
    if (ini < 0 || fim < 0) throw new FalhaPeriferico('LEITURA_INVALIDA', 'Resposta incompleta da balança.');
    const corpo = t.slice(ini + 1, fim);
    if (/^I+$/.test(corpo)) throw new FalhaPeriferico('LEITURA_INVALIDA', 'Peso instável: aguarde a balança estabilizar.');
    if (/^[NS]+$/.test(corpo)) throw new FalhaPeriferico('LEITURA_INVALIDA', 'Balança com peso negativo ou acima da capacidade.');
    if (!/^\d{5}$/.test(corpo)) throw new FalhaPeriferico('LEITURA_INVALIDA', 'Resposta da balança em formato desconhecido.');
    return Number(corpo) / 1000;
  }
  const m = /(\d+(?:[.,]\d{1,3})?)\s*(kg|g)?/i.exec(t);
  if (!m?.[1]) throw new FalhaPeriferico('LEITURA_INVALIDA', 'Resposta da balança em formato desconhecido.');
  const valor = Number(m[1].replace(',', '.'));
  const kg = m[2]?.toLowerCase() === 'g' ? valor / 1000 : valor;
  return Math.round(kg * 1000) / 1000;
}

/** Porta serial já aberta: escreve o pedido e devolve os bytes recebidos até o fim do quadro. */
export interface PortaSerial {
  perguntar(pedido: Uint8Array | null, terminador: number[], limiteMs: number): Promise<Uint8Array>;
  fechar(): Promise<void>;
}

export type AbrirSerial = (porta: string, baud: number) => Promise<PortaSerial>;

function configurarModo(porta: string, baud: number): Promise<void> {
  if (process.platform !== 'win32') return Promise.resolve();
  return new Promise((resolver, rejeitar) => {
    execFile('mode', [`${porta}:`, `BAUD=${baud}`, 'PARITY=N', 'DATA=8', 'STOP=1', 'to=off'], { windowsHide: true, timeout: 4000 }, (e) =>
      e ? rejeitar(e) : resolver(),
    );
  });
}

/** Porta COM do Windows aberta como arquivo de dispositivo, sem módulo nativo. */
export const abrirSerialWindows: AbrirSerial = async (porta, baud) => {
  await configurarModo(porta, baud);
  const arquivo = await fs.promises.open(`\\\\.\\${porta}`, 'r+');
  return {
    async perguntar(pedido, terminador, limiteMs) {
      if (pedido) await arquivo.write(pedido);
      const recebido: number[] = [];
      const ler = async (): Promise<Uint8Array> => {
        const pedaco = Buffer.alloc(64);
        for (;;) {
          const { bytesRead } = await arquivo.read(pedaco, 0, pedaco.length, null);
          if (bytesRead === 0) continue;
          recebido.push(...pedaco.subarray(0, bytesRead));
          if (terminador.some((t) => recebido.includes(t)) || recebido.length > 256) return Uint8Array.from(recebido);
        }
      };
      return comLimite(ler(), limiteMs, 'Balança');
    },
    fechar: () => arquivo.close(),
  };
};

/** Pergunta o peso à balança configurada. Sempre fecha a porta, inclusive no erro. */
export async function lerPesoDaBalanca(
  cfg: NonNullable<ConfigPerifericos['balanca']>,
  abrir: AbrirSerial = abrirSerialWindows,
  limiteMs = 2500,
): Promise<number> {
  let porta: PortaSerial | undefined;
  try {
    porta = await abrir(cfg.porta, cfg.baud);
    const pedido = cfg.protocolo === 'toledo-prix' ? Uint8Array.from([ENQ]) : null;
    const terminador = cfg.protocolo === 'toledo-prix' ? [ETX] : [0x0a, 0x0d];
    return interpretarPeso(cfg.protocolo, await porta.perguntar(pedido, terminador, limiteMs));
  } catch (e) {
    throw normalizarFalha(e, 'Balança');
  } finally {
    await porta?.fechar().catch(() => undefined);
  }
}
