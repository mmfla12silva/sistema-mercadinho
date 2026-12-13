package br.com.mercadinho.api.financeiro;

import br.com.mercadinho.api.comum.NegocioException;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Trava dos períodos fechados (FIN-04). Os serviços financeiros chamam {@link #exigirAberto} antes de gravar um
 * lançamento com data própria; se a data cai em um período fechado, a API recusa e o caminho é o ajuste auditado
 * (`POST .../fechamentos/{id}/ajustes`).
 *
 * <p>A conferência toma o bloqueio compartilhado da loja até o fim da transação do lançamento; o fechamento toma o
 * exclusivo. Assim um lançamento em andamento termina (e entra na apuração) antes do fechamento calcular, e um
 * lançamento que começa depois já enxerga o período fechado.
 */
@Component
public class PeriodoFinanceiro {

    private final JdbcClient jdbc;

    public PeriodoFinanceiro(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** O fechamento, ao fechar ou reabrir: exclusivo por loja até o fim da transação. */
    void bloquearParaFechamento(UUID lojaId) {
        jdbc.sql("select 1 from pg_advisory_xact_lock(hashtextextended(:k, 0))").param("k", chave(lojaId)).query().singleRow();
    }

    /** Recusa (409 PERIODO_FECHADO) a data que cai em período fechado da loja. */
    public void exigirAberto(UUID lojaId, LocalDate data) {
        if (data == null) {
            return;
        }
        jdbc.sql("select 1 from pg_advisory_xact_lock_shared(hashtextextended(:k, 0))").param("k", chave(lojaId)).query().singleRow();
        var fechado = jdbc.sql("""
                select numero, de, ate from fechamento_financeiro
                where loja_id = :l and status = 'FECHADO' and de <= :d and ate >= :d
                limit 1
                """).param("l", lojaId).param("d", data).query((rs, i) ->
                new Object[]{rs.getInt("numero"), rs.getObject("de", LocalDate.class), rs.getObject("ate", LocalDate.class)})
                .optional();
        if (fechado.isPresent()) {
            Object[] f = fechado.get();
            throw new NegocioException(HttpStatus.CONFLICT, "PERIODO_FECHADO",
                    "A data " + data + " está no período fechado de " + f[1] + " a " + f[2] + " (fechamento " + f[0]
                            + "). Registre um ajuste auditado no fechamento ou reabra o período.");
        }
    }

    private static String chave(UUID lojaId) {
        return "fechamento-financeiro:" + lojaId;
    }
}
