package br.com.mercadinho.api.auditoria;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Trilha de auditoria de acesso e ações sensíveis. Nunca recebe senhas, tokens ou hashes. */
@Service
public class AuditoriaService {

    public record Registro(UUID id, UUID lojaId, UUID operadorId, String acao, String alvoTipo, String alvoId,
                           String detalhe, OffsetDateTime criadaEm) {
    }

    private final JdbcClient jdbc;

    public AuditoriaService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Participa da transação do chamador: se a mudança for desfeita, o registro também é. */
    public void registrar(UUID lojaId, UUID operadorId, String acao, String alvoTipo, String alvoId, String detalhe) {
        jdbc.sql("""
                insert into auditoria (id, loja_id, operador_id, acao, alvo_tipo, alvo_id, detalhe)
                values (:id, :loja, :operador, :acao, :alvoTipo, :alvoId, :detalhe)
                """)
                .param("id", UUID.randomUUID())
                .param("loja", lojaId)
                .param("operador", operadorId)
                .param("acao", acao)
                .param("alvoTipo", alvoTipo)
                .param("alvoId", alvoId)
                .param("detalhe", detalhe == null ? null : detalhe.substring(0, Math.min(detalhe.length(), 500)))
                .update();
    }

    public List<Registro> listar(UUID lojaId, int limite) {
        return jdbc.sql("""
                select id, loja_id, operador_id, acao, alvo_tipo, alvo_id, detalhe, criada_em
                from auditoria where loja_id = :loja
                order by criada_em desc, id limit :limite
                """)
                .param("loja", lojaId).param("limite", limite)
                .query(Registro.class).list();
    }
}
