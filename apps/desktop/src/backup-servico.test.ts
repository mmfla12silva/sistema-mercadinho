import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { criarServicoDeBackup } from './backup-servico';

const FRASE = 'frase de teste bem longa';

describe('serviço de backup', () => {
  let dados = '';
  let pasta = '';
  beforeEach(() => {
    dados = mkdtempSync(join(tmpdir(), 'merc-srv-'));
    pasta = mkdtempSync(join(tmpdir(), 'merc-dst-'));
  });
  afterEach(() => {
    rmSync(dados, { recursive: true, force: true });
    rmSync(pasta, { recursive: true, force: true });
  });

  let relogio = new Date('2026-03-10T12:00:00Z');
  const fazer = vi.fn(async () => join(pasta, 'x.mbk'));
  const criar = (versao = '1.0.0') => criarServicoDeBackup({
    dados,
    versao,
    agora: () => relogio,
    cifra: { disponivel: () => true, cifrar: (t) => Buffer.from(`#${[...t].reverse().join('')}`), decifrar: (b) => [...b.toString().slice(1)].reverse().join('') },
    fazer,
  });

  beforeEach(() => {
    relogio = new Date('2026-03-10T12:00:00Z');
    fazer.mockClear();
    fazer.mockImplementation(async () => join(pasta, 'x.mbk'));
  });

  it('sem configuração não roda e avisa que falta configurar', async () => {
    expect(criar().configurado()).toBe(false);
    expect(await criar().rodarSeNecessario()).toBeNull();
    expect(fazer).not.toHaveBeenCalled();
  });

  it('guarda a frase cifrada e usa a pasta escolhida', async () => {
    criar().configurar(pasta, FRASE);
    expect(readFileSync(join(dados, 'backup.json'), 'utf8')).not.toContain(FRASE);
    await criar().executar();
    expect(fazer).toHaveBeenCalledWith(pasta, FRASE, '1.0.0', relogio);
    expect(criar().situacao()).toMatchObject({ pasta, ultimoOk: relogio.toISOString() });
  });

  it('recusa frase curta, pasta inexistente e a própria pasta de dados', () => {
    expect(() => criar().configurar(pasta, 'curta')).toThrow('16');
    expect(() => criar().configurar(join(pasta, 'nao-existe'), FRASE)).toThrow('pasta');
    expect(() => criar().configurar(dados, FRASE)).toThrow('outra pasta');
  });

  it('roda uma vez por dia e de novo quando a versão muda', async () => {
    criar().configurar(pasta, FRASE);
    expect(await criar().rodarSeNecessario()).toBe('atualizacao');
    expect(await criar().rodarSeNecessario()).toBeNull();
    relogio = new Date('2026-03-11T12:00:00Z');
    expect(await criar().rodarSeNecessario()).toBe('diario');
    expect(await criar('1.1.0').rodarSeNecessario()).toBe('atualizacao');
  });

  it('falha fica registrada, sem marcar o backup como feito', async () => {
    criar().configurar(pasta, FRASE);
    fazer.mockRejectedValueOnce(new Error('pendrive removido'));
    await expect(criar().executar()).rejects.toThrow('pendrive removido');
    expect(criar().situacao()).toMatchObject({ ultimoOk: undefined, ultimaFalha: 'pendrive removido' });
  });
});
