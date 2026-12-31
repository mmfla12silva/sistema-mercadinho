/**
 * Backup da instalação local (MERC-REV-020): arquivo único, cifrado e autenticado (AES-256-GCM, chave derivada da
 * frase da loja), com as contagens por tabela para conferir a restauração. O dump nunca é gravado sem cifrar na
 * pasta de destino.
 */
import { createCipheriv, createDecipheriv, randomBytes, scryptSync } from 'node:crypto';
import { createReadStream, createWriteStream, readdirSync, renameSync, rmSync, statSync, openSync, readSync, closeSync } from 'node:fs';
import { join } from 'node:path';
import { Transform, type Readable, type TransformCallback } from 'node:stream';
import { pipeline } from 'node:stream/promises';

export interface Manifesto {
  criadoEm: string;
  versaoApp: string;
  contagens: Record<string, number>;
}

const MARCA = Buffer.from('MERCBKP1');
const SAL = 16;
const VETOR = 12;
const SELO = 16;
const CABECALHO = MARCA.length + SAL + VETOR;
const NOME = /^mercadinho-(\d{4})(\d{2})(\d{2})T(\d{2})(\d{2})(\d{2})Z\.mbk$/;

const chave = (frase: string, sal: Buffer) => scryptSync(frase.normalize('NFC'), sal, 32, { N: 2 ** 15, maxmem: 2 ** 26 });

export function validarFrase(frase: string): string {
  if (frase.length < 16) throw new Error('A frase do backup precisa de pelo menos 16 caracteres.');
  return frase;
}

export async function gravarBackup(
  pasta: string,
  frase: string,
  manifesto: Manifesto,
  dump: Readable,
  /** Resolve quando o programa que gera o dump termina bem. */
  fim: Promise<void>,
  agora: Date,
): Promise<string> {
  const destino = join(pasta, `mercadinho-${agora.toISOString().replace(/[-:]|\.\d+/g, '')}.mbk`);
  const parcial = `${destino}.parcial`;
  const sal = randomBytes(SAL);
  const vetor = randomBytes(VETOR);
  const cifra = createCipheriv('aes-256-gcm', chave(frase, sal), vetor);
  const texto = Buffer.from(JSON.stringify(manifesto));
  const tamanho = Buffer.alloc(4);
  tamanho.writeUInt32BE(texto.length);
  const saida = createWriteStream(parcial, { mode: 0o600 });
  try {
    saida.write(Buffer.concat([MARCA, sal, vetor]));
    const cifrar = new Transform({
      transform: (parte: Buffer, _c, pronto) => pronto(null, cifra.update(parte)),
      flush(pronto) {
        this.push(cifra.final());
        pronto(null, cifra.getAuthTag());
      },
    });
    cifrar.write(Buffer.concat([tamanho, texto]));
    await Promise.all([pipeline(dump, cifrar, saida), fim]);
    renameSync(parcial, destino);
    return destino;
  } catch (erro) {
    saida.destroy();
    await new Promise((r) => (saida.closed ? r(null) : saida.once('close', () => r(null))));
    rmSync(parcial, { force: true });
    throw erro;
  }
}

/** Decifra para `saida` (o dump puro) e devolve o manifesto. Qualquer falha apaga o que foi escrito. */
export async function abrirBackup(arquivo: string, frase: string, saida: string): Promise<Manifesto> {
  const tamanho = statSync(arquivo).size;
  const cabecalho = Buffer.alloc(CABECALHO);
  const selo = Buffer.alloc(SELO);
  const descritor = openSync(arquivo, 'r');
  try {
    readSync(descritor, cabecalho, 0, CABECALHO, 0);
    if (tamanho < CABECALHO + SELO || !cabecalho.subarray(0, MARCA.length).equals(MARCA)) {
      throw new Error('Este arquivo não é um backup do Sistema Mercadinho.');
    }
    readSync(descritor, selo, 0, SELO, tamanho - SELO);
  } finally {
    closeSync(descritor);
  }
  const sal = cabecalho.subarray(MARCA.length, MARCA.length + SAL);
  const decifra = createDecipheriv('aes-256-gcm', chave(frase, sal), cabecalho.subarray(MARCA.length + SAL));
  decifra.setAuthTag(selo);

  let inicio = Buffer.alloc(0);
  let manifesto: Manifesto | undefined;
  const separar = new Transform({
    transform(parte: Buffer, _c, pronto: TransformCallback) {
      if (manifesto) return pronto(null, parte);
      inicio = Buffer.concat([inicio, parte]);
      if (inicio.length < 4 || inicio.length < 4 + inicio.readUInt32BE()) return pronto();
      const fim = 4 + inicio.readUInt32BE();
      try {
        manifesto = JSON.parse(inicio.subarray(4, fim).toString('utf8')) as Manifesto;
      } catch {
        return pronto(new Error('manifesto'));
      }
      pronto(null, inicio.subarray(fim));
    },
  });
  try {
    await pipeline(createReadStream(arquivo, { start: CABECALHO, end: tamanho - SELO - 1 }), decifra, separar,
      createWriteStream(saida, { mode: 0o600 }));
    if (!manifesto) throw new Error('manifesto');
    return manifesto;
  } catch {
    rmSync(saida, { force: true });
    throw new Error('Frase incorreta ou arquivo de backup danificado.');
  }
}

export interface EstadoBackup {
  ultimoOk?: string;
  /** Versão do aplicativo no último backup: mudou, há atualização a proteger. */
  versaoApp?: string;
}

/** O número da versão pode se repetir entre pacotes: o arquivo da API é o que traz as migrações novas. */
export function identificarPacote(versaoApp: string, jarDaApi: string): string {
  try {
    const { size, mtimeMs } = statSync(jarDaApi);
    return `${versaoApp}:${size}:${Math.round(mtimeMs)}`;
  } catch {
    return versaoApp;
  }
}

export function motivoDoBackup(estado: EstadoBackup, versao: string, agora: Date): 'atualizacao' | 'diario' | null {
  if (estado.versaoApp !== versao) return 'atualizacao';
  if (!estado.ultimoOk || agora.getTime() - Date.parse(estado.ultimoOk) >= 24 * 3600_000) return 'diario';
  return null;
}

/** Só arquivos com o nome do sistema, com mais de 30 dias e fora os 7 mais novos. */
export function aEliminar(nomes: string[], agora: Date): string[] {
  const nossos = nomes.filter((n) => NOME.test(n)).sort();
  return nossos.slice(0, Math.max(0, nossos.length - 7)).filter((n) => {
    const [, a, m, d, h, min, s] = NOME.exec(n)!;
    return agora.getTime() - Date.parse(`${a}-${m}-${d}T${h}:${min}:${s}Z`) > 30 * 24 * 3600_000;
  });
}

export function limparAntigos(pasta: string, agora: Date): void {
  for (const nome of aEliminar(readdirSync(pasta), agora)) rmSync(join(pasta, nome), { force: true });
}
