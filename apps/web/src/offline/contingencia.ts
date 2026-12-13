import type { SituacaoContingencia, TurnoCaixa } from '@mercadinho/contracts';
import { gravarJson, lerJson, type Armazenamento, type Escopo } from './armazenamento';

/**
 * Contingência do caixa (PDV-04): o que o terminal pode, não pode e deixa pendente enquanto a API não responde.
 * Este módulo só reflete a política que a API entregou na última conexão; a API a reconfere em cada venda enviada.
 */

export type Disponibilidade = 'PERMITIDA' | 'BLOQUEADA' | 'PENDENTE';

export interface OperacaoDoCaixa {
  id: string;
  nome: string;
  situacao: Disponibilidade;
  /** Por que está nesta situação, em linguagem do operador. */
  motivo: string;
}

export interface EntradaClassificacao {
  online: boolean;
  /** Política guardada na última conexão; `null` se este aparelho nunca a recebeu (nada é permitido). */
  politica: SituacaoContingencia | null;
  /** Há um turno aberto conhecido (da API ou guardado no aparelho). */
  turnoAberto: boolean;
  /** Sessão recusada pela API no último ciclo: nada é enviado até entrar de novo. */
  sessaoInvalida?: boolean;
  /** Vendas aguardando envio e vendas que pedem uma decisão. */
  vendasPendentes: number;
  vendasComProblema: number;
  contagensPendentes?: number;
}

const BLOQUEADA_SEM_REDE = 'Exige a API: a regra e o saldo são conferidos no servidor.';

/** Classifica cada operação do caixa. É função pura: a mesma entrada sempre dá a mesma lista, que a interface mostra. */
export function classificarOperacoes(e: EntradaClassificacao): OperacaoDoCaixa[] {
  const lista: OperacaoDoCaixa[] = [];
  const add = (id: string, nome: string, situacao: Disponibilidade, motivo: string) => lista.push({ id, nome, situacao, motivo });

  if (e.online) {
    add('venda-dinheiro', 'Venda avulsa em dinheiro', 'PERMITIDA', 'Com rede, a venda é confirmada na hora pelo servidor.');
    add('venda-eletronica', 'Venda com cartão ou Pix', 'PERMITIDA', 'Com rede, a referência da transação é conferida na venda.');
  } else {
    const motivoBase = motivoDaContingencia(e);
    add('venda-dinheiro', 'Venda avulsa em dinheiro', motivoBase ? 'BLOQUEADA' : 'PERMITIDA', motivoBase ?? 'Fica guardada neste aparelho e é enviada ao voltar a rede.');
    if (motivoBase) {
      add('venda-eletronica', 'Venda com cartão ou Pix', 'BLOQUEADA', motivoBase);
    } else if (e.politica?.cartaoPix) {
      add('venda-eletronica', 'Venda com cartão ou Pix', 'PERMITIDA', 'Só com a transação já confirmada na maquininha ou no Pix; a referência é conferida ao reconectar.');
    } else {
      add('venda-eletronica', 'Venda com cartão ou Pix', 'BLOQUEADA', 'A loja só aceita dinheiro em contingência: o pagamento não pode ser confirmado sem rede.');
    }
  }

  add(
    'fiado',
    'Venda fiada ou para cliente identificado',
    'BLOQUEADA',
    e.online ? 'Indisponível até o cadastro de clientes e a decisão da loja.' : 'Sem o saldo confirmado online, o PDV não finaliza fiado nem cliente identificado.',
  );
  add('desconto', 'Desconto acima da alçada', e.online ? 'PERMITIDA' : 'BLOQUEADA', e.online ? 'Com a aprovação do gerente presente.' : 'A aprovação do gerente é conferida na API.');
  add('abrir-turno', 'Abrir turno', e.online ? 'PERMITIDA' : 'BLOQUEADA', e.online ? 'Conferido na API.' : BLOQUEADA_SEM_REDE);
  add('movimentos', 'Sangria, suprimento, devolução e estorno', e.online ? 'PERMITIDA' : 'BLOQUEADA', e.online ? 'Conforme as permissões do perfil.' : BLOQUEADA_SEM_REDE);

  const pendencias = e.vendasPendentes + e.vendasComProblema;
  if (!e.turnoAberto) {
    add('fechar-turno', 'Fechar turno', 'BLOQUEADA', 'Não há turno aberto neste aparelho.');
  } else if (!e.online) {
    add('fechar-turno', 'Fechar turno', 'BLOQUEADA', 'Sem rede o turno fica aberto; o fechamento provisório com pendências ainda não foi decidido pela loja.');
  } else if (pendencias > 0) {
    add('fechar-turno', 'Fechar turno', 'BLOQUEADA', `Há ${pendencias} venda(s) de contingência sem confirmação: envie ou trate antes de fechar.`);
  } else {
    add('fechar-turno', 'Fechar turno', 'PERMITIDA', 'Sem vendas pendentes de envio.');
  }

  add('contagem', 'Contagem de estoque', 'PERMITIDA', 'Entra na fila do aparelho e é reenviada sem duplicidade ao reconectar.');

  if (e.vendasPendentes > 0) {
    add('pendentes', 'Vendas aguardando envio', 'PENDENTE', `${e.vendasPendentes} venda(s) guardada(s) neste aparelho; saem ao voltar a rede.`);
  }
  if (e.vendasComProblema > 0) {
    add('problemas', 'Vendas que pedem decisão', 'PENDENTE', `${e.vendasComProblema} venda(s) com conflito, rejeição ou pagamento incerto: trate no painel.`);
  }
  if ((e.contagensPendentes ?? 0) > 0) {
    add('contagens', 'Contagens aguardando envio', 'PENDENTE', `${e.contagensPendentes} contagem(ns) na fila.`);
  }
  if (e.sessaoInvalida) {
    add('sessao', 'Envio das pendências', 'BLOQUEADA', 'Sessão encerrada ou revogada: entre de novo para enviar.');
  }
  return lista;
}

/** Motivo de a venda sem rede NÃO ser permitida, ou `null` quando é. */
export function motivoDaContingencia(
  e: Pick<EntradaClassificacao, 'politica' | 'turnoAberto' | 'sessaoInvalida'> & { terminalDoTurno?: string },
): string | null {
  if (e.sessaoInvalida) return 'A sessão foi encerrada ou revogada: entre de novo com a rede.';
  if (!e.politica) return 'Este aparelho ainda não recebeu a política de contingência da loja: nada é permitido sem rede.';
  if (!e.politica.vendaAvulsa) return 'A loja não permite vender sem rede.';
  if (!e.politica.terminalPermitido) return `O terminal ${e.politica.terminal || 'do turno'} não está autorizado a vender sem rede.`;
  if (!e.turnoAberto) return 'Não há turno aberto neste aparelho: abra o caixa com a rede antes.';
  if (e.terminalDoTurno && e.politica.terminal.toLowerCase() !== e.terminalDoTurno.trim().toLowerCase()) {
    return 'A política guardada neste aparelho é de outro terminal: conecte-se para atualizá-la.';
  }
  return null;
}

// ---------- guardado no aparelho (por loja e usuário) ----------

export interface PoliticaGuardada {
  situacao: SituacaoContingencia;
  consultadaEm: string;
}

export const lerPoliticaGuardada = (arm: Armazenamento, escopo: Escopo) => lerJson<PoliticaGuardada>(arm, escopo, 'contingencia-politica');
export const guardarPolitica = (arm: Armazenamento, escopo: Escopo, situacao: SituacaoContingencia, agora = new Date()) =>
  gravarJson(arm, escopo, 'contingencia-politica', { situacao, consultadaEm: agora.toISOString() } satisfies PoliticaGuardada);

/**
 * O turno aberto é guardado para que a queda de rede ou o reinício do aparelho não "feche" o caixa na tela.
 * A API continua sendo quem vale: se o turno já estiver fechado lá, a venda enviada volta como conflito.
 */
export const lerTurnoGuardado = (arm: Armazenamento, escopo: Escopo) => lerJson<TurnoCaixa>(arm, escopo, 'turno-aberto');
export const guardarTurno = (arm: Armazenamento, escopo: Escopo, turno: TurnoCaixa) => gravarJson(arm, escopo, 'turno-aberto', turno);
export const esquecerTurno = (arm: Armazenamento, escopo: Escopo) => arm.remover(`mercadinho:v1:${encodeURIComponent(escopo.lojaId)}:${encodeURIComponent(escopo.usuarioId)}:turno-aberto`);
