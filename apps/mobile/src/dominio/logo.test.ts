import { CHAVE_ULTIMA_LOJA, chaveLogoLocal, serializarLogoLocal } from '@mercadinho/contracts';
import { describe, expect, it, vi } from 'vitest';
import { armazenamentoMemoria } from './armazenamento';
import { carregarLogo, guardarLogo, lerLogoGuardado, logoDaUltimaLoja, urlLogoMobile, type LogoCarregado } from './logo';

const PNG = 'iVBORw0KGgo=';
const resposta = (corpo: unknown, status = 200) => vi.fn(async () => new Response(JSON.stringify(corpo), { status })) as unknown as typeof fetch;
const coletar = () => {
  const vistos: LogoCarregado[] = [];
  return { vistos, aoAtualizar: (l: LogoCarregado) => vistos.push(l) };
};

describe('logotipo no Mobile', () => {
  it('desenha só PNG; SVG e ausência de arquivo caem na marca padrão', () => {
    expect(urlLogoMobile({ tipo: 'image/png', dados: PNG })).toBe(`data:image/png;base64,${PNG}`);
    expect(urlLogoMobile({ tipo: 'image/svg+xml', dados: 'PHN2Zy8+' })).toBeNull();
    expect(urlLogoMobile({ tipo: null, dados: null })).toBeNull();
  });

  it('pinta com a cópia do aparelho e depois com a versão da loja, guardando a última', async () => {
    const arm = armazenamentoMemoria();
    await guardarLogo(arm, 'l1', { versao: 1, tipo: 'image/png', dados: PNG });
    const { vistos, aoAtualizar } = coletar();
    await carregarLogo({ arm, lojaId: 'l1', token: 't', baseUrl: '', fetchImpl: resposta({ versao: 2, tipo: 'image/png', dados: 'AAAA', personalizado: true, atualizadoEm: null }) }, aoAtualizar);
    expect(vistos).toEqual([
      { versao: 1, url: `data:image/png;base64,${PNG}`, origem: 'local' },
      { versao: 2, url: 'data:image/png;base64,AAAA', origem: 'api' },
    ]);
    expect(await lerLogoGuardado(arm, 'l1')).toMatchObject({ versao: 2 });
  });

  it('sem rede mantém a cópia; sem cópia usa a marca padrão', async () => {
    const falha = vi.fn(async () => { throw new TypeError('rede'); }) as unknown as typeof fetch;
    const arm = armazenamentoMemoria();
    const a = coletar();
    await carregarLogo({ arm, lojaId: 'l1', token: 't', baseUrl: '', fetchImpl: falha }, a.aoAtualizar);
    expect(a.vistos).toEqual([{ versao: 0, url: null, origem: 'padrao' }]);
    await guardarLogo(arm, 'l1', { versao: 3, tipo: 'image/png', dados: PNG });
    const b = coletar();
    await carregarLogo({ arm, lojaId: 'l1', token: 't', baseUrl: '', fetchImpl: falha }, b.aoAtualizar);
    expect(b.vistos).toEqual([{ versao: 3, url: `data:image/png;base64,${PNG}`, origem: 'local' }]);
  });

  it('resposta inválida ou HTTP de erro não troca a cópia boa', async () => {
    const arm = armazenamentoMemoria();
    await guardarLogo(arm, 'l1', { versao: 1, tipo: 'image/png', dados: PNG });
    for (const f of [resposta({ versao: 9, tipo: 'text/html', dados: '<script>', personalizado: true, atualizadoEm: null }), resposta({ codigo: 'X', mensagem: 'x' }, 500)]) {
      const { vistos, aoAtualizar } = coletar();
      await carregarLogo({ arm, lojaId: 'l1', token: 't', baseUrl: '', fetchImpl: f }, aoAtualizar);
      expect(vistos).toHaveLength(1);
    }
    expect(await lerLogoGuardado(arm, 'l1')).toMatchObject({ versao: 1 });
  });

  it('loja que voltou à marca padrão guarda "sem arquivo" e vale offline', async () => {
    const arm = armazenamentoMemoria();
    await carregarLogo({ arm, lojaId: 'l1', token: 't', baseUrl: '', fetchImpl: resposta({ versao: 4, tipo: null, dados: null, personalizado: false, atualizadoEm: null }) }, () => undefined);
    expect(await lerLogoGuardado(arm, 'l1')).toEqual({ versao: 4, url: null, origem: 'local' });
  });

  it('a tela de entrada usa o logotipo da última loja do aparelho', async () => {
    const arm = armazenamentoMemoria({ [CHAVE_ULTIMA_LOJA]: 'l1', [chaveLogoLocal('l1')]: serializarLogoLocal('l1', { versao: 1, tipo: 'image/png', dados: PNG }) });
    expect((await logoDaUltimaLoja(arm)).url).toBe(`data:image/png;base64,${PNG}`);
    expect(await logoDaUltimaLoja(armazenamentoMemoria())).toEqual({ versao: 0, url: null, origem: 'padrao' });
  });
});
