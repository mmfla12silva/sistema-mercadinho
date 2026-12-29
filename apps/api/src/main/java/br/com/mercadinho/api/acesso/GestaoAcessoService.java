package br.com.mercadinho.api.acesso;

import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.comum.NegocioException;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Administração de usuários, vínculos e perfis de uma loja. Toda mudança é auditada na mesma
 * transação e nenhuma operação deixa a loja sem administrador. O operador só concede permissões que ele mesmo possui.
 */
@Service
public class GestaoAcessoService {

    public record UsuarioLoja(UUID id, String nome, String email, UUID perfilId, String perfilNome, boolean ativo) {
    }

    public record PerfilLoja(UUID id, String nome, boolean padrao, boolean protegido, List<Permissao> permissoes) {
    }

    private record PerfilLinha(UUID id, String nome, boolean padrao, boolean protegido) {
    }

    private final JdbcClient jdbc;
    private final PasswordEncoder encoder;
    private final SessaoService sessoes;
    private final AuditoriaService auditoria;
    private final Acesso acesso;

    public GestaoAcessoService(JdbcClient jdbc, PasswordEncoder encoder, SessaoService sessoes,
                               AuditoriaService auditoria, Acesso acesso) {
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.sessoes = sessoes;
        this.auditoria = auditoria;
        this.acesso = acesso;
    }

    // ---------- usuários ----------

    @Transactional(readOnly = true)
    public List<UsuarioLoja> listarUsuarios(UUID lojaId) {
        return jdbc.sql("""
                select u.id, u.nome, u.email, p.id as perfil_id, p.nome as perfil_nome, (v.ativo and u.ativo) as ativo
                from vinculo_loja v join usuario u on u.id = v.usuario_id join perfil p on p.id = v.perfil_id
                where v.loja_id = :loja order by lower(u.nome), u.id
                """).param("loja", lojaId).query(UsuarioLoja.class).list();
    }

    /** Cria o usuário (com senha inicial) ou vincula um já existente à loja, com o perfil informado. */
    @Transactional
    public UsuarioLoja vincular(SessaoUsuario ator, String nome, String email, String senhaInicial, UUID perfilId) {
        UUID lojaId = ator.lojaId();
        travarLoja(lojaId);
        PerfilLinha perfil = buscarPerfil(lojaId, perfilId);
        exigirPodeConceder(ator, sessoes.permissoesDoPerfil(perfil.id()), "vincular");

        String emailNorm = email.trim().toLowerCase(Locale.ROOT);
        UUID usuarioId = jdbc.sql("select id from usuario where lower(email) = :e")
                .param("e", emailNorm).query(UUID.class).optional().orElse(null);
        if (usuarioId == null) {
            if (nome == null || nome.isBlank()) {
                throw invalido("NOME_OBRIGATORIO", "Informe o nome do novo usuário.");
            }
            if (senhaInicial == null || senhaInicial.length() < 10 || senhaInicial.length() > 72) {
                throw invalido("SENHA_INVALIDA", "A senha inicial deve ter entre 10 e 72 caracteres.");
            }
            usuarioId = UUID.randomUUID();
            jdbc.sql("insert into usuario (id, nome, email, senha_hash) values (:id, :nome, :email, :hash)")
                    .param("id", usuarioId).param("nome", nome.trim()).param("email", emailNorm)
                    .param("hash", encoder.encode(senhaInicial)).update();
        }

        Boolean ativo = jdbc.sql("select ativo from vinculo_loja where usuario_id = :u and loja_id = :l")
                .param("u", usuarioId).param("l", lojaId).query(Boolean.class).optional().orElse(null);
        if (ativo == null) {
            jdbc.sql("insert into vinculo_loja (id, usuario_id, loja_id, perfil_id) values (:id, :u, :l, :p)")
                    .param("id", UUID.randomUUID()).param("u", usuarioId).param("l", lojaId).param("p", perfilId).update();
        } else if (ativo) {
            throw new NegocioException(HttpStatus.CONFLICT, "USUARIO_JA_VINCULADO", "O usuário já está vinculado à loja.");
        } else {
            jdbc.sql("update vinculo_loja set ativo = true, revogado_em = null, perfil_id = :p where usuario_id = :u and loja_id = :l")
                    .param("p", perfilId).param("u", usuarioId).param("l", lojaId).update();
        }
        auditoria.registrar(lojaId, ator.usuarioId(), "USUARIO_VINCULADO", "USUARIO", usuarioId.toString(),
                "perfil=" + perfil.nome());
        return buscarUsuario(lojaId, usuarioId);
    }

    @Transactional
    public UsuarioLoja alterarPerfil(SessaoUsuario ator, UUID usuarioId, UUID novoPerfilId) {
        UUID lojaId = ator.lojaId();
        travarLoja(lojaId);
        UsuarioLoja atual = vinculoAtivo(lojaId, usuarioId);
        PerfilLinha novo = buscarPerfil(lojaId, novoPerfilId);
        exigirPodeConceder(ator, sessoes.permissoesDoPerfil(atual.perfilId()), "alterar");
        exigirPodeConceder(ator, sessoes.permissoesDoPerfil(novo.id()), "conceder");
        jdbc.sql("update vinculo_loja set perfil_id = :p where usuario_id = :u and loja_id = :l")
                .param("p", novoPerfilId).param("u", usuarioId).param("l", lojaId).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "VINCULO_PERFIL_ALTERADO", "USUARIO", usuarioId.toString(),
                "de=" + atual.perfilNome() + " para=" + novo.nome());
        exigirAdministrador(lojaId);
        return buscarUsuario(lojaId, usuarioId);
    }

    /** Revoga o acesso do usuário à loja e encerra as sessões dele nela. */
    @Transactional
    public void revogar(SessaoUsuario ator, UUID usuarioId) {
        UUID lojaId = ator.lojaId();
        travarLoja(lojaId);
        UsuarioLoja atual = vinculoAtivo(lojaId, usuarioId);
        exigirPodeConceder(ator, sessoes.permissoesDoPerfil(atual.perfilId()), "revogar");
        jdbc.sql("update vinculo_loja set ativo = false, revogado_em = now() where usuario_id = :u and loja_id = :l")
                .param("u", usuarioId).param("l", lojaId).update();
        sessoes.revogarDoUsuarioNaLoja(usuarioId, lojaId);
        auditoria.registrar(lojaId, ator.usuarioId(), "ACESSO_REVOGADO", "USUARIO", usuarioId.toString(),
                "perfil anterior=" + atual.perfilNome());
        exigirAdministrador(lojaId);
    }

    /** A senha é global: só redefine quem atua apenas nesta loja, para uma loja não tomar a conta usada em outra. */
    @Transactional
    public void redefinirSenha(SessaoUsuario ator, UUID usuarioId, String novaSenha) {
        UUID lojaId = ator.lojaId();
        travarLoja(lojaId);
        UsuarioLoja atual = vinculoAtivo(lojaId, usuarioId);
        if (usuarioId.equals(ator.usuarioId())) {
            throw new NegocioException(HttpStatus.CONFLICT, "USE_TROCA_DE_SENHA",
                    "Para a sua própria senha, use a troca de senha, que pede a senha atual.");
        }
        exigirPodeConceder(ator, sessoes.permissoesDoPerfil(atual.perfilId()), "redefinir senha de quem tem");
        Boolean outraLoja = jdbc.sql("select exists (select 1 from vinculo_loja where usuario_id = :u and ativo and loja_id <> :l)")
                .param("u", usuarioId).param("l", lojaId).query(Boolean.class).single();
        if (Boolean.TRUE.equals(outraLoja)) {
            throw new NegocioException(HttpStatus.CONFLICT, "USUARIO_EM_OUTRA_LOJA",
                    "O usuário também atua em outra loja: só ele pode trocar a própria senha.");
        }
        Senhas.exigirValida(novaSenha);
        jdbc.sql("update usuario set senha_hash = :h, tentativas_falhas = 0, bloqueado_ate = null where id = :id")
                .param("h", encoder.encode(novaSenha)).param("id", usuarioId).update();
        sessoes.revogarTodasDoUsuario(usuarioId, null);
        auditoria.registrar(lojaId, ator.usuarioId(), "SENHA_REDEFINIDA", "USUARIO", usuarioId.toString(), null);
    }

    // ---------- perfis ----------

    @Transactional(readOnly = true)
    public List<PerfilLoja> listarPerfis(UUID lojaId) {
        return jdbc.sql("select id, nome, padrao, protegido from perfil where loja_id = :l order by padrao desc, lower(nome)")
                .param("l", lojaId).query(PerfilLinha.class).list().stream()
                .map(p -> new PerfilLoja(p.id(), p.nome(), p.padrao(), p.protegido(), ordenadas(sessoes.permissoesDoPerfil(p.id()))))
                .toList();
    }

    @Transactional
    public PerfilLoja criarPerfil(SessaoUsuario ator, String nome, Set<Permissao> permissoes) {
        UUID lojaId = ator.lojaId();
        travarLoja(lojaId);
        exigirPodeConceder(ator, permissoes, "conceder");
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("insert into perfil (id, loja_id, nome) values (:id, :l, :nome)")
                    .param("id", id).param("l", lojaId).param("nome", nome.trim()).update();
        } catch (DuplicateKeyException e) {
            throw new NegocioException(HttpStatus.CONFLICT, "PERFIL_DUPLICADO", "Já existe um perfil com esse nome na loja.");
        }
        gravarPermissoes(id, permissoes);
        auditoria.registrar(lojaId, ator.usuarioId(), "PERFIL_CRIADO", "PERFIL", id.toString(),
                "nome=" + nome.trim() + " permissoes=" + ordenadas(permissoes));
        return new PerfilLoja(id, nome.trim(), false, false, ordenadas(permissoes));
    }

    @Transactional
    public PerfilLoja atualizarPerfil(SessaoUsuario ator, UUID perfilId, String nome, Set<Permissao> permissoes) {
        UUID lojaId = ator.lojaId();
        travarLoja(lojaId);
        PerfilLinha perfil = buscarPerfil(lojaId, perfilId);
        if (perfil.protegido()) {
            throw new NegocioException(HttpStatus.CONFLICT, "PERFIL_PROTEGIDO", "O perfil Administrador não pode ser alterado.");
        }
        exigirPodeConceder(ator, permissoes, "conceder");
        Set<Permissao> antes = sessoes.permissoesDoPerfil(perfilId);
        try {
            jdbc.sql("update perfil set nome = :nome where id = :id and loja_id = :l")
                    .param("nome", nome.trim()).param("id", perfilId).param("l", lojaId).update();
        } catch (DuplicateKeyException e) {
            throw new NegocioException(HttpStatus.CONFLICT, "PERFIL_DUPLICADO", "Já existe um perfil com esse nome na loja.");
        }
        jdbc.sql("delete from perfil_permissao where perfil_id = :p").param("p", perfilId).update();
        gravarPermissoes(perfilId, permissoes);
        auditoria.registrar(lojaId, ator.usuarioId(), "PERFIL_ALTERADO", "PERFIL", perfilId.toString(),
                "nome=" + nome.trim() + " antes=" + ordenadas(antes) + " depois=" + ordenadas(permissoes));
        exigirAdministrador(lojaId);
        return new PerfilLoja(perfilId, nome.trim(), perfil.padrao(), false, ordenadas(permissoes));
    }

    // ---------- apoio ----------

    /** Serializa as mudanças de acesso da loja (evita corrida na regra do último administrador). */
    private void travarLoja(UUID lojaId) {
        jdbc.sql("select id from loja where id = :id for update").param("id", lojaId).query(UUID.class).single();
    }

    private void exigirAdministrador(UUID lojaId) {
        Integer total = jdbc.sql("""
                select count(*) from vinculo_loja v
                join usuario u on u.id = v.usuario_id and u.ativo
                join perfil_permissao pp on pp.perfil_id = v.perfil_id and pp.permissao = 'USUARIO_GERENCIAR'
                where v.loja_id = :l and v.ativo
                """).param("l", lojaId).query(Integer.class).single();
        if (total == null || total < 1) {
            throw new NegocioException(HttpStatus.CONFLICT, "ULTIMO_ADMINISTRADOR",
                    "A loja precisa manter ao menos um administrador ativo.");
        }
    }

    private void exigirPodeConceder(SessaoUsuario ator, Set<Permissao> permissoes, String verbo) {
        if (!ator.permissoes().containsAll(permissoes)) {
            throw acesso.negar(ator, "ACESSO_NEGADO", "tentou " + verbo + " permissões que não possui: "
                    + ordenadas(permissoes.stream().filter(p -> !ator.permissoes().contains(p))
                    .collect(Collectors.toCollection(() -> EnumSet.noneOf(Permissao.class)))));
        }
    }

    private PerfilLinha buscarPerfil(UUID lojaId, UUID perfilId) {
        return jdbc.sql("select id, nome, padrao, protegido from perfil where id = :id and loja_id = :l")
                .param("id", perfilId).param("l", lojaId).query(PerfilLinha.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "PERFIL_NAO_ENCONTRADO", "Perfil não encontrado nesta loja."));
    }

    private UsuarioLoja vinculoAtivo(UUID lojaId, UUID usuarioId) {
        return listarUsuarios(lojaId).stream()
                .filter(u -> u.id().equals(usuarioId) && u.ativo()).findFirst()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "USUARIO_NAO_ENCONTRADO", "Usuário não encontrado nesta loja."));
    }

    private UsuarioLoja buscarUsuario(UUID lojaId, UUID usuarioId) {
        return listarUsuarios(lojaId).stream().filter(u -> u.id().equals(usuarioId)).findFirst().orElseThrow();
    }

    private void gravarPermissoes(UUID perfilId, Set<Permissao> permissoes) {
        permissoes.forEach(p -> jdbc.sql("insert into perfil_permissao (perfil_id, permissao) values (:p, :perm)")
                .param("p", perfilId).param("perm", p.name()).update());
    }

    private static List<Permissao> ordenadas(Set<Permissao> permissoes) {
        return permissoes.stream().sorted(Comparator.comparing(Enum::name)).toList();
    }

    private static NegocioException invalido(String codigo, String mensagem) {
        return new NegocioException(HttpStatus.BAD_REQUEST, codigo, mensagem);
    }
}
