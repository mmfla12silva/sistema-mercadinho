/** Armazenamento chave-valor assíncrono. No app usa AsyncStorage; nos testes, memória. */
export interface Armazenamento {
  obter(chave: string): Promise<string | null>;
  gravar(chave: string, valor: string): Promise<void>;
  remover(chave: string): Promise<void>;
  /** Todas as chaves gravadas: serve à limpeza de dados de quem não está mais usando o aparelho. */
  chaves(): Promise<string[]>;
}

export function armazenamentoMemoria(inicial: Record<string, string> = {}): Armazenamento & { dados: Map<string, string> } {
  const dados = new Map(Object.entries(inicial));
  return {
    dados,
    obter: async (chave) => dados.get(chave) ?? null,
    gravar: async (chave, valor) => {
      dados.set(chave, valor);
    },
    remover: async (chave) => {
      dados.delete(chave);
    },
    chaves: async () => [...dados.keys()],
  };
}

/** Identifica de quem são os dados locais: tudo é gravado sob loja e usuário, nunca compartilhado. */
export interface Escopo {
  lojaId: string;
  usuarioId: string;
}

export function chaveEscopo(escopo: Escopo, nome: string): string {
  return `mercadinho:v1:${encodeURIComponent(escopo.lojaId)}:${encodeURIComponent(escopo.usuarioId)}:${nome}`;
}
