package br.com.mercadinho.api.configuracao;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Fuso de cada loja: define o "hoje" e os limites de cada dia em vendas, relatórios, vencimentos e validade.
 * Lido do banco a cada uso, para a troca na configuração valer na hora.
 */
@Component
public class FusoDaLoja {

    /** Fusos oficiais do Brasil que a loja pode escolher. */
    public static final Set<String> ACEITOS = Set.of("America/Noronha", "America/Sao_Paulo", "America/Belem",
            "America/Fortaleza", "America/Recife", "America/Bahia", "America/Maceio", "America/Araguaina",
            "America/Santarem", "America/Cuiaba", "America/Campo_Grande", "America/Manaus", "America/Porto_Velho",
            "America/Boa_Vista", "America/Rio_Branco", "America/Eirunepe");

    private final JdbcClient jdbc;

    public FusoDaLoja(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public ZoneId de(UUID lojaId) {
        return ZoneId.of(jdbc.sql("select fuso from loja where id = :l").param("l", lojaId).query(String.class).single());
    }

    public LocalDate hoje(UUID lojaId) {
        return LocalDate.now(de(lojaId));
    }
}
