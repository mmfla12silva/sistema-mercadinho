import { CHAVE_ULTIMA_LOJA, COR_PRIMARIA_PADRAO, chaveTemaLocal, serializarTemaLocal } from '@mercadinho/contracts';
import { describe, expect, it, vi } from 'vitest';
import { armazenamentoMemoria } from './armazenamento';
import { carregarTema, guardarTema, lerTemaGuardado, temaDaUltimaLoja, type TemaCarregado } from './tema';

const resposta = (corpo: unknown, status = 200) => vi.fn(async () => new Response(JSON.stringify(corpo), { status })) as unknown as typeof fetch;
const coletar = () => {
  const vistos: TemaCarregado[] = [];
  return { vistos, aoAtualizar: (t: TemaCarregado) => vistos.push(t) };
};

describe('tema no Mobile', () => {
  it('pinta com a cópia do aparelho e depois com a versão salva na loja, guardando a última', async () => {
    const arm = armazenamentoMemoria();
    await guardarTema(arm, 'l1', { versao: 1, corPrimaria: '#7C2D12' });
    const { vistos, aoAtualizar } = coletar();
    await carregarTema({ arm, lojaId: 'l1', token: 't', baseUrl: '', fetchImpl: resposta({ versao: 2, corPrimaria: '#1D4ED8', personalizado: true, atualizadoEm: null }) }, aoAtualizar);
    expect(vistos).toEqual([
      { versao: 1, corPrimaria: '#7C2D12', origem: 'local' },
      { versao: 2, corPrimaria: '#1D4ED8', origem: 'api' },
    ]);
    expect(await lerTemaGuardado(arm, 'l1')).toMatchObject({ versao: 2, corPrimaria: '#1D4ED8' });
  });

  it('sem rede mantém a cópia; sem cópia usa o padrão', async () => {
    const falha = vi.fn(async () => {
      throw new TypeError('rede');
    }) as unknown as typeof fetch;
    const arm = armazenamentoMemoria();
    const a = coletar();
    await carregarTema({ arm, lojaId: 'l1', token: 't', baseUrl: '', fetchImpl: falha }, a.aoAtualizar);
    expect(a.vistos).toEqual([{ versao: 0, corPrimaria: COR_PRIMARIA_PADRAO, origem: 'padrao' }]);
    await guardarTema(arm, 'l1', { versao: 3, corPrimaria: '#1D4ED8' });
    const b = coletar();
    await carregarTema({ arm, lojaId: 'l1', token: 't', baseUrl: '', fetchImpl: falha }, b.aoAtualizar);
    expect(b.vistos).toEqual([{ versao: 3, corPrimaria: '#1D4ED8', origem: 'local' }]);
  });

  it('resposta com cor sem contraste não é aplicada nem guardada', async () => {
    const arm = armazenamentoMemoria();
    await guardarTema(arm, 'l1', { versao: 1, corPrimaria: '#1D4ED8' });
    const { vistos, aoAtualizar } = coletar();
    await carregarTema({ arm, lojaId: 'l1', token: 't', baseUrl: '', fetchImpl: resposta({ versao: 2, corPrimaria: '#FACC15', personalizado: true, atualizadoEm: null }) }, aoAtualizar);
    expect(vistos).toHaveLength(1);
    expect(await lerTemaGuardado(arm, 'l1')).toMatchObject({ versao: 1, corPrimaria: '#1D4ED8' });
  });

  it('cópia de outra loja ou corrompida é ignorada; a tela de entrada usa a última loja', async () => {
    const arm = armazenamentoMemoria({ [chaveTemaLocal('l1')]: serializarTemaLocal('l2', { versao: 1, corPrimaria: '#1D4ED8' }) });
    expect(await lerTemaGuardado(arm, 'l1')).toBeNull();
    expect(await temaDaUltimaLoja(arm)).toMatchObject({ origem: 'padrao' });
    await guardarTema(arm, 'l9', { versao: 4, corPrimaria: '#6D28D9' });
    expect(await arm.obter(CHAVE_ULTIMA_LOJA)).toBe('l9');
    expect(await temaDaUltimaLoja(arm)).toMatchObject({ corPrimaria: '#6D28D9', origem: 'local' });
  });

  it('o logout não apaga o tema da loja (chave sem usuário, fora da limpeza por escopo)', async () => {
    const { limparDadosLocais, limparEscoposAlheios } = await import('./privacidade');
    const arm = armazenamentoMemoria();
    await guardarTema(arm, 'l1', { versao: 1, corPrimaria: '#1D4ED8' });
    await limparDadosLocais(arm, { lojaId: 'l1', usuarioId: 'u1' });
    await limparEscoposAlheios(arm, { lojaId: 'l9', usuarioId: 'u9' });
    expect(await lerTemaGuardado(arm, 'l1')).not.toBeNull();
  });
});
