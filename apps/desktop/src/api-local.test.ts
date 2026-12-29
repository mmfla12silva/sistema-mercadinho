import { describe, expect, it } from 'vitest';
import { ambienteDaConfiguracao } from './api-local';

describe('ambienteDaConfiguracao', () => {
  it('repassa o nome da loja e do administrador e ignora chaves desconhecidas', () => {
    expect(ambienteDaConfiguracao({ BOOTSTRAP_LOJA_NOME: 'Mercado São João', BOOTSTRAP_ADMIN_NOME: 'Ana', PATH: 'x' }))
      .toEqual({ BOOTSTRAP_LOJA_NOME: 'Mercado São João', BOOTSTRAP_ADMIN_NOME: 'Ana' });
  });

  it('omite valores vazios, para a API usar o padrão', () => {
    expect(ambienteDaConfiguracao({ BOOTSTRAP_LOJA_NOME: '  ', DB_USER: 'mercadinho' })).toEqual({ DB_USER: 'mercadinho' });
  });

  it('recusa conteúdo que não é um objeto', () => {
    expect(() => ambienteDaConfiguracao(null)).toThrow('inválida');
  });
});
