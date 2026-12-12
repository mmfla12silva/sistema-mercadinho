package br.com.mercadinho.api.acesso;

import br.com.mercadinho.api.auditoria.AuditoriaService;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Na subida: garante os perfis padrão em todas as lojas e, em banco sem usuários, cria a primeira
 * loja e o administrador a partir de variáveis de ambiente (a senha nunca fica no Git).
 */
@Component
public class BootstrapAcesso implements ApplicationRunner {

    private final JdbcClient jdbc;
    private final PerfisPadrao perfis;
    private final PasswordEncoder encoder;
    private final AuditoriaService auditoria;
    private final TransactionTemplate tx;
    private final String lojaNome;
    private final String adminNome;
    private final String adminEmail;
    private final String adminSenha;

    public BootstrapAcesso(JdbcClient jdbc, PerfisPadrao perfis, PasswordEncoder encoder, AuditoriaService auditoria,
                           TransactionTemplate tx,
                           @Value("${mercadinho.bootstrap.loja-nome}") String lojaNome,
                           @Value("${mercadinho.bootstrap.admin-nome}") String adminNome,
                           @Value("${mercadinho.bootstrap.admin-email}") String adminEmail,
                           @Value("${mercadinho.bootstrap.admin-senha}") String adminSenha) {
        this.jdbc = jdbc;
        this.perfis = perfis;
        this.encoder = encoder;
        this.auditoria = auditoria;
        this.tx = tx;
        this.lojaNome = lojaNome;
        this.adminNome = adminNome;
        this.adminEmail = adminEmail;
        this.adminSenha = adminSenha;
    }

    @Override
    public void run(ApplicationArguments args) {
        tx.executeWithoutResult(s -> {
            jdbc.sql("select id from loja").query(UUID.class).list().forEach(perfis::garantir);
            if (adminEmail.isBlank() || adminSenha.isBlank()) {
                return;
            }
            Integer usuarios = jdbc.sql("select count(*) from usuario").query(Integer.class).single();
            if (usuarios != null && usuarios > 0) {
                return;
            }
            if (adminSenha.length() < 10 || adminSenha.length() > 72) {
                throw new IllegalStateException("BOOTSTRAP_ADMIN_SENHA deve ter entre 10 e 72 caracteres.");
            }
            List<UUID> lojas = jdbc.sql("select id from loja order by criada_em").query(UUID.class).list();
            UUID lojaId;
            if (lojas.isEmpty()) {
                lojaId = UUID.randomUUID();
                jdbc.sql("insert into loja (id, nome) values (:id, :nome)").param("id", lojaId).param("nome", lojaNome).update();
                perfis.garantir(lojaId);
            } else {
                lojaId = lojas.get(0);
            }
            UUID usuarioId = UUID.randomUUID();
            jdbc.sql("insert into usuario (id, nome, email, senha_hash) values (:id, :nome, :email, :hash)")
                    .param("id", usuarioId).param("nome", adminNome).param("email", adminEmail.trim().toLowerCase())
                    .param("hash", encoder.encode(adminSenha)).update();
            UUID perfilId = jdbc.sql("select id from perfil where loja_id = :l and nome = :n")
                    .param("l", lojaId).param("n", PerfisPadrao.ADMINISTRADOR).query(UUID.class).single();
            jdbc.sql("insert into vinculo_loja (id, usuario_id, loja_id, perfil_id) values (:id, :u, :l, :p)")
                    .param("id", UUID.randomUUID()).param("u", usuarioId).param("l", lojaId).param("p", perfilId).update();
            auditoria.registrar(lojaId, null, "ADMINISTRADOR_INICIAL_CRIADO", "USUARIO", usuarioId.toString(), "bootstrap");
        });
    }
}
