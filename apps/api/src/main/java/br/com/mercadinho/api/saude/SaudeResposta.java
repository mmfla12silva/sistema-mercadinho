package br.com.mercadinho.api.saude;

/**
 * Contrato de resposta de /api/v1/saude. Espelhado em packages/contracts.
 *
 * @param status estado geral: UP ou DEGRADED
 * @param banco  estado do PostgreSQL: UP ou DOWN
 */
public record SaudeResposta(String status, String banco) {
}
