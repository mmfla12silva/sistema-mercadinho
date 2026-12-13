package br.com.mercadinho.api.acesso;

import br.com.mercadinho.api.comum.NegocioException;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;

/**
 * O usuário, já com a senha verificada, tem mais de uma loja: a resposta traz só as lojas dele (id e nome), para
 * que os clientes mostrem a escolha sem pedir um código.
 */
public class LojaObrigatoriaException extends NegocioException {

    public record LojaOpcao(UUID id, String nome) {
    }

    private final List<LojaOpcao> lojas;

    public LojaObrigatoriaException(List<LojaOpcao> lojas) {
        super(HttpStatus.BAD_REQUEST, "LOJA_OBRIGATORIA", "Informe a loja para entrar.");
        this.lojas = List.copyOf(lojas);
    }

    public List<LojaOpcao> lojas() {
        return lojas;
    }
}
