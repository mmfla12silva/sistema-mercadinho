package br.com.mercadinho.api.acesso;

import br.com.mercadinho.api.comum.NegocioException;
import org.springframework.http.HttpStatus;

/** Origem com falhas demais de login: 429 com o tempo de espera. */
public class MuitasTentativasException extends NegocioException {

    private final long segundos;
    private final boolean primeira;

    MuitasTentativasException(long segundos, boolean primeira) {
        super(HttpStatus.TOO_MANY_REQUESTS, "MUITAS_TENTATIVAS", "Muitas tentativas de entrada neste endereço. "
                + "Aguarde " + Math.max(1, (segundos + 59) / 60) + " min e tente de novo.");
        this.segundos = segundos;
        this.primeira = primeira;
    }

    public long segundos() {
        return segundos;
    }

    /** Primeira recusa da janela: só ela vai para a auditoria. */
    boolean primeira() {
        return primeira;
    }
}
