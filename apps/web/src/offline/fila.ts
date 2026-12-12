import { ErroApi, type NovoAjusteEstoque } from '@mercadinho/contracts';
import { gravarJson, lerJson, type Armazenamento, type Escopo } from './armazenamento';
import { ehFalhaDeRede } from './catalogo';

export type EstadoOperacao = 'PENDENTE' | 'ENVIANDO' | 'ENVIADA' | 'REJEITADA' | 'CONFLITO' | 'SEM_PERMISSAO';

export interface OperacaoFila {
  /** Gerada uma vez, ao criar a operação, e reutilizada em todo reenvio: a API não duplica o movimento. */
  chaveOperacao: string;
  tipo: 'CONTAGEM';
  dados: NovoAjusteEstoque;
  descricao: string;
  criadoEm: string;
  estado: EstadoOperacao;
  tentativas: number;
  erro?: string;
  codigoErro?: string;
  /** Resumo do retorno da API quando enviada. */
  retorno?: string;
}

export interface NovaOperacao {
  dados: NovoAjusteEstoque;
  descricao: string;
}

/** Envia uma operação à API e devolve o resumo do retorno. Lança ErroApi ou erro de rede. */
export type Enviar = (operacao: OperacaoFila) => Promise<string>;

export interface ResultadoEnvio {
  enviadas: number;
  falhas: number;
  /** `rede`: parou por falta de conexão ou erro do servidor. `sessao`: sessão expirada ou revogada. */
  interrompidaPor?: 'rede' | 'sessao';
}

const MAX_HISTORICO = 50;

interface Salvo {
  operacoes: OperacaoFila[];
  ultimaSincronizacao?: string;
}

/**
 * Fila persistente de contagens. Fica no armazenamento do usuário e da loja, sobrevive à recarga e reenvia
 * de forma idempotente. Nada é sobrescrito em silêncio: rejeição, conflito e falta de permissão ficam na
 * fila com a mensagem da API até o usuário resolver.
 */
export class FilaOperacoes {
  private operacoes: OperacaoFila[] = [];
  private ultima?: string;
  private enviando = false;
  private ouvintes = new Set<() => void>();
  /** Tudo que grava passa por aqui, em ordem, para uma gravação lenta nunca sobrepor uma mais nova. */
  private gravacao: Promise<void> = Promise.resolve();

  constructor(
    private readonly arm: Armazenamento,
    private readonly escopo: Escopo,
    private readonly agora: () => Date = () => new Date(),
  ) {}

  async carregar(): Promise<void> {
    const salvo = (await lerJson<Salvo>(this.arm, this.escopo, 'fila')) ?? { operacoes: [] };
    // Operação que estava em envio quando a página recarregou volta a pendente: o reenvio usa a mesma chave.
    this.operacoes = (salvo.operacoes ?? []).map((o) => (o.estado === 'ENVIANDO' ? { ...o, estado: 'PENDENTE' as const } : o));
    this.ultima = salvo.ultimaSincronizacao;
    this.avisar();
  }

  assinar(ouvinte: () => void): () => void {
    this.ouvintes.add(ouvinte);
    return () => this.ouvintes.delete(ouvinte);
  }

  private avisar() {
    this.ouvintes.forEach((o) => o());
  }

  private persistir(): Promise<void> {
    const enviadas = this.operacoes.filter((o) => o.estado === 'ENVIADA');
    const excedente = enviadas.length - MAX_HISTORICO;
    if (excedente > 0) {
      const descartar = new Set(enviadas.slice(0, excedente).map((o) => o.chaveOperacao));
      this.operacoes = this.operacoes.filter((o) => !descartar.has(o.chaveOperacao));
    }
    const salvo: Salvo = { operacoes: this.operacoes, ultimaSincronizacao: this.ultima };
    this.avisar();
    this.gravacao = this.gravacao.then(() => gravarJson(this.arm, this.escopo, 'fila', salvo));
    return this.gravacao;
  }

  listar(): readonly OperacaoFila[] {
    return this.operacoes;
  }

  get ultimaSincronizacao(): string | undefined {
    return this.ultima;
  }

  /** Itens que ainda dependem de envio ou de uma ação do usuário. */
  resumo() {
    const conta = (...e: EstadoOperacao[]) => this.operacoes.filter((o) => e.includes(o.estado)).length;
    return {
      pendentes: conta('PENDENTE', 'ENVIANDO'),
      comProblema: conta('REJEITADA', 'CONFLITO', 'SEM_PERMISSAO'),
      enviadas: conta('ENVIADA'),
    };
  }

  async enfileirar(nova: NovaOperacao): Promise<OperacaoFila> {
    if (this.operacoes.some((o) => o.chaveOperacao === nova.dados.chaveOperacao)) {
      throw new Error('Esta contagem já está na fila.');
    }
    const operacao: OperacaoFila = {
      ...nova,
      tipo: 'CONTAGEM',
      chaveOperacao: nova.dados.chaveOperacao,
      criadoEm: this.agora().toISOString(),
      estado: 'PENDENTE',
      tentativas: 0,
    };
    this.operacoes = [...this.operacoes, operacao];
    await this.persistir();
    return operacao;
  }

  private atualizar(chave: string, mudanca: Partial<OperacaoFila>): Promise<void> {
    this.operacoes = this.operacoes.map((o) => (o.chaveOperacao === chave ? { ...o, ...mudanca } : o));
    return this.persistir();
  }

  /** Devolve à fila uma operação rejeitada ou sem permissão (ex.: após o gerente conceder o acesso). Mantém a chave. */
  async reenfileirar(chave: string): Promise<void> {
    const o = this.operacoes.find((x) => x.chaveOperacao === chave);
    if (!o || (o.estado !== 'REJEITADA' && o.estado !== 'SEM_PERMISSAO')) return;
    await this.atualizar(chave, { estado: 'PENDENTE', erro: undefined, codigoErro: undefined });
  }

  /** Descarta uma operação que o usuário decidiu abandonar. Só vale para as que a API não aceitou. */
  async descartar(chave: string): Promise<void> {
    const o = this.operacoes.find((x) => x.chaveOperacao === chave);
    if (!o || (o.estado !== 'REJEITADA' && o.estado !== 'CONFLITO' && o.estado !== 'SEM_PERMISSAO')) return;
    this.operacoes = this.operacoes.filter((x) => x.chaveOperacao !== chave);
    await this.persistir();
  }

  /** Envia as pendentes em ordem. Uma execução por vez; chamadas simultâneas retornam sem enviar. */
  async sincronizar(enviar: Enviar): Promise<ResultadoEnvio> {
    const resultado: ResultadoEnvio = { enviadas: 0, falhas: 0 };
    if (this.enviando) return resultado;
    this.enviando = true;
    try {
      for (const op of this.operacoes.filter((o) => o.estado === 'PENDENTE')) {
        await this.atualizar(op.chaveOperacao, { estado: 'ENVIANDO', tentativas: op.tentativas + 1 });
        try {
          const retorno = await enviar(op);
          this.ultima = this.agora().toISOString();
          await this.atualizar(op.chaveOperacao, { estado: 'ENVIADA', retorno, erro: undefined, codigoErro: undefined });
          resultado.enviadas++;
        } catch (e) {
          if (e instanceof ErroApi && e.status === 401) {
            await this.atualizar(op.chaveOperacao, { estado: 'PENDENTE' });
            resultado.interrompidaPor = 'sessao';
            break;
          }
          if (ehFalhaDeRede(e) || (e instanceof ErroApi && e.status >= 500)) {
            await this.atualizar(op.chaveOperacao, { estado: 'PENDENTE', erro: 'Sem conexão com o servidor. Será reenviada.' });
            resultado.interrompidaPor = 'rede';
            break;
          }
          const erroApi = e as ErroApi;
          const estado: EstadoOperacao =
            erroApi.status === 403 ? 'SEM_PERMISSAO' : erroApi.codigo === 'CHAVE_OPERACAO_REUTILIZADA' ? 'CONFLITO' : 'REJEITADA';
          await this.atualizar(op.chaveOperacao, { estado, erro: erroApi.message, codigoErro: erroApi.codigo });
          resultado.falhas++;
        }
      }
    } finally {
      this.enviando = false;
    }
    return resultado;
  }
}
