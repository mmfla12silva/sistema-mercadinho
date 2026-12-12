import { describe, expect, it } from 'vitest';
import { CONFIG_VAZIA, type ConfigPerifericos } from './config';
import { COMPROVANTE_EXEMPLO } from './exemplo';
import { PULSO_GAVETA } from './escpos';
import { criarPerifericos, type DependenciasPerifericos } from './servico';

const contem = (bytes: Uint8Array, trecho: number[]): boolean => {
  for (let i = 0; i + trecho.length <= bytes.length; i++) if (trecho.every((b, j) => bytes[i + j] === b)) return true;
  return false;
};

function cenario(parcial: Partial<ConfigPerifericos>, comportamento: (bytes: Uint8Array) => Promise<void> = async () => undefined) {
  const enviados: Uint8Array[] = [];
  const dep: DependenciasPerifericos = {
    transporte: () => ({
      enviar: async (bytes) => {
        enviados.push(bytes);
        await comportamento(bytes);
      },
    }),
    abrirSerial: async () => {
      throw Object.assign(new Error('sem porta'), { code: 'ENOENT' });
    },
    limiteImpressaoMs: 100,
  };
  const cfg: ConfigPerifericos = { ...CONFIG_VAZIA, impressora: { tipo: 'rede', host: 'imp', porta: 9100 }, gaveta: true, ...parcial };
  return { enviados, perifericos: criarPerifericos(cfg, dep) };
}

describe('periféricos do caixa', () => {
  it('imprime a venda em dinheiro com pulso da gaveta; reimpressão não abre a gaveta', async () => {
    const { enviados, perifericos } = cenario({});
    expect(await perifericos.imprimirComprovante(COMPROVANTE_EXEMPLO, { reimpressao: false, abrirGaveta: true })).toEqual({ ok: true });
    expect(await perifericos.imprimirComprovante(COMPROVANTE_EXEMPLO, { reimpressao: true, abrirGaveta: true })).toEqual({ ok: true });
    expect(contem(enviados[0]!, PULSO_GAVETA)).toBe(true);
    expect(contem(enviados[1]!, PULSO_GAVETA)).toBe(false);
  });

  it('impressora desconectada devolve falha (não lança) e a reimpressão funciona depois', async () => {
    let conectada = false;
    const { perifericos } = cenario({}, async () => {
      if (!conectada) throw Object.assign(new Error('x'), { code: 'ECONNREFUSED' });
    });
    const falha = await perifericos.imprimirComprovante(COMPROVANTE_EXEMPLO, { reimpressao: false, abrirGaveta: true });
    expect(falha).toMatchObject({ ok: false, codigo: 'INDISPONIVEL' });
    conectada = true;
    expect(await perifericos.imprimirComprovante(COMPROVANTE_EXEMPLO, { reimpressao: true, abrirGaveta: false })).toEqual({ ok: true });
  });

  it('impressora que trava vira TEMPO_ESGOTADO sem prender a fila', async () => {
    let trava = true;
    const { perifericos } = cenario({}, () => (trava ? new Promise(() => undefined) : Promise.resolve()));
    expect(await perifericos.imprimirTeste()).toMatchObject({ ok: false, codigo: 'TEMPO_ESGOTADO' });
    trava = false;
    expect(await perifericos.imprimirTeste()).toEqual({ ok: true });
  });

  it('sem impressora ou sem gaveta configurada, informa NAO_CONFIGURADO', async () => {
    const semImp = cenario({ impressora: null, gaveta: false }).perifericos;
    expect(await semImp.imprimirTeste()).toMatchObject({ ok: false, codigo: 'NAO_CONFIGURADO' });
    expect(await semImp.abrirGaveta()).toMatchObject({ ok: false, codigo: 'NAO_CONFIGURADO' });
    expect(semImp.status()).toEqual({ impressora: 'NAO_CONFIGURADO', gaveta: 'NAO_CONFIGURADO', balanca: 'NAO_CONFIGURADO', colunas: 48 });
    const semGaveta = cenario({ gaveta: false });
    expect(await semGaveta.perifericos.abrirGaveta()).toMatchObject({ codigo: 'NAO_CONFIGURADO' });
    // venda em dinheiro sem gaveta no piloto: imprime normalmente, sem pulso
    await semGaveta.perifericos.imprimirComprovante(COMPROVANTE_EXEMPLO, { reimpressao: false, abrirGaveta: true });
    expect(contem(semGaveta.enviados[0]!, PULSO_GAVETA)).toBe(false);
  });

  it('envios concorrentes saem em fila, sem intercalar bytes', async () => {
    let emAndamento = 0;
    let maximo = 0;
    const { perifericos } = cenario({}, async () => {
      emAndamento++;
      maximo = Math.max(maximo, emAndamento);
      await new Promise((r) => setTimeout(r, 5));
      emAndamento--;
    });
    await Promise.all([perifericos.imprimirTeste(), perifericos.imprimirTeste(), perifericos.abrirGaveta()]);
    expect(maximo).toBe(1);
  });

  it('balança sem configuração ou com porta ausente devolve falha explicativa', async () => {
    expect(await cenario({}).perifericos.lerPeso()).toMatchObject({ ok: false, codigo: 'NAO_CONFIGURADO' });
    const c = cenario({ balanca: { porta: 'COM9', baud: 9600, protocolo: 'toledo-prix' } });
    expect(await c.perifericos.lerPeso()).toMatchObject({ ok: false, codigo: 'INDISPONIVEL' });
  });
});
