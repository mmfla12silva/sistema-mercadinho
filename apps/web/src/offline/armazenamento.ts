/** Armazenamento chave-valor assíncrono. No navegador usa IndexedDB; nos testes, memória. */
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

const BANCO = 'mercadinho-offline';
const REPOSITORIO = 'kv';

function abrirBanco(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const req = indexedDB.open(BANCO, 1);
    req.onupgradeneeded = () => req.result.createObjectStore(REPOSITORIO);
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error ?? new Error('Não foi possível abrir o armazenamento local.'));
  });
}

/** IndexedDB é persistente e comporta catálogos grandes; o localStorage serve de reserva quando ele não existe. */
export function armazenamentoNavegador(): Armazenamento {
  if (typeof indexedDB === 'undefined') {
    return {
      obter: async (chave) => localStorage.getItem(chave),
      gravar: async (chave, valor) => localStorage.setItem(chave, valor),
      remover: async (chave) => localStorage.removeItem(chave),
      chaves: async () => Object.keys(localStorage),
    };
  }
  let banco: Promise<IDBDatabase> | undefined;
  const transacao = async <T>(modo: IDBTransactionMode, operar: (r: IDBObjectStore) => IDBRequest<T>): Promise<T> => {
    banco ??= abrirBanco();
    const db = await banco;
    return new Promise<T>((resolve, reject) => {
      const t = db.transaction(REPOSITORIO, modo);
      const req = operar(t.objectStore(REPOSITORIO));
      t.oncomplete = () => resolve(req.result);
      t.onerror = () => reject(t.error ?? new Error('Falha ao gravar no armazenamento local.'));
      t.onabort = () => reject(t.error ?? new Error('Gravação local cancelada.'));
    });
  };
  return {
    obter: async (chave) => ((await transacao('readonly', (r) => r.get(chave))) as string | undefined) ?? null,
    gravar: async (chave, valor) => {
      await transacao('readwrite', (r) => r.put(valor, chave));
    },
    remover: async (chave) => {
      await transacao('readwrite', (r) => r.delete(chave));
    },
    chaves: async () => ((await transacao('readonly', (r) => r.getAllKeys())) as IDBValidKey[]).map(String),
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

/** Lê um JSON do escopo; conteúdo ausente ou corrompido vira `null`, nunca uma exceção. */
export async function lerJson<T>(arm: Armazenamento, escopo: Escopo, nome: string): Promise<T | null> {
  const bruto = await arm.obter(chaveEscopo(escopo, nome));
  if (!bruto) return null;
  try {
    return JSON.parse(bruto) as T;
  } catch {
    return null;
  }
}

export function gravarJson(arm: Armazenamento, escopo: Escopo, nome: string, valor: unknown): Promise<void> {
  return arm.gravar(chaveEscopo(escopo, nome), JSON.stringify(valor));
}
