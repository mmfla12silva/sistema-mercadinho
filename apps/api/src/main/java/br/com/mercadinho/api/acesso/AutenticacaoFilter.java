package br.com.mercadinho.api.acesso;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/** Autentica o token Bearer contra a sessão no banco. Token ausente ou inválido segue sem autenticação (401). */
class AutenticacaoFilter extends OncePerRequestFilter {

    private static final String PREFIXO = "Bearer ";

    private final SessaoService sessoes;

    AutenticacaoFilter(SessaoService sessoes) {
        this.sessoes = sessoes;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String cabecalho = request.getHeader("Authorization");
        if (cabecalho != null && cabecalho.startsWith(PREFIXO)) {
            String token = cabecalho.substring(PREFIXO.length()).trim();
            if (!token.isEmpty() && token.length() <= 200) {
                sessoes.validar(token).ifPresent(sessao -> SecurityContextHolder.getContext()
                        .setAuthentication(new UsernamePasswordAuthenticationToken(sessao, null, List.of())));
            }
        }
        chain.doFilter(request, response);
    }
}
