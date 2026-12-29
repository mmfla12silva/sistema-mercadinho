package br.com.mercadinho.api.acesso;

import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.comum.NegocioException;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Login inicial (sempre online). Falhas repetidas bloqueiam a conta por um tempo; não é
 * transacional de propósito, para que contagem e auditoria de falhas sejam gravadas.
 */
@Service
public class LoginService {

    static final int MAX_FALHAS = 5;
    static final int BLOQUEIO_MINUTOS = 15;

    private final JdbcClient jdbc;
    private final PasswordEncoder encoder;
    private final SessaoService sessoes;
    private final AuditoriaService auditoria;
    private final TransactionTemplate tx;
    private final String hashFalso;

    public LoginService(JdbcClient jdbc, PasswordEncoder encoder, SessaoService sessoes, AuditoriaService auditoria,
                        TransactionTemplate tx) {
        this.tx = tx;
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.sessoes = sessoes;
        this.auditoria = auditoria;
        this.hashFalso = encoder.encode(UUID.randomUUID().toString());
    }

    public record Entrada(String token, java.time.OffsetDateTime expiraEm, UUID usuarioId, UUID lojaId) {
    }

    private record UsuarioLinha(UUID id, boolean ativo, String senhaHash, boolean bloqueado) {
    }

    public Entrada entrar(String email, String senha, UUID lojaSolicitada) {
        UsuarioLinha u = jdbc.sql("""
                select id, ativo, senha_hash, coalesce(bloqueado_ate > now(), false) as bloqueado
                from usuario where lower(email) = lower(:email)
                """)
                .param("email", email.trim()).query(UsuarioLinha.class).optional().orElse(null);

        if (u == null) {
            encoder.matches(senha, hashFalso); // tempo semelhante ao de um usuário existente
            auditoria.registrar(null, null, "LOGIN_FALHA", null, null, "credenciais inválidas");
            throw credenciaisInvalidas();
        }
        if (u.bloqueado()) {
            auditoria.registrar(null, u.id(), "LOGIN_BLOQUEADO", "USUARIO", u.id().toString(), "tentativa durante bloqueio");
            throw credenciaisInvalidas();
        }
        if (!u.ativo() || !encoder.matches(senha, u.senhaHash())) {
            registrarFalha(u.id());
            throw credenciaisInvalidas();
        }

        List<LojaObrigatoriaException.LojaOpcao> opcoes = jdbc.sql("""
                select l.id, l.nome from vinculo_loja v join loja l on l.id = v.loja_id
                where v.usuario_id = :u and v.ativo and l.ativa order by v.criado_em
                """).param("u", u.id()).query(LojaObrigatoriaException.LojaOpcao.class).list();
        List<UUID> lojas = opcoes.stream().map(LojaObrigatoriaException.LojaOpcao::id).toList();
        UUID loja;
        if (lojaSolicitada != null) {
            if (!lojas.contains(lojaSolicitada)) {
                auditoria.registrar(null, u.id(), "LOGIN_NEGADO", "USUARIO", u.id().toString(), "sem vínculo com a loja solicitada");
                throw semAcesso();
            }
            loja = lojaSolicitada;
        } else if (lojas.size() == 1) {
            loja = lojas.get(0);
        } else if (lojas.isEmpty()) {
            auditoria.registrar(null, u.id(), "LOGIN_NEGADO", "USUARIO", u.id().toString(), "sem loja vinculada");
            throw semAcesso();
        } else {
            throw new LojaObrigatoriaException(opcoes);
        }

        jdbc.sql("update usuario set tentativas_falhas = 0, bloqueado_ate = null where id = :id")
                .param("id", u.id()).update();
        SessaoService.SessaoCriada criada = sessoes.criar(u.id(), loja);
        auditoria.registrar(loja, u.id(), "LOGIN_SUCESSO", "USUARIO", u.id().toString(), null);
        return new Entrada(criada.token(), criada.expiraEm(), u.id(), loja);
    }

    public void sair(SessaoUsuario sessao) {
        sessoes.revogar(sessao.sessaoId());
        auditoria.registrar(sessao.lojaId(), sessao.usuarioId(), "LOGOUT", "SESSAO", sessao.sessaoId().toString(), null);
    }


    /**
     * Troca da própria senha. A senha atual errada conta para o bloqueio da conta, como no login; a resposta não é
     * 401 para o cliente não tratar como sessão expirada. A troca encerra as outras sessões do usuário.
     */
    public void trocarSenha(SessaoUsuario sessao, String senhaAtual, String novaSenha) {
        UsuarioLinha u = jdbc.sql("""
                select id, ativo, senha_hash, coalesce(bloqueado_ate > now(), false) as bloqueado
                from usuario where id = :id
                """).param("id", sessao.usuarioId()).query(UsuarioLinha.class).single();
        if (u.bloqueado() || !encoder.matches(senhaAtual, u.senhaHash())) {
            auditoria.registrar(sessao.lojaId(), u.id(), "SENHA_TROCA_NEGADA", "USUARIO", u.id().toString(),
                    u.bloqueado() ? "conta bloqueada" : "senha atual incorreta");
            if (!u.bloqueado()) {
                registrarFalha(u.id());
            }
            throw new NegocioException(HttpStatus.BAD_REQUEST, "SENHA_ATUAL_INCORRETA",
                    "Senha atual incorreta ou conta temporariamente bloqueada.");
        }
        Senhas.exigirValida(novaSenha);
        if (encoder.matches(novaSenha, u.senhaHash())) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "SENHA_IGUAL", "A nova senha deve ser diferente da atual.");
        }
        String hash = encoder.encode(novaSenha);
        tx.executeWithoutResult(s -> {
            jdbc.sql("update usuario set senha_hash = :h, tentativas_falhas = 0, bloqueado_ate = null where id = :id")
                    .param("h", hash).param("id", u.id()).update();
            sessoes.revogarTodasDoUsuario(u.id(), sessao.sessaoId());
            auditoria.registrar(sessao.lojaId(), u.id(), "SENHA_ALTERADA", "USUARIO", u.id().toString(), null);
        });
    }

    /**
     * Aprovação presencial de uma ação sensível (ex.: desconto) por outro usuário da mesma loja, que informa as
     * próprias credenciais. Falhas contam para o bloqueio da conta e ficam na auditoria, mesmo que a operação
     * chamadora seja desfeita; a resposta é a mesma para credencial errada, conta bloqueada ou sem a permissão.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, noRollbackFor = NegocioException.class)
    public UUID aprovar(UUID lojaId, String email, String senha, Permissao permissao) {
        UsuarioLinha u = email == null || senha == null ? null : jdbc.sql("""
                select id, ativo, senha_hash, coalesce(bloqueado_ate > now(), false) as bloqueado
                from usuario where lower(email) = lower(:email)
                """).param("email", email.trim()).query(UsuarioLinha.class).optional().orElse(null);
        if (u == null) {
            encoder.matches(senha == null ? "" : senha, hashFalso);
            auditoria.registrar(lojaId, null, "APROVACAO_FALHA", null, null, "credenciais inválidas");
            throw aprovacaoInvalida();
        }
        if (u.bloqueado()) {
            auditoria.registrar(lojaId, u.id(), "APROVACAO_BLOQUEADA", "USUARIO", u.id().toString(), "tentativa durante bloqueio");
            throw aprovacaoInvalida();
        }
        if (!u.ativo() || !encoder.matches(senha, u.senhaHash())) {
            registrarFalha(u.id());
            throw aprovacaoInvalida();
        }
        Boolean pode = jdbc.sql("""
                select exists (select 1 from vinculo_loja v join perfil_permissao pp on pp.perfil_id = v.perfil_id
                               where v.usuario_id = :u and v.loja_id = :l and v.ativo and pp.permissao = :p)
                """).param("u", u.id()).param("l", lojaId).param("p", permissao.name()).query(Boolean.class).single();
        if (!Boolean.TRUE.equals(pode)) {
            auditoria.registrar(lojaId, u.id(), "APROVACAO_NEGADA", "USUARIO", u.id().toString(), "sem a permissão " + permissao);
            throw aprovacaoInvalida();
        }
        jdbc.sql("update usuario set tentativas_falhas = 0, bloqueado_ate = null where id = :id").param("id", u.id()).update();
        return u.id();
    }

    private static NegocioException aprovacaoInvalida() {
        return new NegocioException(HttpStatus.FORBIDDEN, "APROVACAO_INVALIDA",
                "Aprovação recusada: credenciais inválidas, conta bloqueada ou sem permissão para aprovar.");
    }

    private void registrarFalha(UUID usuarioId) {
        Boolean bloqueou = jdbc.sql("""
                update usuario set
                    tentativas_falhas = case when tentativas_falhas + 1 >= :max then 0 else tentativas_falhas + 1 end,
                    bloqueado_ate = case when tentativas_falhas + 1 >= :max
                        then now() + (:min * interval '1 minute') else bloqueado_ate end
                where id = :id
                returning bloqueado_ate is not null and bloqueado_ate > now()
                """)
                .param("max", MAX_FALHAS).param("min", BLOQUEIO_MINUTOS).param("id", usuarioId)
                .query(Boolean.class).single();
        auditoria.registrar(null, usuarioId, Boolean.TRUE.equals(bloqueou) ? "LOGIN_BLOQUEIO_APLICADO" : "LOGIN_FALHA",
                "USUARIO", usuarioId.toString(), "credenciais inválidas");
    }

    private static NegocioException credenciaisInvalidas() {
        return new NegocioException(HttpStatus.UNAUTHORIZED, "CREDENCIAIS_INVALIDAS",
                "Credenciais inválidas ou conta temporariamente bloqueada.");
    }

    private static NegocioException semAcesso() {
        return new NegocioException(HttpStatus.FORBIDDEN, "ACESSO_NEGADO", "Usuário sem acesso à loja informada.");
    }
}
