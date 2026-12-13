import { describe, expect, it } from 'vitest';
import { classificarFalhaDeAcesso, ErroApi } from './index';

describe('classificarFalhaDeAcesso (AUTH-02)', () => {
  it('credenciais inválidas no login', () => {
    const f = classificarFalhaDeAcesso(new ErroApi(401, 'CREDENCIAIS_INVALIDAS', 'x'), { noLogin: true });
    expect(f).toMatchObject({ tipo: 'credenciais', podeTentarDeNovo: false });
  });

  it('401 fora do login é sessão expirada ou revogada', () => {
    expect(classificarFalhaDeAcesso(new ErroApi(401, 'NAO_AUTENTICADO', 'x')).tipo).toBe('sessao-invalida');
  });

  it('403 é acesso negado e não encerra a sessão', () => {
    const f = classificarFalhaDeAcesso(new ErroApi(403, 'ACESSO_NEGADO', 'x'));
    expect(f.tipo).toBe('sem-acesso');
    expect(f.mensagem).toMatch(/sessão continua ativa/);
  });

  it('LOJA_OBRIGATORIA pede a loja', () => {
    expect(classificarFalhaDeAcesso(new ErroApi(400, 'LOJA_OBRIGATORIA', 'x'), { noLogin: true }).tipo).toBe('loja-obrigatoria');
  });

  it('sem rede não chama de credencial inválida e permite repetir', () => {
    expect(classificarFalhaDeAcesso(new TypeError('Failed to fetch'), { noLogin: true, online: false })).toMatchObject({ tipo: 'offline', podeTentarDeNovo: true });
  });

  it('falha de transporte e 5xx são API indisponível, sem vazar o texto bruto', () => {
    const rede = classificarFalhaDeAcesso(new TypeError('fetch failed http://10.0.0.5:8080'), { noLogin: true });
    expect(rede.tipo).toBe('api-indisponivel');
    expect(rede.mensagem).not.toContain('10.0.0.5');
    expect(classificarFalhaDeAcesso(new ErroApi(503, 'ERRO', 'x'), { noLogin: true })).toMatchObject({ tipo: 'api-indisponivel', podeTentarDeNovo: true });
  });
});
