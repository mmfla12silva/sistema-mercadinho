package br.com.mercadinho.api.acesso;

import br.com.mercadinho.api.auditoria.AuditoriaService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Usuários, perfis e auditoria da loja. Todas as rotas validam loja da sessão e permissão na API. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Acesso e perfis")
public class GestaoAcessoController {

    public record VincularUsuarioRequisicao(
            @Size(max = 120) String nome,
            @NotBlank @Email @Size(max = 254) String email,
            @Size(max = 72) String senhaInicial,
            @NotNull UUID perfilId) {
    }

    public record AlterarPerfilRequisicao(@NotNull UUID perfilId) {
    }

    public record RedefinirSenhaRequisicao(@NotBlank @Size(max = 200) String novaSenha) {
    }

    public record PerfilRequisicao(
            @NotBlank @Size(max = 60) String nome,
            @NotNull Set<Permissao> permissoes) {
    }

    public record PermissaoResposta(String codigo, String descricao) {
    }

    private final Acesso acesso;
    private final GestaoAcessoService gestao;
    private final AuditoriaService auditoria;

    public GestaoAcessoController(Acesso acesso, GestaoAcessoService gestao, AuditoriaService auditoria) {
        this.acesso = acesso;
        this.gestao = gestao;
        this.auditoria = auditoria;
    }

    @GetMapping("/permissoes")
    @Operation(summary = "Catálogo de permissões por ação")
    public List<PermissaoResposta> permissoes() {
        acesso.sessaoAtual();
        return Arrays.stream(Permissao.values()).map(p -> new PermissaoResposta(p.name(), p.descricao())).toList();
    }

    @GetMapping("/lojas/{lojaId}/usuarios")
    @Operation(summary = "Lista usuários vinculados à loja")
    public List<GestaoAcessoService.UsuarioLoja> usuarios(@PathVariable UUID lojaId) {
        acesso.exigir(lojaId, Permissao.USUARIO_GERENCIAR);
        return gestao.listarUsuarios(lojaId);
    }

    @PostMapping("/lojas/{lojaId}/usuarios")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Cria o usuário (ou vincula um existente) à loja com um perfil")
    public GestaoAcessoService.UsuarioLoja vincular(@PathVariable UUID lojaId, @Valid @RequestBody VincularUsuarioRequisicao req) {
        SessaoUsuario ator = acesso.exigir(lojaId, Permissao.USUARIO_GERENCIAR);
        return gestao.vincular(ator, req.nome(), req.email(), req.senhaInicial(), req.perfilId());
    }

    @PutMapping("/lojas/{lojaId}/usuarios/{usuarioId}/perfil")
    @Operation(summary = "Altera o perfil do usuário na loja")
    public GestaoAcessoService.UsuarioLoja alterarPerfil(@PathVariable UUID lojaId, @PathVariable UUID usuarioId,
                                                         @Valid @RequestBody AlterarPerfilRequisicao req) {
        SessaoUsuario ator = acesso.exigir(lojaId, Permissao.USUARIO_GERENCIAR);
        return gestao.alterarPerfil(ator, usuarioId, req.perfilId());
    }

    @PutMapping("/lojas/{lojaId}/usuarios/{usuarioId}/senha")
    @Operation(summary = "Redefine a senha de outro usuário da loja, desbloqueia a conta e encerra as sessões dele. "
            + "Não alcança quem tem permissões que o operador não tem, quem atua em outra loja (409 USUARIO_EM_OUTRA_LOJA) "
            + "nem o próprio operador (409 USE_TROCA_DE_SENHA). Auditado")
    public ResponseEntity<Void> redefinirSenha(@PathVariable UUID lojaId, @PathVariable UUID usuarioId,
                                               @Valid @RequestBody RedefinirSenhaRequisicao req) {
        SessaoUsuario ator = acesso.exigir(lojaId, Permissao.USUARIO_GERENCIAR);
        gestao.redefinirSenha(ator, usuarioId, req.novaSenha());
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/lojas/{lojaId}/usuarios/{usuarioId}")
    @Operation(summary = "Revoga o acesso do usuário à loja e encerra as sessões dele")
    public ResponseEntity<Void> revogar(@PathVariable UUID lojaId, @PathVariable UUID usuarioId) {
        SessaoUsuario ator = acesso.exigir(lojaId, Permissao.USUARIO_GERENCIAR);
        gestao.revogar(ator, usuarioId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/lojas/{lojaId}/perfis")
    @Operation(summary = "Lista perfis da loja com suas permissões")
    public List<GestaoAcessoService.PerfilLoja> perfis(@PathVariable UUID lojaId) {
        acesso.exigir(lojaId, Permissao.PERFIL_GERENCIAR);
        return gestao.listarPerfis(lojaId);
    }

    @PostMapping("/lojas/{lojaId}/perfis")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Cria perfil na loja")
    public GestaoAcessoService.PerfilLoja criarPerfil(@PathVariable UUID lojaId, @Valid @RequestBody PerfilRequisicao req) {
        SessaoUsuario ator = acesso.exigir(lojaId, Permissao.PERFIL_GERENCIAR);
        return gestao.criarPerfil(ator, req.nome(), req.permissoes());
    }

    @PutMapping("/lojas/{lojaId}/perfis/{perfilId}")
    @Operation(summary = "Configura nome e permissões de um perfil (o Administrador é protegido)")
    public GestaoAcessoService.PerfilLoja atualizarPerfil(@PathVariable UUID lojaId, @PathVariable UUID perfilId,
                                                          @Valid @RequestBody PerfilRequisicao req) {
        SessaoUsuario ator = acesso.exigir(lojaId, Permissao.PERFIL_GERENCIAR);
        return gestao.atualizarPerfil(ator, perfilId, req.nome(), req.permissoes());
    }

    @GetMapping("/lojas/{lojaId}/auditoria")
    @Operation(summary = "Consulta a trilha de auditoria da loja (mais recentes primeiro)",
            description = "Cada registro traz usuário, loja, horário e o identificador da requisição (X-Request-Id). "
                    + "Filtros opcionais: operadorId, acao, modulo (tipo do alvo: USUARIO, PERFIL, VENDA...), de (inclusive) e ate (exclusivo), em ISO-8601.")
    public List<AuditoriaService.Registro> auditoria(
            @PathVariable UUID lojaId,
            @RequestParam(defaultValue = "50") int limite,
            @RequestParam(defaultValue = "0") int deslocamento,
            @RequestParam(required = false) UUID operadorId,
            @RequestParam(required = false) String acao,
            @RequestParam(required = false) String modulo,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(
                    iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE_TIME) java.time.OffsetDateTime de,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(
                    iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE_TIME) java.time.OffsetDateTime ate) {
        acesso.exigir(lojaId, Permissao.AUDITORIA_CONSULTAR);
        String acaoFiltro = acao == null || acao.isBlank() ? null : acao.trim();
        String moduloFiltro = modulo == null || modulo.isBlank() ? null : modulo.trim();
        return auditoria.listar(lojaId, new AuditoriaService.Filtro(operadorId, acaoFiltro, moduloFiltro, de, ate),
                Math.max(1, Math.min(limite, 200)), deslocamento);
    }
}
