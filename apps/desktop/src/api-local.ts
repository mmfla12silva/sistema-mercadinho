import { spawn, type ChildProcess } from 'node:child_process';
import { closeSync, existsSync, mkdtempSync, openSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { setTimeout as esperar } from 'node:timers/promises';

const chaves = ['DB_URL', 'DB_USER', 'DB_PASSWORD', 'BOOTSTRAP_LOJA_NOME', 'BOOTSTRAP_ADMIN_NOME',
  'BOOTSTRAP_ADMIN_EMAIL', 'BOOTSTRAP_ADMIN_SENHA'] as const;

/** Só as chaves conhecidas; texto vazio é omitido para a API manter o padrão dela. */
export function ambienteDaConfiguracao(dados: unknown): NodeJS.ProcessEnv {
  if (!dados || typeof dados !== 'object') throw new Error('Configuração da API local inválida.');
  const env: NodeJS.ProcessEnv = {};
  for (const chave of chaves) {
    const valor = (dados as Record<string, unknown>)[chave];
    if (typeof valor === 'string' && valor.trim() !== '') env[chave] = valor;
  }
  return env;
}

export function iniciarApiLocal(pacote: string, pastaDados: string) {
  const configuracao = join(pastaDados, 'api-local.json');
  if (!existsSync(configuracao)) {
    writeFileSync(configuracao, JSON.stringify({
      DB_URL: 'jdbc:postgresql://127.0.0.1:5432/mercadinho',
      DB_USER: 'mercadinho',
      DB_PASSWORD: '',
      BOOTSTRAP_LOJA_NOME: 'Mercadinho',
      BOOTSTRAP_ADMIN_NOME: 'Administrador',
      BOOTSTRAP_ADMIN_EMAIL: 'admin@mercadinho.local',
      BOOTSTRAP_ADMIN_SENHA: '',
    }, null, 2), { flag: 'wx', mode: 0o600 });
  }

  const dados: unknown = JSON.parse(readFileSync(configuracao, 'utf8'));
  const env = ambienteDaConfiguracao(dados);
  if (!env.DB_PASSWORD || !env.DB_USER ||
      !/^jdbc:postgresql:\/\/(127\.0\.0\.1|localhost):\d+\/[a-zA-Z0-9_]+$/.test(env.DB_URL ?? '')) {
    throw new Error('Configure o usuário, a senha e a URL do PostgreSQL local no arquivo api-local.json.');
  }

  const temporaria = mkdtempSync(join(pastaDados, 'api-pronta-'));
  const marcador = join(temporaria, 'porta');
  const log = join(pastaDados, 'api-local.log');
  let filho: ChildProcess;
  try {
    const saida = openSync(log, 'w', 0o600);
    try {
      filho = spawn(join(pacote, 'java', 'bin', 'java.exe'), ['-jar', join(pacote, 'mercadinho-api.jar')], {
        cwd: pastaDados,
        env: {
          SystemRoot: process.env.SystemRoot,
          TEMP: process.env.TEMP,
          TMP: process.env.TMP,
          ...env,
          SERVER_ADDRESS: '127.0.0.1',
          PORT: '0',
          MERCADINHO_DESKTOP_READY_FILE: marcador,
        },
        windowsHide: true,
        stdio: ['pipe', saida, saida],
      });
    } finally {
      closeSync(saida);
    }
  } catch (erro) {
    rmSync(temporaria, { recursive: true, force: true });
    throw erro;
  }

  filho.stdin?.on('error', () => { /* o processo pode encerrar antes do pipe */ });
  const encerrado = new Promise<void>(resolve => {
    filho.once('close', () => resolve());
    filho.once('error', erro => {
      console.error('Falha ao iniciar Java:', erro.name);
      resolve();
    });
  });

  async function parar() {
    filho.stdin?.end();
    const saiu = await Promise.race([encerrado.then(() => true), esperar(5000, false, { ref: false })]);
    if (!saiu) {
      filho.kill();
      await encerrado;
    }
  }

  async function aguardar() {
    const limite = Date.now() + 120_000;
    try {
      while (Date.now() < limite) {
        if (await Promise.race([encerrado.then(() => true), esperar(250, false)])) break;
        if (!existsSync(marcador)) continue;
        const porta = Number(readFileSync(marcador, 'utf8').trim());
        if (!Number.isInteger(porta) || porta < 1 || porta > 65535) continue;
        const url = `http://127.0.0.1:${porta}`;
        const resposta = await fetch(`${url}/api/v1/saude`, { signal: AbortSignal.timeout(1500) }).catch(() => null);
        if (resposta?.ok) {
          const saude = await resposta.json() as { status?: string; banco?: string };
          if (saude.status === 'UP' && saude.banco === 'UP') return url;
        }
      }
      throw new Error('A API local não ficou pronta. Confira o serviço PostgreSQL, as credenciais e o log.');
    } finally {
      // O marcador é exclusivo deste processo e não é usado após a inicialização.
      rmSync(temporaria, { recursive: true, force: true });
    }
  }

  return { aguardar, parar };
}
