/** Ciclo de vida da API local (#142): uma JVM por vez, reinício a pedido e nenhum reinício automático. */
export interface ProcessoApi {
  aguardar(): Promise<string>;
  parar(): Promise<void>;
  /** Resolve quando o processo encerra, a pedido ou sozinho. */
  encerrado: Promise<void>;
}

export type ResultadoReinicio = 'ok' | 'ocupado' | 'encerrando';

export function criarControleApi({ preparar, aoCair }: {
  /** Valida a configuração salva (lança se inválida) e devolve quem inicia o processo com ela. */
  preparar: () => () => ProcessoApi;
  aoCair: () => void;
}) {
  let atual: ProcessoApi | null = null;
  let url: string | null = null;
  let ocupado = false;
  let encerrando = false;
  let saindo: Promise<void> = Promise.resolve();

  function derrubar() {
    const processo = atual;
    atual = null;
    url = null;
    if (processo) saindo = processo.parar();
    return saindo;
  }

  async function reiniciar(): Promise<ResultadoReinicio> {
    if (encerrando) return 'encerrando';
    if (ocupado) return 'ocupado';
    ocupado = true;
    try {
      const iniciar = preparar(); // antes de parar: configuração inválida mantém a API no ar
      await derrubar();
      if (encerrando) return 'encerrando';
      const processo = iniciar();
      atual = processo;
      try {
        const pronta = await processo.aguardar();
        if (encerrando) return 'encerrando';
        url = pronta;
      } catch (erro) {
        await derrubar();
        if (encerrando) return 'encerrando';
        throw erro;
      }
      void processo.encerrado.then(() => {
        if (atual !== processo) return;
        atual = null;
        url = null;
        aoCair();
      });
      return 'ok';
    } finally {
      ocupado = false;
    }
  }

  return {
    url: () => url,
    reiniciar,
    parar() {
      encerrando = true;
      return derrubar();
    },
  };
}
