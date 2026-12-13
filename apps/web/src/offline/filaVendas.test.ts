import { ErroApi, type DocumentoFiscal, type NovaVenda, type VendaRegistrada } from '@mercadinho/contracts';
import { describe, expect, it, vi } from 'vitest';
import { armazenamentoMemoria } from './armazenamento';
import { FilaVendas, classeDoErro, type ApiEnvioVendas, type NovaVendaGuardada } from './filaVendas';

const escopo = { lojaId: 'loja-1', usuarioId: 'u-1' };

function nova(chave: string, extra: { referencia?: string; quando?: string; turnoId?: string } = {}): NovaVendaGuardada {
  const venda: NovaVenda = {
    chaveOperacao: chave,
    turnoId: extra.turnoId ?? 't1',
    itens: [{ produtoId: 'p1', quantidade: 1, precoEsperado: 10 }],
    pagamentos: [extra.referencia ? { meio: 'PIX', valor: 10, referenciaExterna: extra.referencia } : { meio: 'DINHEIRO', valor: 10 }],
    contingencia: { realizadaEm: extra.quando ?? '2026-12-12T10:00:00.000Z' },
  };
  return { venda, terminal: 'PDV-1', totalCentavos: 1000, resumo: '1 linha(s)', meios: [extra.referencia ? 'PIX' : 'DINHEIRO'], versaoPolitica: 2 };
}

const registrada = (id: string, numero = 1): VendaRegistrada =>
  ({ id, numero, turnoId: 't1', total: 10, troco: 0, totalPago: 10, criadoEm: '2026-12-12T10:05:00Z', origem: 'CONTINGENCIA', realizadaEm: '2026-12-12T10:00:00Z' }) as VendaRegistrada;

function api(sobrescrever: Partial<ApiEnvioVendas> = {}): ApiEnvioVendas & { finalizar: ReturnType<typeof vi.fn>; localizarPorReferencia: ReturnType<typeof vi.fn> } {
  return {
    finalizar: vi.fn(async (v: NovaVenda) => registrada(`v-${v.chaveOperacao}`)),
    localizarPorReferencia: vi.fn(async () => null),
    ...sobrescrever,
  } as never;
}

describe('fila de vendas de contingência (PDV-04)', () => {
  it('sobrevive ao reinício, volta "enviando" para pendente e reenvia com a mesma chave, sem duplicar', async () => {
    const arm = armazenamentoMemoria();
    const fila = new FilaVendas(arm, escopo);
    await fila.carregar();
    await fila.enfileirar(nova('k1'));
    // simula o aparelho reiniciando no meio do envio: o estado gravado era ENVIANDO
    const chave = Array.from(arm.dados.keys()).find((k) => k.endsWith(':fila-vendas'))!;
    const salvo = JSON.parse(arm.dados.get(chave)!);
    salvo.vendas[0].estado = 'ENVIANDO';
    arm.dados.set(chave, JSON.stringify(salvo));

    const depois = new FilaVendas(arm, escopo);
    await depois.carregar();
    expect(depois.listar().map((v) => [v.chaveOperacao, v.estado])).toEqual([['k1', 'PENDENTE']]);
    const a = api();
    expect(await depois.sincronizar(a)).toEqual({ enviadas: 1, falhas: 0 });
    expect(a.finalizar).toHaveBeenCalledTimes(1);
    expect(a.finalizar.mock.calls[0]![0].chaveOperacao).toBe('k1');
    expect(a.finalizar.mock.calls[0]![0].contingencia?.realizadaEm).toBe('2026-12-12T10:00:00.000Z');
    // nova sincronização não reenvia o que já foi enviado
    await depois.sincronizar(a);
    expect(a.finalizar).toHaveBeenCalledTimes(1);
    expect(depois.listar()[0]).toMatchObject({ estado: 'ENVIADA', registrada: { numero: 1 } });
  });

  it('numera localmente, recusa a mesma chave duas vezes e exige o horário da contingência', async () => {
    const fila = new FilaVendas(armazenamentoMemoria(), escopo);
    const a = await fila.enfileirar(nova('k1'));
    const b = await fila.enfileirar(nova('k2'));
    expect([a.numeroLocal, b.numeroLocal]).toEqual([1, 2]);
    await expect(fila.enfileirar(nova('k1'))).rejects.toThrow(/já está guardada/);
    const semHorario = nova('k3');
    delete semHorario.venda.contingencia;
    await expect(fila.enfileirar(semHorario)).rejects.toThrow(/horário/);
  });

  it('envia na ordem em que as vendas foram concluídas', async () => {
    const fila = new FilaVendas(armazenamentoMemoria(), escopo);
    await fila.enfileirar(nova('tarde', { quando: '2026-12-12T11:00:00.000Z' }));
    await fila.enfileirar(nova('cedo', { quando: '2026-12-12T09:00:00.000Z' }));
    const a = api();
    await fila.sincronizar(a);
    expect(a.finalizar.mock.calls.map((c) => c[0].chaveOperacao)).toEqual(['cedo', 'tarde']);
  });

  it('queda de rede no envio mantém pendente, para no primeiro erro e depois envia cada uma uma única vez', async () => {
    const fila = new FilaVendas(armazenamentoMemoria(), escopo);
    await fila.enfileirar(nova('k1'));
    await fila.enfileirar(nova('k2', { quando: '2026-12-12T10:01:00.000Z' }));
    const cai = api({ finalizar: vi.fn(async () => { throw new TypeError('Failed to fetch'); }) as never });
    expect((await fila.sincronizar(cai)).interrompidaPor).toBe('rede');
    expect(cai.finalizar).toHaveBeenCalledTimes(1);
    expect(fila.resumo()).toMatchObject({ pendentes: 2, comProblema: 0, valorPendente: 2000 });

    const volta = api();
    await fila.sincronizar(volta);
    expect(volta.finalizar.mock.calls.map((c) => c[0].chaveOperacao)).toEqual(['k1', 'k2']);
    expect(fila.resumo()).toMatchObject({ pendentes: 0, enviadas: 2 });
  });

  it('sincronizações simultâneas não enviam duas vezes', async () => {
    const fila = new FilaVendas(armazenamentoMemoria(), escopo);
    await fila.enfileirar(nova('k1'));
    const a = api();
    await Promise.all([fila.sincronizar(a), fila.sincronizar(a)]);
    expect(a.finalizar).toHaveBeenCalledTimes(1);
  });

  it('sessão revogada (401) interrompe o envio e mantém a venda pendente', async () => {
    const fila = new FilaVendas(armazenamentoMemoria(), escopo);
    await fila.enfileirar(nova('k1'));
    const a = api({ finalizar: vi.fn(async () => { throw new ErroApi(401, 'NAO_AUTENTICADO', 'x'); }) as never });
    expect((await fila.sincronizar(a)).interrompidaPor).toBe('sessao');
    expect(fila.listar()[0]?.estado).toBe('PENDENTE');
  });

  it('conflito de estoque fica na fila com a orientação, sem perder a venda, e pode tentar de novo com a mesma chave', async () => {
    const fila = new FilaVendas(armazenamentoMemoria(), escopo);
    await fila.enfileirar(nova('k1'));
    const recusa = api({ finalizar: vi.fn(async () => { throw new ErroApi(409, 'ESTOQUE_INSUFICIENTE', 'Estoque insuficiente de ARROZ5.'); }) as never });
    expect(await fila.sincronizar(recusa)).toMatchObject({ enviadas: 0, falhas: 1 });
    expect(fila.listar()[0]).toMatchObject({ estado: 'CONFLITO', classe: 'ESTOQUE', codigoErro: 'ESTOQUE_INSUFICIENTE' });
    expect(fila.resumo()).toMatchObject({ pendentes: 0, comProblema: 1, valorComProblema: 1000 });
    // não reenvia sozinho
    await fila.sincronizar(recusa);
    expect(recusa.finalizar).toHaveBeenCalledTimes(1);

    await fila.tentarDeNovo('k1');
    const ok = api();
    await fila.sincronizar(ok);
    expect(ok.finalizar.mock.calls[0]![0].chaveOperacao).toBe('k1');
    expect(fila.listar()[0]?.estado).toBe('ENVIADA');
  });

  it('política recusada vira REJEITADA e referência já registrada vira pagamento incerto', async () => {
    const fila = new FilaVendas(armazenamentoMemoria(), escopo);
    await fila.enfileirar(nova('k1'));
    await fila.enfileirar(nova('k2', { referencia: 'TX-9', quando: '2026-12-12T10:01:00.000Z' }));
    const a = api({
      finalizar: vi.fn(async (v: NovaVenda) => {
        if (v.chaveOperacao === 'k1') throw new ErroApi(409, 'CONTINGENCIA_NAO_PERMITIDA', 'A loja não permite.');
        throw new ErroApi(409, 'REFERENCIA_PAGAMENTO_JA_REGISTRADA', 'A transação TX-9 já pertence à venda 4.');
      }) as never,
    });
    await fila.sincronizar(a);
    expect(fila.listar().map((v) => [v.chaveOperacao, v.estado, v.classe])).toEqual([
      ['k1', 'REJEITADA', 'POLITICA'],
      ['k2', 'PAGAMENTO_INCERTO', 'PAGAMENTO'],
    ]);
  });

  it('após tentativa sem resposta, Pix é localizado pela referência antes de reenviar e não cria segunda venda', async () => {
    const fila = new FilaVendas(armazenamentoMemoria(), escopo);
    await fila.enfileirar(nova('k1', { referencia: 'TX-1' }));
    // 1ª tentativa: o servidor registrou, mas a resposta se perdeu
    await fila.sincronizar(api({ finalizar: vi.fn(async () => { throw new TypeError('Failed to fetch'); }) as never }));
    const a = api({ localizarPorReferencia: vi.fn(async () => registrada('v-ja-existe', 7)) as never });
    await fila.sincronizar(a);
    expect(a.localizarPorReferencia).toHaveBeenCalledWith('TX-1');
    expect(a.finalizar).not.toHaveBeenCalled();
    expect(fila.listar()[0]).toMatchObject({ estado: 'ENVIADA', registrada: { id: 'v-ja-existe', numero: 7 } });
  });

  it('referência que pertence a outra venda não é tomada como a nossa', async () => {
    const fila = new FilaVendas(armazenamentoMemoria(), escopo);
    await fila.enfileirar(nova('k1', { referencia: 'TX-1' }));
    await fila.sincronizar(api({ finalizar: vi.fn(async () => { throw new TypeError('Failed to fetch'); }) as never }));
    const outra = { ...registrada('v-outra'), total: 55, turnoId: 't1' };
    const a = api({
      localizarPorReferencia: vi.fn(async () => outra) as never,
      finalizar: vi.fn(async () => { throw new ErroApi(409, 'REFERENCIA_PAGAMENTO_JA_REGISTRADA', 'pertence a outra venda'); }) as never,
    });
    await fila.sincronizar(a);
    expect(fila.listar()[0]?.estado).toBe('PAGAMENTO_INCERTO');
  });

  it('descartar exige motivo, só vale para o que a API recusou e mantém o valor no histórico', async () => {
    const fila = new FilaVendas(armazenamentoMemoria(), escopo);
    await fila.enfileirar(nova('k1'));
    await fila.descartar('k1', 'sem motivo válido');
    expect(fila.listar()[0]?.estado).toBe('PENDENTE'); // pendente não se descarta
    await fila.sincronizar(api({ finalizar: vi.fn(async () => { throw new ErroApi(409, 'TURNO_FECHADO', 'O turno está fechado.'); }) as never }));
    await expect(fila.descartar('k1', 'ok')).rejects.toThrow(/motivo/);
    await fila.descartar('k1', 'Cliente devolveu na hora e o gerente cobriu a diferença');
    expect(fila.listar()[0]).toMatchObject({ estado: 'DESCARTADA', motivoDescarte: expect.stringContaining('gerente') });
    expect(fila.resumo()).toMatchObject({ descartadas: 1, valorDescartado: 1000, comProblema: 0 });
  });

  it('rejeição fiscal após o envio não desfaz a venda e pode ser reemitida', async () => {
    const fila = new FilaVendas(armazenamentoMemoria(), escopo);
    await fila.enfileirar(nova('k1'));
    const emitirFiscal = vi
      .fn()
      .mockResolvedValueOnce({ situacao: 'REJEITADO', motivo: 'NCM inválido' } as DocumentoFiscal)
      .mockResolvedValueOnce({ situacao: 'AUTORIZADO', motivo: null } as DocumentoFiscal);
    const a = api({ emitirFiscal: emitirFiscal as never });
    await fila.sincronizar(a);
    expect(fila.listar()[0]).toMatchObject({ estado: 'ENVIADA', fiscal: { situacao: 'REJEITADO', motivo: 'NCM inválido' } });
    expect(fila.resumo().fiscalComProblema).toBe(1);
    await fila.reemitirFiscal('k1', a);
    expect(fila.listar()[0]?.fiscal?.situacao).toBe('AUTORIZADO');
    expect(fila.resumo().fiscalComProblema).toBe(0);
    await fila.reemitirFiscal('k1', a); // autorizado: não emite de novo
    expect(emitirFiscal).toHaveBeenCalledTimes(2);
  });

  it('fiscal não configurado e retorno incerto são sinalizados sem tratar como erro da venda', async () => {
    const fila = new FilaVendas(armazenamentoMemoria(), escopo);
    await fila.enfileirar(nova('k1'));
    await fila.enfileirar(nova('k2', { quando: '2026-12-12T10:01:00.000Z' }));
    const emitirFiscal = vi.fn(async (id: string) => {
      if (id === 'v-k1') throw new ErroApi(409, 'FISCAL_NAO_CONFIGURADO', 'não configurado');
      throw new ErroApi(409, 'RETORNO_INCERTO', 'Sem resposta do emissor.');
    });
    await fila.sincronizar(api({ emitirFiscal: emitirFiscal as never }));
    expect(fila.listar().map((v) => [v.estado, v.fiscal?.situacao])).toEqual([
      ['ENVIADA', 'NAO_CONFIGURADO'],
      ['ENVIADA', 'INCERTO'],
    ]);
  });

  it('vendas do turno ainda impedem o fechamento até serem enviadas ou descartadas com motivo', async () => {
    const fila = new FilaVendas(armazenamentoMemoria(), escopo);
    await fila.enfileirar(nova('k1'));
    await fila.enfileirar(nova('k2', { turnoId: 't2' }));
    expect(fila.doTurno('t1').map((v) => v.chaveOperacao)).toEqual(['k1']);
    await fila.sincronizar(api());
    expect(fila.doTurno('t1')).toEqual([]);
  });

  it('cada operador e loja têm a sua fila, sem misturar', async () => {
    const arm = armazenamentoMemoria();
    const a = new FilaVendas(arm, escopo);
    await a.enfileirar(nova('k1'));
    const outro = new FilaVendas(arm, { lojaId: 'loja-1', usuarioId: 'u-2' });
    await outro.carregar();
    expect(outro.listar()).toEqual([]);
    const outraLoja = new FilaVendas(arm, { lojaId: 'loja-2', usuarioId: 'u-1' });
    await outraLoja.carregar();
    expect(outraLoja.listar()).toEqual([]);
  });
});

describe('classe do erro', () => {
  it('agrupa os códigos da API pelo tratamento que pedem', () => {
    expect(classeDoErro('ITEM_VENCIDO')).toBe('ESTOQUE');
    expect(classeDoErro('PRECO_ALTERADO')).toBe('PRECO');
    expect(classeDoErro('PROMOCAO_ALTERADA')).toBe('PRECO');
    expect(classeDoErro('TURNO_FECHADO')).toBe('TURNO');
    expect(classeDoErro('CONTINGENCIA_MEIO_NAO_PERMITIDO')).toBe('POLITICA');
    expect(classeDoErro('QUALQUER')).toBe('OUTRO');
  });
});
