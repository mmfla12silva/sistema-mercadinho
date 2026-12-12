package br.com.mercadinho.api.comum;

import org.springframework.http.HttpStatus;

/** Erro de regra de negócio ou de acesso, com status HTTP e código estável para os clientes. */
public class NegocioException extends RuntimeException {

    private final HttpStatus status;
    private final String codigo;

    public NegocioException(HttpStatus status, String codigo, String mensagem) {
        super(mensagem);
        this.status = status;
        this.codigo = codigo;
    }

    public HttpStatus status() {
        return status;
    }

    public String codigo() {
        return codigo;
    }
}
