package br.com.mercadinho.api.privacidade;

import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Descarte diário das sessões vencidas. Nunca anonimiza clientes (isso é decisão do administrador) e é idempotente,
 * então duas instâncias rodando juntas apenas repetem a limpeza. Desligue com {@code mercadinho.privacidade.descarte-agendado=false}.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "mercadinho.privacidade.descarte-agendado", havingValue = "true", matchIfMissing = true)
public class DescarteAgendado {

    private static final Logger LOG = LoggerFactory.getLogger("mercadinho.privacidade");

    private final JdbcClient jdbc;
    private final PrivacidadeService privacidade;

    public DescarteAgendado(JdbcClient jdbc, PrivacidadeService privacidade) {
        this.jdbc = jdbc;
        this.privacidade = privacidade;
    }

    @Scheduled(cron = "${mercadinho.privacidade.descarte-cron:0 30 3 * * *}")
    public void executar() {
        List<UUID> lojas = jdbc.sql("select id from loja").query(UUID.class).list();
        for (UUID loja : lojas) {
            try {
                var r = privacidade.descartar(loja, null, false, false, false);
                LOG.info("descarte agendado loja={} sessoes={}", loja, r.sessoesVencidas());
            } catch (RuntimeException e) {
                LOG.error("descarte agendado falhou loja={} tipo={}", loja, e.getClass().getSimpleName());
            }
        }
    }
}
