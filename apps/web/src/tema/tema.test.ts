import { CHAVE_ULTIMA_LOJA, COR_PRIMARIA_PADRAO, chaveTemaLocal } from '@mercadinho/contracts';
import { afterEach, describe, expect, it } from 'vitest';
import { armazenamentoMemoria } from '../offline/armazenamento';
import { aplicarCorPrimaria, guardarTema, lerTemaDaUltimaLoja, lerTemaGuardado } from './tema';

afterEach(() => document.documentElement.removeAttribute('style'));
const raiz = () => document.documentElement.style;

describe('aplicarCorPrimaria', () => {
  it('troca a família de variáveis do tema, não as cores semânticas', () => {
    aplicarCorPrimaria('#1D4ED8');
    expect(raiz().getPropertyValue('--cor-primaria')).toBe('#1D4ED8');
    expect(raiz().getPropertyValue('--cor-selecionado')).not.toBe('');
    expect(raiz().getPropertyValue('--cor-foco')).toBe('#1D4ED8');
    expect(raiz().getPropertyValue('--sem-erro')).toBe('');
  });

  it('cor sem contraste não é aplicada: volta ao padrão', () => {
    expect(aplicarCorPrimaria('#FACC15')).toBe(COR_PRIMARIA_PADRAO);
    expect(raiz().getPropertyValue('--cor-primaria')).toBe(COR_PRIMARIA_PADRAO);
  });
});

describe('cópia local do tema', () => {
  it('guarda a última versão válida por loja e a devolve sem rede', async () => {
    const arm = armazenamentoMemoria();
    await guardarTema(arm, 'l1', { versao: 4, corPrimaria: '#1D4ED8' });
    expect(await lerTemaGuardado(arm, 'l1')).toEqual({ versao: 4, corPrimaria: '#1D4ED8' });
    expect(await lerTemaGuardado(arm, 'l2')).toBeNull(); // outra loja: sem cópia, volta ao padrão
    expect(await lerTemaDaUltimaLoja(arm)).toBe('#1D4ED8');
  });

  it('resposta inválida não substitui a última versão válida', async () => {
    const arm = armazenamentoMemoria();
    await guardarTema(arm, 'l1', { versao: 1, corPrimaria: '#1D4ED8' });
    await guardarTema(arm, 'l1', { versao: 2, corPrimaria: '#FACC15' });
    expect(await lerTemaGuardado(arm, 'l1')).toEqual({ versao: 1, corPrimaria: '#1D4ED8' });
  });

  it('cópia corrompida ou sem loja anterior cai no padrão', async () => {
    const arm = armazenamentoMemoria({ [chaveTemaLocal('l1')]: '{quebrado', [CHAVE_ULTIMA_LOJA]: 'l1' });
    expect(await lerTemaGuardado(arm, 'l1')).toBeNull();
    expect(await lerTemaDaUltimaLoja(arm)).toBe(COR_PRIMARIA_PADRAO);
    expect(await lerTemaDaUltimaLoja(armazenamentoMemoria())).toBe(COR_PRIMARIA_PADRAO);
  });

  it('a limpeza por usuário não apaga o tema da loja (a chave não tem escopo de usuário)', async () => {
    const { limparDadosLocais, limparEscoposAlheios } = await import('../offline/privacidade');
    const arm = armazenamentoMemoria();
    await guardarTema(arm, 'l1', { versao: 1, corPrimaria: '#1D4ED8' });
    await limparDadosLocais(arm, { lojaId: 'l1', usuarioId: 'u1' });
    await limparEscoposAlheios(arm, { lojaId: 'l9', usuarioId: 'u9' });
    expect(await lerTemaGuardado(arm, 'l1')).not.toBeNull();
  });
});
