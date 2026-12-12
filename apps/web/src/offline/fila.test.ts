import { ErroApi } from '@mercadinho/contracts';
import { describe, expect, it, vi } from 'vitest';
import { armazenamentoMemoria } from './armazenamento';
import { FilaOperacoes, type NovaOperacao, type OperacaoFila } from './fila';

const escopo = { lojaId: 'loja-1', usuarioId: 'u-1' };
const contagem = (chave: string): NovaOperacao => ({
  descricao: `Contagem ${chave}`,
  dados: { chaveOperacao: chave, tipo: 'CONTAGEM', produtoId: 'p1', quantidade: 3, motivo: 'Contagem de teste' },
});

describe('fila de contagens offline', () => {
  it('sobrevive à recarga, volta "enviando" para pendente e reenvia com a mesma chave', async () => {
    const arm = armazenamentoMemoria();
    const fila = new FilaOperacoes(arm, escopo);
    await fila.enfileirar(contagem('k1'));

    const aposRecarga = new FilaOperacoes(arm, escopo);
    await aposRecarga.carregar();
    expect(aposRecarga.listar().map((o) => [o.chaveOperacao, o.estado])).toEqual([['k1', 'PENDENTE']]);

    const enviar = vi.fn(async (op: OperacaoFila) => `ok ${op.chaveOperacao}`);
    const r = await aposRecarga.sincronizar(enviar);
    expect(r).toEqual({ enviadas: 1, falhas: 0 });
    expect(enviar.mock.calls[0]?.[0].dados.chaveOperacao).toBe('k1');
    expect(aposRecarga.ultimaSincronizacao).toBeTruthy();
  });

  it('queda de rede no meio do envio mantém pendente e não perde nem duplica', async () => {
    const fila = new FilaOperacoes(armazenamentoMemoria(), escopo);
    await fila.enfileirar(contagem('k1'));
    await fila.enfileirar(contagem('k2'));
    const r1 = await fila.sincronizar(async () => {
      throw new TypeError('Failed to fetch');
    });
    expect(r1.interrompidaPor).toBe('rede');
    expect(fila.resumo()).toMatchObject({ pendentes: 2, comProblema: 0 });

    const enviadas: string[] = [];
    await fila.sincronizar(async (op) => {
      enviadas.push(op.chaveOperacao);
      return 'ok';
    });
    expect(enviadas).toEqual(['k1', 'k2']);
    expect(fila.resumo()).toMatchObject({ pendentes: 0, enviadas: 2 });
  });

  it('não envia a mesma chave duas vezes na fila nem em sincronizações simultâneas', async () => {
    const fila = new FilaOperacoes(armazenamentoMemoria(), escopo);
    await fila.enfileirar(contagem('k1'));
    await expect(fila.enfileirar(contagem('k1'))).rejects.toThrow(/já está na fila/);
    const enviar = vi.fn(async () => {
      await new Promise((r) => setTimeout(r, 5));
      return 'ok';
    });
    await Promise.all([fila.sincronizar(enviar), fila.sincronizar(enviar)]);
    expect(enviar).toHaveBeenCalledTimes(1);
  });

  it('mostra rejeição, conflito e falta de permissão sem sobrescrever; só descarta por decisão do usuário', async () => {
    const fila = new FilaOperacoes(armazenamentoMemoria(), escopo);
    for (const k of ['rej', 'conf', 'perm']) await fila.enfileirar(contagem(k));
    const r = await fila.sincronizar(async (op) => {
      if (op.chaveOperacao === 'rej') throw new ErroApi(422, 'QUANTIDADE_INVALIDA', 'Quantidade inválida');
      if (op.chaveOperacao === 'conf') throw new ErroApi(409, 'CHAVE_OPERACAO_REUTILIZADA', 'Chave usada com outro conteúdo');
      throw new ErroApi(403, 'ACESSO_NEGADO', 'Sem permissão');
    });
    expect(r.falhas).toBe(3);
    expect(Object.fromEntries(fila.listar().map((o) => [o.chaveOperacao, [o.estado, o.erro]]))).toEqual({
      rej: ['REJEITADA', 'Quantidade inválida'],
      conf: ['CONFLITO', 'Chave usada com outro conteúdo'],
      perm: ['SEM_PERMISSAO', 'Sem permissão'],
    });
    // Falhas não voltam sozinhas à fila: uma nova sincronização não reenvia.
    const enviar = vi.fn(async () => 'ok');
    await fila.sincronizar(enviar);
    expect(enviar).not.toHaveBeenCalled();

    await fila.reenfileirar('perm');
    expect(fila.listar().find((o) => o.chaveOperacao === 'perm')?.estado).toBe('PENDENTE');
    await fila.reenfileirar('conf'); // conflito exige decisão: não reenfileira
    expect(fila.listar().find((o) => o.chaveOperacao === 'conf')?.estado).toBe('CONFLITO');
    await fila.descartar('conf');
    expect(fila.listar().map((o) => o.chaveOperacao)).toEqual(['rej', 'perm']);
  });

  it('sessão revogada (401) interrompe o envio e mantém a operação pendente', async () => {
    const fila = new FilaOperacoes(armazenamentoMemoria(), escopo);
    await fila.enfileirar(contagem('k1'));
    const r = await fila.sincronizar(async () => {
      throw new ErroApi(401, 'NAO_AUTENTICADO', 'Sessão inválida');
    });
    expect(r.interrompidaPor).toBe('sessao');
    expect(fila.listar()[0]?.estado).toBe('PENDENTE');
  });

  it('isola a fila por usuário e por loja', async () => {
    const arm = armazenamentoMemoria();
    await new FilaOperacoes(arm, escopo).enfileirar(contagem('k1'));
    for (const outro of [{ lojaId: 'loja-2', usuarioId: 'u-1' }, { lojaId: 'loja-1', usuarioId: 'u-2' }]) {
      const fila = new FilaOperacoes(arm, outro);
      await fila.carregar();
      expect(fila.listar()).toEqual([]);
    }
  });

  it('avisa os ouvintes a cada mudança', async () => {
    const fila = new FilaOperacoes(armazenamentoMemoria(), escopo);
    const ouvinte = vi.fn();
    fila.assinar(ouvinte);
    await fila.enfileirar(contagem('k1'));
    expect(ouvinte).toHaveBeenCalled();
  });
});
