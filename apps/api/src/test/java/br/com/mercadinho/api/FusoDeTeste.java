package br.com.mercadinho.api;

import java.time.LocalDate;
import java.time.ZoneId;

/**
 * Data de "hoje" nos testes, no mesmo fuso que a API usa para datas de negócio (vencimento, emissão, corte):
 * {@code mercadinho.relatorio.fuso}, padrão America/Sao_Paulo. {@code LocalDate.now()} usa o fuso da JVM (UTC no CI)
 * e erra por um dia entre 21h e meia-noite em São Paulo.
 */
public final class FusoDeTeste {

    public static final ZoneId FUSO = ZoneId.of("America/Sao_Paulo");

    private FusoDeTeste() {
    }

    public static LocalDate hoje() {
        return LocalDate.now(FUSO);
    }
}
