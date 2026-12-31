package br.com.mercadinho.api.acesso;

import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.comum.NegocioException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Autenticação")
public class AuthController {

    public record LoginRequisicao(
            @NotBlank @Size(max = 254) String email,
            @NotBlank @Size(max = 200) String senha,
            UUID lojaId) {
    }

    public record TrocaSenhaRequisicao(
            @NotBlank @Size(max = 200) String senhaAtual,
            @NotBlank @Size(max = 200) String novaSenha) {
    }

    public record UsuarioResumo(UUID id, String nome, String email) {
    }

    public record LojaResumo(UUID id, String nome, String fuso) {
    }

    public record PerfilResumo(UUID id, String nome) {
    }

    public record SessaoResposta(UsuarioResumo usuario, LojaResumo loja, PerfilResumo perfil, List<String> permissoes) {
    }

    public record LoginResposta(String token, OffsetDateTime expiraEm, SessaoResposta sessao) {
    }

    private final LoginService login;
    private final Acesso acesso;
    private final JdbcClient jdbc;
    private final SessaoService sessoes;

    private final LimiteLoginOrigem limite;
    private final OrigemRequisicao origem;
    private final AuditoriaService auditoria;

    public AuthController(LoginService login, Acesso acesso, JdbcClient jdbc, SessaoService sessoes,
                          LimiteLoginOrigem limite, OrigemRequisicao origem, AuditoriaService auditoria) {
        this.limite = limite;
        this.origem = origem;
        this.auditoria = auditoria;
        this.sessoes = sessoes;
        this.login = login;
        this.acesso = acesso;
        this.jdbc = jdbc;
    }

    @PostMapping("/login")
    @Operation(summary = "Login inicial (exige API online); devolve o token Bearer da sessão. 429 MUITAS_TENTATIVAS "
            + "(com Retry-After) quando o endereço acumula falhas demais")
    public LoginResposta entrar(@Valid @RequestBody LoginRequisicao req, HttpServletRequest pedido) {
        LoginService.Entrada e = entrarLimitandoOrigem(req, origem.de(pedido));
        return new LoginResposta(e.token(), e.expiraEm(), descrever(sessoes.validar(e.token()).orElseThrow()));
    }

    /** Só credencial recusada conta para o limite; login certo ou outra resposta devolve a reserva. */
    private LoginService.Entrada entrarLimitandoOrigem(LoginRequisicao req, String endereco) {
        try {
            limite.reservar(endereco);
        } catch (MuitasTentativasException e) {
            if (e.primeira()) {
                auditoria.registrar(null, null, "LOGIN_ORIGEM_BLOQUEADA", "ORIGEM", endereco, "falhas demais");
            }
            throw e;
        }
        boolean falhou = false;
        try {
            return login.entrar(req.email(), req.senha(), req.lojaId());
        } catch (NegocioException e) {
            falhou = "CREDENCIAIS_INVALIDAS".equals(e.codigo());
            throw e;
        } finally {
            if (!falhou) {
                limite.devolver(endereco);
            }
        }
    }

    @GetMapping("/sessao")
    @Operation(summary = "Revalida a sessão (reconexão) e devolve usuário, loja, perfil e permissões atuais")
    public SessaoResposta sessao() {
        return descrever(acesso.sessaoAtual());
    }

    @PostMapping("/senha")
    @Operation(summary = "Troca a própria senha (10 a 72 caracteres) informando a atual; encerra as outras sessões do "
            + "usuário. 400 SENHA_ATUAL_INCORRETA (conta para o bloqueio), SENHA_INVALIDA ou SENHA_IGUAL. Auditado")
    public ResponseEntity<Void> trocarSenha(@Valid @RequestBody TrocaSenhaRequisicao req) {
        login.trocarSenha(acesso.sessaoAtual(), req.senhaAtual(), req.novaSenha());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/logout")
    @Operation(summary = "Encerra a sessão atual")
    public ResponseEntity<Void> sair() {
        login.sair(acesso.sessaoAtual());
        return ResponseEntity.noContent().build();
    }

    private SessaoResposta descrever(SessaoUsuario s) {
        UsuarioResumo usuario = jdbc.sql("select id, nome, email from usuario where id = :id")
                .param("id", s.usuarioId()).query(UsuarioResumo.class).single();
        LojaResumo loja = jdbc.sql("select id, nome, fuso from loja where id = :id")
                .param("id", s.lojaId()).query(LojaResumo.class).single();
        List<String> permissoes = s.permissoes().stream().map(Enum::name).sorted().toList();
        return new SessaoResposta(usuario, loja, new PerfilResumo(s.perfilId(), s.perfilNome()), permissoes);
    }
}
