package br.com.mercadinho.api.acesso;

import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.comum.NegocioException;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * Ponto único de autorização da API: valida a loja da sessão e a permissão da ação.
 * Menus e botões dos clientes apenas refletem o que esta verificação decide.
 */
@Component
public class Acesso {

    private final AuditoriaService auditoria;

    public Acesso(AuditoriaService auditoria) {
        this.auditoria = auditoria;
    }

    public SessaoUsuario sessaoAtual() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof SessaoUsuario s)) {
            throw new NegocioException(HttpStatus.UNAUTHORIZED, "NAO_AUTENTICADO", "Sessão ausente, expirada ou revogada. Entre novamente.");
        }
        return s;
    }

    /** Exige que a requisição seja da loja da sessão e que o perfil atual tenha a permissão. */
    public SessaoUsuario exigir(UUID lojaId, Permissao permissao) {
        SessaoUsuario sessao = sessaoAtual();
        if (!sessao.lojaId().equals(lojaId)) {
            throw negar(sessao, "ACESSO_OUTRA_LOJA", "loja solicitada=" + lojaId + " permissao=" + permissao);
        }
        if (!sessao.permissoes().contains(permissao)) {
            throw negar(sessao, "ACESSO_NEGADO", "permissao exigida=" + permissao);
        }
        return sessao;
    }

    /** Como {@link #exigir}, mas basta o perfil ter qualquer uma das permissões (ex.: consulta de catálogo). */
    public SessaoUsuario exigirAlguma(UUID lojaId, java.util.Set<Permissao> permissoes) {
        SessaoUsuario sessao = sessaoAtual();
        if (!sessao.lojaId().equals(lojaId)) {
            throw negar(sessao, "ACESSO_OUTRA_LOJA", "loja solicitada=" + lojaId);
        }
        if (permissoes.stream().noneMatch(sessao.permissoes()::contains)) {
            throw negar(sessao, "ACESSO_NEGADO", "permissoes exigidas=" + permissoes);
        }
        return sessao;
    }

    /** Registra a negativa na auditoria e devolve a exceção 403 (mensagem genérica, sem detalhes internos). */
    public NegocioException negar(SessaoUsuario sessao, String acao, String detalhe) {
        auditoria.registrar(sessao.lojaId(), sessao.usuarioId(), acao, "SESSAO", sessao.sessaoId().toString(), detalhe);
        return new NegocioException(HttpStatus.FORBIDDEN, "ACESSO_NEGADO", "Você não tem permissão para esta operação.");
    }
}
