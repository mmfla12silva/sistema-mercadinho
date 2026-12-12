import fs from 'node:fs';
import path from 'node:path';
import { sessaoExpirada, validarSessaoGuardada, type SessaoGuardada } from './ipc';

/** Cifra do sistema operacional (no Windows, DPAPI via `safeStorage` do Electron). */
export interface Cifra {
  disponivel(): boolean;
  cifrar(texto: string): Buffer;
  decifrar(dados: Buffer): string;
}

/**
 * Guarda a sessão do operador do terminal cifrada no perfil do usuário do Windows.
 * Só existe uma sessão por terminal: gravar substitui a anterior, e logout ou troca de operador apagam.
 * Sem cifra disponível nada é gravado (o operador entra de novo), e sessão expirada é descartada na leitura.
 */
export function criarCofreDeSessao(arquivo: string, cifra: Cifra, agora: () => Date = () => new Date()) {
  function limpar(): void {
    fs.rmSync(arquivo, { force: true });
  }

  return {
    ler(): SessaoGuardada | null {
      if (!cifra.disponivel() || !fs.existsSync(arquivo)) return null;
      try {
        const sessao = validarSessaoGuardada(JSON.parse(cifra.decifrar(fs.readFileSync(arquivo))));
        if (sessao && !sessaoExpirada(sessao, agora())) return sessao;
      } catch {
        // arquivo corrompido ou de outro usuário do Windows: não serve como sessão
      }
      limpar();
      return null;
    },
    guardar(sessao: SessaoGuardada): boolean {
      if (!cifra.disponivel()) return false;
      fs.mkdirSync(path.dirname(arquivo), { recursive: true });
      fs.writeFileSync(arquivo, cifra.cifrar(JSON.stringify(sessao)), { mode: 0o600 });
      return true;
    },
    limpar,
  };
}
