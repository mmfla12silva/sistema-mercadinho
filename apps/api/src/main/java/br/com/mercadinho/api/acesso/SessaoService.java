package br.com.mercadinho.api.acesso;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Sessões opacas e revogáveis. A cada requisição o servidor reconfere sessão, usuário, loja e
 * vínculo, e lê as permissões do perfil atual: alterações de acesso valem imediatamente e exigem
 * conexão com a API.
 */
@Service
public class SessaoService {

    private static final SecureRandom ALEATORIO = new SecureRandom();

    private final JdbcClient jdbc;
    private final long duracaoSegundos;

    public SessaoService(JdbcClient jdbc, @Value("${mercadinho.seguranca.sessao-horas:12}") long horas) {
        this.jdbc = jdbc;
        this.duracaoSegundos = horas * 3600;
    }

    public record SessaoCriada(String token, OffsetDateTime expiraEm) {
    }

    public SessaoCriada criar(UUID usuarioId, UUID lojaId) {
        byte[] bytes = new byte[32];
        ALEATORIO.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        OffsetDateTime expira = jdbc.sql("""
                insert into sessao (id, token_hash, usuario_id, loja_id, expira_em)
                values (:id, :hash, :usuario, :loja, now() + cast(:seg as double precision) * interval '1 second')
                returning expira_em
                """)
                .param("id", UUID.randomUUID())
                .param("hash", hash(token))
                .param("usuario", usuarioId)
                .param("loja", lojaId)
                .param("seg", (double) duracaoSegundos)
                .query(OffsetDateTime.class).single();
        return new SessaoCriada(token, expira);
    }

    private record Linha(UUID sessaoId, UUID usuarioId, UUID lojaId, UUID perfilId, String perfilNome) {
    }

    public Optional<SessaoUsuario> validar(String token) {
        return jdbc.sql("""
                select s.id as sessao_id, s.usuario_id, s.loja_id, p.id as perfil_id, p.nome as perfil_nome
                from sessao s
                join usuario u on u.id = s.usuario_id and u.ativo
                join loja l on l.id = s.loja_id and l.ativa
                join vinculo_loja v on v.usuario_id = s.usuario_id and v.loja_id = s.loja_id and v.ativo
                join perfil p on p.id = v.perfil_id
                where s.token_hash = :hash and s.revogada_em is null and s.expira_em > now()
                """)
                .param("hash", hash(token))
                .query(Linha.class).optional()
                .map(l -> new SessaoUsuario(l.sessaoId(), l.usuarioId(), l.lojaId(), l.perfilId(), l.perfilNome(),
                        permissoesDoPerfil(l.perfilId())));
    }

    public Set<Permissao> permissoesDoPerfil(UUID perfilId) {
        Set<Permissao> resultado = EnumSet.noneOf(Permissao.class);
        List<String> nomes = jdbc.sql("select permissao from perfil_permissao where perfil_id = :p")
                .param("p", perfilId).query(String.class).list();
        for (String nome : nomes) {
            try {
                resultado.add(Permissao.valueOf(nome));
            } catch (IllegalArgumentException ignorada) {
                // permissão removida do código: sem efeito
            }
        }
        return resultado;
    }

    public void revogar(UUID sessaoId) {
        jdbc.sql("update sessao set revogada_em = now() where id = :id and revogada_em is null")
                .param("id", sessaoId).update();
    }

    public void revogarDoUsuarioNaLoja(UUID usuarioId, UUID lojaId) {
        jdbc.sql("""
                update sessao set revogada_em = now()
                where usuario_id = :u and loja_id = :l and revogada_em is null
                """)
                .param("u", usuarioId).param("l", lojaId).update();
    }

    /** Encerra as sessões do usuário em todas as lojas; {@code excetoSessaoId} (opcional) continua valendo. */
    public void revogarTodasDoUsuario(UUID usuarioId, UUID excetoSessaoId) {
        jdbc.sql("""
                update sessao set revogada_em = now()
                where usuario_id = :u and revogada_em is null and id is distinct from cast(:exceto as uuid)
                """)
                .param("u", usuarioId).param("exceto", excetoSessaoId, java.sql.Types.OTHER).update();
    }

    static String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
