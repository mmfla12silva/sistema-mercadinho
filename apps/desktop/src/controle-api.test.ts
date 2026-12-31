import { describe, expect, it, vi } from 'vitest';
import { criarControleApi, type ProcessoApi } from './controle-api';

function processo(url: string, falha?: string) {
  let cair = () => {};
  const encerrado = new Promise<void>((r) => (cair = r));
  return {
    cair: () => cair(),
    aguardar: vi.fn(async () => {
      if (falha) throw new Error(falha);
      return url;
    }),
    parar: vi.fn(async () => cair()),
    encerrado,
  } satisfies ProcessoApi & { cair: () => void };
}

function montar(...processos: ReturnType<typeof processo>[]) {
  const fila = [...processos];
  const preparar = vi.fn(() => () => fila.shift()!);
  const aoCair = vi.fn();
  return { controle: criarControleApi({ preparar, aoCair }), preparar, aoCair };
}

describe('controle da API local', () => {
  it('inicia, troca a porta no reinício e para só a instância anterior', async () => {
    const a = processo('http://127.0.0.1:1111');
    const b = processo('http://127.0.0.1:2222');
    const { controle, aoCair } = montar(a, b);
    await controle.reiniciar();
    expect(controle.url()).toBe('http://127.0.0.1:1111');
    expect(await controle.reiniciar()).toBe('ok');
    expect(a.parar).toHaveBeenCalledOnce();
    expect(b.parar).not.toHaveBeenCalled();
    expect(controle.url()).toBe('http://127.0.0.1:2222');
    expect(aoCair).not.toHaveBeenCalled();
  });

  it('configuração inválida não derruba a API que está no ar', async () => {
    const a = processo('http://127.0.0.1:1111');
    const { controle, preparar } = montar(a);
    await controle.reiniciar();
    preparar.mockImplementationOnce(() => {
      throw new Error('JSON inválido');
    });
    await expect(controle.reiniciar()).rejects.toThrow('JSON inválido');
    expect(a.parar).not.toHaveBeenCalled();
    expect(controle.url()).toBe('http://127.0.0.1:1111');
  });

  it('falha na inicialização encerra o processo e permite tentar de novo', async () => {
    const ruim = processo('', 'não ficou pronta');
    const bom = processo('http://127.0.0.1:3333');
    const { controle } = montar(ruim, bom);
    await expect(controle.reiniciar()).rejects.toThrow('não ficou pronta');
    expect(ruim.parar).toHaveBeenCalledOnce();
    expect(controle.url()).toBeNull();
    expect(await controle.reiniciar()).toBe('ok');
    expect(controle.url()).toBe('http://127.0.0.1:3333');
  });

  it('não faz dois reinícios ao mesmo tempo', async () => {
    const a = processo('http://127.0.0.1:1111');
    const { controle, preparar } = montar(a);
    const primeiro = controle.reiniciar();
    expect(await controle.reiniciar()).toBe('ocupado');
    await primeiro;
    expect(preparar).toHaveBeenCalledOnce();
  });

  it('avisa uma vez quando a API cai sozinha, sem reiniciar por conta própria', async () => {
    const a = processo('http://127.0.0.1:1111');
    const { controle, aoCair, preparar } = montar(a);
    await controle.reiniciar();
    a.cair();
    await a.encerrado;
    expect(aoCair).toHaveBeenCalledOnce();
    expect(controle.url()).toBeNull();
    expect(preparar).toHaveBeenCalledOnce();
  });

  it('fechar o app durante o reinício não deixa uma nova JVM', async () => {
    const a = processo('http://127.0.0.1:1111');
    const b = processo('http://127.0.0.1:2222');
    const { controle, aoCair } = montar(a, b);
    await controle.reiniciar();
    const reinicio = controle.reiniciar();
    await controle.parar();
    expect(await reinicio).toBe('encerrando');
    expect(b.aguardar).not.toHaveBeenCalled();
    expect(a.parar).toHaveBeenCalledOnce();
    expect(aoCair).not.toHaveBeenCalled();
  });
});
