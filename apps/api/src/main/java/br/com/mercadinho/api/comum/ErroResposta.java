package br.com.mercadinho.api.comum;

/**
 * Corpo padrão de erro da API. Espelhado em packages/contracts.
 *
 * @param codigo   código estável (ex.: ACESSO_NEGADO)
 * @param mensagem texto em PT-BR, sem dados pessoais
 */
public record ErroResposta(String codigo, String mensagem) {
}
