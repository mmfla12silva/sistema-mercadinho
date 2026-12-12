import fs from 'node:fs';
import net from 'node:net';
import type { DestinoImpressora } from './config';
import { comLimite, normalizarFalha } from './falha';

/** Envia bytes crus à impressora. Implementações: TCP (porta 9100) e arquivo de dispositivo (COMn, LPTn, compartilhamento). */
export interface TransporteImpressora {
  enviar(bytes: Uint8Array, limiteMs: number): Promise<void>;
}

function viaRede(host: string, porta: number): TransporteImpressora {
  return {
    enviar: (bytes, limiteMs) =>
      comLimite(
        new Promise<void>((resolver, rejeitar) => {
          const socket = net.createConnection({ host, port: porta });
          socket.once('error', (e) => {
            socket.destroy();
            rejeitar(normalizarFalha(e, 'Impressora'));
          });
          socket.once('connect', () => {
            socket.end(Buffer.from(bytes), () => resolver());
          });
        }),
        limiteMs,
        'Impressora',
      ),
  };
}

function viaCaminho(caminho: string): TransporteImpressora {
  // COMn e LPTn precisam do prefixo de dispositivo para o Windows aceitar COM10 ou acima.
  const alvo = /^(COM|LPT)\d+$/i.test(caminho) ? `\\\\.\\${caminho.toUpperCase()}` : caminho;
  return {
    enviar: (bytes, limiteMs) =>
      comLimite(
        fs.promises.writeFile(alvo, bytes, { flag: 'w' }).catch((e: unknown) => {
          throw normalizarFalha(e, 'Impressora');
        }),
        limiteMs,
        'Impressora',
      ),
  };
}

export function transporteDaImpressora(destino: DestinoImpressora): TransporteImpressora {
  return destino.tipo === 'rede' ? viaRede(destino.host, destino.porta) : viaCaminho(destino.caminho);
}
