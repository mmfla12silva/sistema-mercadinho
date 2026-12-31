package br.com.mercadinho.api;

import java.time.LocalDate;
import java.time.ZoneId;

/**
 * Data de "hoje" nos testes, no mesmo fuso que a API usa para datas de negócio (vencimento, emissão, corte): o da
 * loja, que nasce America/Cuiaba. {@code LocalDate.now()} usa o fuso da JVM (UTC no CI) e erra por um dia entre 20h e
 * meia-noite em Cuiabá.
 */
public final class FusoDeTeste {

    public static final ZoneId FUSO = ZoneId.of("America/Cuiaba");

    private FusoDeTeste() {
    }

    public static LocalDate hoje() {
        return LocalDate.now(FUSO);
    }
}
