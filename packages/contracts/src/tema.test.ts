import { describe, expect, it, vi } from 'vitest';
import {
  avaliarCorPrimaria,
  chaveTemaLocal,
  clienteTema,
  COR_ESCURA,
  COR_FUNDO_CLARO,
  COR_PRIMARIA_PADRAO,
  ESTADOS_SEMANTICOS,
  interpretarTemaLocal,
  normalizarCor,
  paletaDoTema,
  razaoContraste,
  serializarTemaLocal,
  variaveisCss,
} from './index';

describe('contraste', () => {
  it('segue a fórmula da WCAG: preto sobre branco é 21:1', () => {
    expect(razaoContraste('#000000', '#FFFFFF')).toBeCloseTo(21, 1);
    expect(razaoContraste('#FFFFFF', '#FFFFFF')).toBeCloseTo(1, 5);
  });

  it('as três cores iniciais atendem ao mínimo onde são usadas', () => {
    expect(razaoContraste(COR_PRIMARIA_PADRAO, '#FFFFFF')).toBeGreaterThanOrEqual(4.5);
    expect(razaoContraste(COR_PRIMARIA_PADRAO, COR_FUNDO_CLARO)).toBeGreaterThanOrEqual(4.5);
    expect(razaoContraste(COR_ESCURA, COR_FUNDO_CLARO)).toBeGreaterThanOrEqual(12);
  });
});

describe('avaliarCorPrimaria', () => {
  it('normaliza e aceita cor escura', () => {
    expect(normalizarCor('0f766e')).toBe('#0F766E');
    expect(avaliarCorPrimaria(' #1d4ed8 ')).toMatchObject({ valida: true, cor: '#1D4ED8' });
  });

  it('recusa formato inválido e cor clara demais, com o motivo', () => {
    expect(avaliarCorPrimaria('azul')).toMatchObject({ valida: false, cor: null });
    expect(avaliarCorPrimaria('#12345').motivo).toMatch(/#RRGGBB/);
    const amarelo = avaliarCorPrimaria('#FACC15');
    expect(amarelo.valida).toBe(false);
    expect(amarelo.motivo).toMatch(/4,5:1/);
    expect(avaliarCorPrimaria(COR_FUNDO_CLARO).valida).toBe(false);
  });
});

describe('paleta', () => {
  it('deriva hover escuro e fundo de seleção claro mantendo o texto legível', () => {
    for (const cor of ['#0F766E', '#1D4ED8', '#7C2D12', '#6D28D9']) {
      const p = paletaDoTema(cor);
      expect(p.primaria).toBe(cor);
      expect(razaoContraste(p.sobrePrimaria, p.primaria)).toBeGreaterThanOrEqual(4.5);
      expect(razaoContraste(p.sobrePrimaria, p.primariaHover)).toBeGreaterThanOrEqual(4.5);
      expect(razaoContraste(p.texto, p.selecionadoFundo)).toBeGreaterThanOrEqual(4.5);
      expect(razaoContraste(p.foco, p.fundo)).toBeGreaterThanOrEqual(3);
    }
  });

  it('cor inválida volta ao padrão em vez de aplicar um tema sem contraste', () => {
    expect(paletaDoTema('#FACC15').primaria).toBe(COR_PRIMARIA_PADRAO);
    expect(paletaDoTema(null).primaria).toBe(COR_PRIMARIA_PADRAO);
    expect(variaveisCss(paletaDoTema(null))['--cor-primaria']).toBe(COR_PRIMARIA_PADRAO);
  });

  it('estados semânticos têm ícone, rótulo e contraste próprios, independentes do tema', () => {
    for (const e of Object.values(ESTADOS_SEMANTICOS)) {
      expect(e.icone.length).toBeGreaterThan(0);
      expect(e.rotulo.length).toBeGreaterThan(0);
      expect(razaoContraste(e.cor, COR_FUNDO_CLARO)).toBeGreaterThanOrEqual(4.5);
    }
  });
});

describe('cópia local do tema', () => {
  it('guarda e relê a última versão válida da loja', () => {
    const bruto = serializarTemaLocal('loja-1', { versao: 3, corPrimaria: '#1D4ED8' }, new Date('2026-12-13T10:00:00Z'));
    expect(interpretarTemaLocal(bruto, 'loja-1')).toEqual({ lojaId: 'loja-1', versao: 3, corPrimaria: '#1D4ED8', salvoEm: '2026-12-13T10:00:00.000Z' });
  });

  it('descarta cópia de outra loja, corrompida ou sem contraste (volta ao padrão)', () => {
    const bruto = serializarTemaLocal('loja-1', { versao: 1, corPrimaria: '#1D4ED8' });
    expect(interpretarTemaLocal(bruto, 'loja-2')).toBeNull();
    expect(interpretarTemaLocal('{quebrado', 'loja-1')).toBeNull();
    expect(interpretarTemaLocal(null, 'loja-1')).toBeNull();
    expect(interpretarTemaLocal(serializarTemaLocal('loja-1', { versao: 1, corPrimaria: '#FACC15' }), 'loja-1')).toBeNull();
  });

  it('a chave é por loja e não leva o usuário', () => {
    expect(chaveTemaLocal('abc')).toBe('mercadinho:tema:v1:abc');
  });
});

describe('clienteTema', () => {
  it('consulta e grava com o token e a versão lida', async () => {
    const fetchFalso = vi.fn(async (_u: string, init?: RequestInit) =>
      new Response(JSON.stringify({ versao: init?.method === 'PUT' ? 2 : 1, corPrimaria: '#1D4ED8', personalizado: true, atualizadoEm: null }), { status: 200 }),
    );
    const c = clienteTema('loja-1', 'tok', 'http://api', fetchFalso as unknown as typeof fetch);
    expect((await c.obter()).versao).toBe(1);
    expect((await c.salvar(1, '#1D4ED8')).versao).toBe(2);
    const [url, init] = fetchFalso.mock.calls[1]!;
    expect(url).toBe('http://api/api/v1/lojas/loja-1/tema');
    expect(init).toMatchObject({ method: 'PUT', body: JSON.stringify({ versao: 1, corPrimaria: '#1D4ED8' }) });
  });

  it('propaga o erro da API (versão desatualizada)', async () => {
    const f = vi.fn(async () => new Response(JSON.stringify({ codigo: 'VERSAO_DESATUALIZADA', mensagem: 'velha' }), { status: 409 }));
    await expect(clienteTema('l', 't', '', f as unknown as typeof fetch).salvar(0, '#1D4ED8')).rejects.toMatchObject({ status: 409, codigo: 'VERSAO_DESATUALIZADA' });
  });
});
