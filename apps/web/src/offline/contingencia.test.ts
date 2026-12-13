import type { SituacaoContingencia, TurnoCaixa } from '@mercadinho/contracts';
import { describe, expect, it } from 'vitest';
import { armazenamentoMemoria } from './armazenamento';
import { classificarOperacoes, esquecerTurno, guardarPolitica, guardarTurno, lerPoliticaGuardada, lerTurnoGuardado, motivoDaContingencia } from './contingencia';

const politica = (extra: Partial<SituacaoContingencia> = {}): SituacaoContingencia => ({
  versao: 2,
  terminal: 'PDV-1',
  permitida: true,
  terminalPermitido: true,
  vendaAvulsa: true,
  cartaoPix: false,
  fechamento: 'MANTER_TURNO_ABERTO',
  ...extra,
});
const base = { online: false, politica: politica(), turnoAberto: true, vendasPendentes: 0, vendasComProblema: 0 };
const por = (lista: ReturnType<typeof classificarOperacoes>, id: string) => lista.find((o) => o.id === id);

describe('classificação das operações do caixa (PDV-04)', () => {
  it('com rede, venda e fechamento estão permitidos; fiado segue indisponível', () => {
    const l = classificarOperacoes({ ...base, online: true });
    expect(por(l, 'venda-dinheiro')?.situacao).toBe('PERMITIDA');
    expect(por(l, 'venda-eletronica')?.situacao).toBe('PERMITIDA');
    expect(por(l, 'fechar-turno')?.situacao).toBe('PERMITIDA');
    expect(por(l, 'fiado')?.situacao).toBe('BLOQUEADA');
  });

  it('sem rede e com política, venda em dinheiro é permitida; cartão e Pix, fiado, desconto, abrir e fechar turno ficam bloqueados', () => {
    const l = classificarOperacoes(base);
    expect(por(l, 'venda-dinheiro')?.situacao).toBe('PERMITIDA');
    expect(por(l, 'venda-eletronica')?.situacao).toBe('BLOQUEADA');
    expect(por(l, 'fiado')?.situacao).toBe('BLOQUEADA');
    expect(por(l, 'fiado')?.motivo).toMatch(/saldo confirmado online/);
    for (const id of ['desconto', 'abrir-turno', 'movimentos', 'fechar-turno']) expect(por(l, id)?.situacao).toBe('BLOQUEADA');
    expect(por(l, 'contagem')?.situacao).toBe('PERMITIDA');
  });

  it('cartão e Pix só entram offline quando a política da loja permite', () => {
    expect(por(classificarOperacoes({ ...base, politica: politica({ cartaoPix: true }) }), 'venda-eletronica')?.situacao).toBe('PERMITIDA');
  });

  it('sem política guardada, terminal fora da lista ou sem turno, nada é permitido offline', () => {
    for (const entrada of [
      { ...base, politica: null },
      { ...base, politica: politica({ vendaAvulsa: false, permitida: false }) },
      { ...base, politica: politica({ terminalPermitido: false, permitida: false }) },
      { ...base, turnoAberto: false },
      { ...base, sessaoInvalida: true },
    ]) {
      const l = classificarOperacoes(entrada);
      expect(por(l, 'venda-dinheiro')?.situacao).toBe('BLOQUEADA');
      expect(por(l, 'venda-eletronica')?.situacao).toBe('BLOQUEADA');
    }
  });

  it('mostra o que está pendente e bloqueia o fechamento do turno enquanto houver venda sem confirmação', () => {
    const l = classificarOperacoes({ ...base, online: true, vendasPendentes: 2, vendasComProblema: 1, contagensPendentes: 3 });
    expect(por(l, 'pendentes')).toMatchObject({ situacao: 'PENDENTE' });
    expect(por(l, 'problemas')).toMatchObject({ situacao: 'PENDENTE' });
    expect(por(l, 'contagens')?.motivo).toMatch(/3 contagem/);
    expect(por(l, 'fechar-turno')?.situacao).toBe('BLOQUEADA');
    expect(por(l, 'fechar-turno')?.motivo).toMatch(/3 venda/);
  });

  it('sessão revogada bloqueia o envio das pendências', () => {
    const l = classificarOperacoes({ ...base, online: true, sessaoInvalida: true, vendasPendentes: 1 });
    expect(por(l, 'sessao')?.situacao).toBe('BLOQUEADA');
  });

  it('é determinística: a mesma entrada dá a mesma lista', () => {
    expect(classificarOperacoes(base)).toEqual(classificarOperacoes({ ...base }));
  });
});

describe('motivo da contingência', () => {
  it('permitida quando política, terminal e turno batem', () => {
    expect(motivoDaContingencia({ politica: politica(), turnoAberto: true, terminalDoTurno: 'pdv-1' })).toBeNull();
  });
  it('política guardada de outro terminal não vale para o turno atual', () => {
    expect(motivoDaContingencia({ politica: politica(), turnoAberto: true, terminalDoTurno: 'PDV-9' })).toMatch(/outro terminal/);
  });
});

describe('o que fica guardado no aparelho', () => {
  const escopo = { lojaId: 'l1', usuarioId: 'u1' };
  it('guarda política e turno por loja e usuário, sem vazar para outro', async () => {
    const arm = armazenamentoMemoria();
    await guardarPolitica(arm, escopo, politica(), new Date('2026-12-12T10:00:00Z'));
    await guardarTurno(arm, escopo, { id: 't1', terminal: 'PDV-1' } as TurnoCaixa);
    expect((await lerPoliticaGuardada(arm, escopo))?.situacao.versao).toBe(2);
    expect((await lerTurnoGuardado(arm, escopo))?.id).toBe('t1');
    expect(await lerTurnoGuardado(arm, { ...escopo, usuarioId: 'outro' })).toBeNull();
    expect(await lerPoliticaGuardada(arm, { lojaId: 'l2', usuarioId: 'u1' })).toBeNull();
    await esquecerTurno(arm, escopo);
    expect(await lerTurnoGuardado(arm, escopo)).toBeNull();
  });
});
