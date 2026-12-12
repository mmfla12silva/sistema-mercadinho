import { ErroApi, type Produto } from '@mercadinho/contracts';
import { describe, expect, it, vi } from 'vitest';
import { armazenamentoMemoria, chaveEscopo } from './armazenamento';
import { FilaOperacoes, type OperacaoFila } from './fila';
import { enviadorEstoque, novaContagem, novoRecebimento } from './operacoes';

const escopo = { lojaId: 'loja-1', usuarioId: 'user-1' };
const leite: Produto = {
  id: 'p1', sku: 'LEITE', descricao: 'Leite integral 1L', unidade: 'UN', preco: 5.5, ativo: true,
  codigos: [{ id: 'c1', codigo: '7891000100103' }],
};
const ajuste = (chave: string, quantidade = 7) => novaContagem(chave, leite, quantidade, '');

describe('FilaOperacoes', () => {
  it('contagem offline sobrevive à reinicialização e é enviada ao reconectar sem duplicar', async () => {
    const arm = armazenamentoMemoria();
    const fila = new FilaOperacoes(arm, escopo);
    await fila.carregar();
    await fila.enfileirar(ajuste('chave-1'));

    // sem rede: continua pendente e visível
    const semRede = vi.fn().mockRejectedValue(new TypeError('Network request failed'));
    expect((await fila.sincronizar(semRede)).interrompidaPor).toBe('rede');
    expect(fila.resumo().pendentes).toBe(1);

    // "reinicia o app": nova instância sobre o mesmo armazenamento
    const reiniciada = new FilaOperacoes(arm, escopo);
    await reiniciada.carregar();
    expect(reiniciada.listar()).toHaveLength(1);
    expect(reiniciada.listar()[0]?.dados.chaveOperacao).toBe('chave-1');

    const api = {
      registrarAjuste: vi.fn().mockResolvedValue({ status: 'PENDENTE', variacao: -3, saldoSistema: 10 }),
      receber: vi.fn(),
    };
    const r = await reiniciada.sincronizar(enviadorEstoque(api));
    expect(r).toEqual({ enviadas: 1, falhas: 0 });
    expect(api.registrarAjuste).toHaveBeenCalledWith(expect.objectContaining({ chaveOperacao: 'chave-1', quantidade: 7 }));
    expect(reiniciada.listar()[0]?.estado).toBe('ENVIADA');
    expect(reiniciada.listar()[0]?.retorno).toContain('aguardando aprovação');
    expect(reiniciada.ultimaSincronizacaoEm).toBeDefined();

    // nova sincronização não reenvia o que já foi aceito
    await reiniciada.sincronizar(enviadorEstoque(api));
    expect(api.registrarAjuste).toHaveBeenCalledTimes(1);
  });

  it('operação interrompida durante o envio volta a pendente e reusa a mesma chave', async () => {
    const arm = armazenamentoMemoria();
    const fila = new FilaOperacoes(arm, escopo);
    await fila.carregar();
    await fila.enfileirar(ajuste('chave-2'));
    const envios: string[] = [];
    // app "morre" no meio do envio: a promessa nunca resolve, mas o estado ENVIANDO já foi gravado
    void fila.sincronizar((op) => {
      envios.push(op.chaveOperacao);
      return new Promise<string>(() => {});
    });
    await new Promise((r) => setTimeout(r, 0));

    const nova = new FilaOperacoes(arm, escopo);
    await nova.carregar();
    expect(nova.listar()[0]?.estado).toBe('PENDENTE');
    await nova.sincronizar(async (op) => {
      envios.push(op.chaveOperacao);
      return 'ok';
    });
    expect(envios).toEqual(['chave-2', 'chave-2']);
  });

  it('não conclui nem apaga dados em erro: rejeição, conflito e falta de permissão ficam visíveis', async () => {
    const fila = new FilaOperacoes(armazenamentoMemoria(), escopo);
    await fila.carregar();
    await fila.enfileirar(ajuste('a'));
    await fila.enfileirar(ajuste('b'));
    await fila.enfileirar(ajuste('c'));
    const erros: Record<string, ErroApi> = {
      a: new ErroApi(403, 'ACESSO_NEGADO', 'Sem permissão'),
      b: new ErroApi(409, 'CHAVE_OPERACAO_REUTILIZADA', 'Chave usada com outro conteúdo'),
      c: new ErroApi(422, 'QUANTIDADE_INVALIDA', 'Quantidade inválida'),
    };
    const r = await fila.sincronizar(async (op: OperacaoFila) => {
      throw erros[op.chaveOperacao];
    });
    expect(r.falhas).toBe(3);
    const estados = Object.fromEntries(fila.listar().map((o) => [o.chaveOperacao, o.estado]));
    expect(estados).toEqual({ a: 'SEM_PERMISSAO', b: 'CONFLITO', c: 'REJEITADA' });
    expect(fila.listar().find((o) => o.chaveOperacao === 'a')?.erro).toBe('Sem permissão');
    expect(fila.resumo().comProblema).toBe(3);

    // permissão concedida: reenfileira mantendo a chave; conflito só pode ser descartado pelo usuário
    await fila.reenfileirar('a');
    await fila.reenfileirar('b');
    expect(fila.listar().find((o) => o.chaveOperacao === 'a')?.estado).toBe('PENDENTE');
    expect(fila.listar().find((o) => o.chaveOperacao === 'b')?.estado).toBe('CONFLITO');
    await fila.descartar('b');
    expect(fila.listar().map((o) => o.chaveOperacao)).toEqual(['a', 'c']);
  });

  it('sessão expirada (401) interrompe o envio e preserva as pendências', async () => {
    const fila = new FilaOperacoes(armazenamentoMemoria(), escopo);
    await fila.carregar();
    await fila.enfileirar(ajuste('x'));
    await fila.enfileirar(ajuste('y'));
    const enviar = vi.fn().mockRejectedValue(new ErroApi(401, 'NAO_AUTENTICADO', 'Sessão expirada'));
    const r = await fila.sincronizar(enviar);
    expect(r.interrompidaPor).toBe('sessao');
    expect(enviar).toHaveBeenCalledTimes(1);
    expect(fila.resumo().pendentes).toBe(2);
  });

  it('segrega a fila por usuário e por loja', async () => {
    const arm = armazenamentoMemoria();
    const a = new FilaOperacoes(arm, escopo);
    await a.carregar();
    await a.enfileirar(ajuste('so-do-user-1'));
    for (const outro of [{ lojaId: 'loja-1', usuarioId: 'user-2' }, { lojaId: 'loja-2', usuarioId: 'user-1' }]) {
      const f = new FilaOperacoes(arm, outro);
      await f.carregar();
      expect(f.listar()).toHaveLength(0);
    }
    expect(chaveEscopo(escopo, 'fila')).not.toBe(chaveEscopo({ ...escopo, usuarioId: 'user-2' }, 'fila'));
  });

  it('rejeita chave repetida e envia recebimento com a chave original', async () => {
    const fila = new FilaOperacoes(armazenamentoMemoria(), escopo);
    await fila.carregar();
    await fila.enfileirar(novoRecebimento('r1', leite, 12, 3.2, ' NF 123 '));
    await expect(fila.enfileirar(novoRecebimento('r1', leite, 1, 1))).rejects.toThrow('já está na fila');
    const api = { registrarAjuste: vi.fn(), receber: vi.fn().mockResolvedValue({ documentoRef: 'NF 123' }) };
    await fila.sincronizar(enviadorEstoque(api));
    expect(api.receber).toHaveBeenCalledWith({
      chaveOperacao: 'r1', documentoRef: 'NF 123', itens: [{ produtoId: 'p1', quantidade: 12, custoUnitario: 3.2 }],
    });
  });

  it('execuções simultâneas de sincronização não enviam duas vezes', async () => {
    const fila = new FilaOperacoes(armazenamentoMemoria(), escopo);
    await fila.carregar();
    await fila.enfileirar(ajuste('z'));
    const enviar = vi.fn().mockResolvedValue('ok');
    await Promise.all([fila.sincronizar(enviar), fila.sincronizar(enviar)]);
    expect(enviar).toHaveBeenCalledTimes(1);
  });
});
