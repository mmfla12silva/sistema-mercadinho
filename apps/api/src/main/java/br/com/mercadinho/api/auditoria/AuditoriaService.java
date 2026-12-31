package br.com.mercadinho.api.auditoria;

import br.com.mercadinho.api.comum.RequisicaoLogFilter;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Trilha de auditoria de acesso e ações sensíveis. Nunca recebe senhas, tokens ou hashes. */
@Service
public class AuditoriaService {

    /**
     * Liga a ação a quem a fez (usuário), onde (loja) e quando ({@code criadaEm}). {@code requisicaoId} é o mesmo
     * identificador dos logs estruturados, para seguir a operação do log até o registro.
     */
    public record Registro(UUID id, UUID lojaId, UUID operadorId, String operadorNome, String operadorEmail,
                           String acao, String alvoTipo, String alvoId, String detalhe, String requisicaoId,
                           OffsetDateTime criadaEm) {
    }

    /** Filtros opcionais da consulta; todos combinam com E. */
    public record Filtro(UUID operadorId, String acao, String modulo, OffsetDateTime de, OffsetDateTime ate) {
    }

    private final JdbcClient jdbc;

    public AuditoriaService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Participa da transação do chamador: se a mudança for desfeita, o registro também é. */
    public void registrar(UUID lojaId, UUID operadorId, String acao, String alvoTipo, String alvoId, String detalhe) {
        jdbc.sql("""
                insert into auditoria (id, loja_id, operador_id, acao, alvo_tipo, alvo_id, detalhe, requisicao_id)
                values (:id, :loja, :operador, :acao, :alvoTipo, :alvoId, :detalhe, :requisicao)
                """)
                .param("id", UUID.randomUUID())
                .param("loja", lojaId)
                .param("operador", operadorId)
                .param("acao", acao)
                .param("alvoTipo", alvoTipo)
                .param("alvoId", alvoId)
                .param("detalhe", detalhe == null ? null : detalhe.substring(0, Math.min(detalhe.length(), 500)))
                .param("requisicao", MDC.get(RequisicaoLogFilter.MDC_REQUISICAO))
                .update();
    }

    public List<Registro> listar(UUID lojaId, int limite) {
        return listar(lojaId, new Filtro(null, null, null, null, null), limite, 0);
    }

    /** Mais recentes primeiro. Sempre restrito à loja informada. */
    public List<Registro> listar(UUID lojaId, Filtro filtro, int limite, int deslocamento) {
        return jdbc.sql("""
                select a.id, a.loja_id, a.operador_id, u.nome as operador_nome, u.email as operador_email,
                       a.acao, a.alvo_tipo, a.alvo_id, a.detalhe, a.requisicao_id, a.criada_em
                from auditoria a
                left join usuario u on u.id = a.operador_id
                where a.loja_id = :loja
                  and (cast(:operador as uuid) is null or a.operador_id = cast(:operador as uuid))
                  and (cast(:acao as varchar) is null or a.acao = cast(:acao as varchar))
                  and (cast(:modulo as varchar) is null or a.alvo_tipo = cast(:modulo as varchar))
                  and (cast(:de as timestamptz) is null or a.criada_em >= cast(:de as timestamptz))
                  and (cast(:ate as timestamptz) is null or a.criada_em < cast(:ate as timestamptz))
                order by a.criada_em desc, a.id limit :limite offset :deslocamento
                """)
                .param("loja", lojaId)
                .param("operador", filtro.operadorId())
                .param("acao", filtro.acao())
                .param("modulo", filtro.modulo())
                .param("de", filtro.de())
                .param("ate", filtro.ate())
                .param("limite", limite)
                .param("deslocamento", Math.max(deslocamento, 0))
                .query(Registro.class).list();
    }
}
