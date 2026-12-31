/** Configuração, agenda e retenção do backup local. A frase fica cifrada pelo Windows, só neste computador. */
import { existsSync, readFileSync, statSync, writeFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { limparAntigos, motivoDoBackup, validarFrase, type EstadoBackup } from './backup';
import type { Cifra } from './cofre';

interface Estado extends EstadoBackup {
  pasta?: string;
  frase?: string;
  ultimaFalha?: string;
}

export function criarServicoDeBackup(deps: {
  dados: string;
  versao: string;
  cifra: Cifra;
  agora: () => Date;
  fazer: (pasta: string, frase: string, versao: string, agora: Date) => Promise<string>;
}) {
  const arquivo = join(deps.dados, 'backup.json');
  let emAndamento: Promise<string> | null = null;

  function ler(): Estado {
    try {
      return JSON.parse(readFileSync(arquivo, 'utf8')) as Estado;
    } catch {
      return {};
    }
  }
  const gravar = (estado: Estado) => writeFileSync(arquivo, JSON.stringify(estado, null, 2), { mode: 0o600 });
  const configurado = () => {
    const e = ler();
    return !!(e.pasta && e.frase);
  };

  function executar(): Promise<string> {
    emAndamento ??= (async () => {
      const { pasta, frase } = ler();
      if (!pasta || !frase) throw new Error('O backup ainda não foi configurado.');
      try {
        const agora = deps.agora();
        if (!existsSync(pasta)) throw new Error(`A pasta de backup não está disponível: ${pasta}`);
        const criado = await deps.fazer(pasta, deps.cifra.decifrar(Buffer.from(frase, 'base64')), deps.versao, agora);
        gravar({ ...ler(), ultimoOk: agora.toISOString(), versaoApp: deps.versao, ultimaFalha: undefined });
        try {
          limparAntigos(pasta, agora);
        } catch {
          // A cópia nova está gravada; a limpeza fica para a próxima.
        }
        return criado;
      } catch (erro) {
        gravar({ ...ler(), ultimaFalha: erro instanceof Error ? erro.message : 'Falha no backup.' });
        throw erro;
      }
    })().finally(() => {
      emAndamento = null;
    });
    return emAndamento;
  }

  return {
    configurado,
    situacao() {
      const { pasta, ultimoOk, ultimaFalha } = ler();
      return { pasta, ultimoOk, ultimaFalha };
    },
    configurar(pasta: string, frase: string) {
      validarFrase(frase);
      if (!existsSync(pasta) || !statSync(pasta).isDirectory()) throw new Error('Escolha uma pasta que exista.');
      if (resolve(pasta).toLowerCase() === resolve(deps.dados).toLowerCase()) throw new Error('Escolha outra pasta, fora dos dados do aplicativo.');
      if (!deps.cifra.disponivel()) throw new Error('O Windows não permitiu guardar a frase com segurança neste computador.');
      // Sem a versão anterior: a próxima verificação faz um backup já na pasta nova.
      gravar({ pasta, frase: deps.cifra.cifrar(frase).toString('base64') });
    },
    executar,
    async rodarSeNecessario() {
      if (!configurado()) return null;
      const motivo = motivoDoBackup(ler(), deps.versao, deps.agora());
      if (motivo) await executar();
      return motivo;
    },
  };
}

export type ServicoDeBackup = ReturnType<typeof criarServicoDeBackup>;
