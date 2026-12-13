package br.com.mercadinho.api.comum;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Correlaciona cada requisição: aceita {@code X-Request-Id} do cliente (se for um identificador seguro) ou gera um,
 * coloca no MDC (aparece em todo log da requisição e na auditoria) e devolve no cabeçalho da resposta.
 * Registra uma linha de acesso por requisição com método, rota, status e duração. Nunca registra query string,
 * corpo, cabeçalhos de autorização nem dados pessoais (documentos na rota são mascarados).
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequisicaoLogFilter extends OncePerRequestFilter {

    public static final String CABECALHO = "X-Request-Id";
    public static final String MDC_REQUISICAO = "requisicaoId";
    public static final String MDC_LOJA = "lojaId";
    public static final String MDC_USUARIO = "usuarioId";

    private static final Pattern ID_SEGURO = Pattern.compile("[A-Za-z0-9._-]{8,64}");
    private static final Logger ACESSO = LoggerFactory.getLogger("mercadinho.acesso");

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    private static final Pattern SEGMENTO_NUMERICO = Pattern.compile("[0-9.\\-]{11,}");

    /**
     * A rota vai ao log sem dados pessoais: o segmento depois de {@code /documento/} (CPF ou CNPJ) e qualquer segmento
     * só de dígitos com 11 ou mais caracteres (documento digitado em outra rota, com ou sem pontuação) viram {@code ***}.
     */
    static String rotaSegura(String uri) {
        String[] partes = uri.split("/", -1);
        for (int i = 0; i < partes.length; i++) {
            boolean depoisDeDocumento = i > 0 && "documento".equals(partes[i - 1]);
            if (depoisDeDocumento || SEGMENTO_NUMERICO.matcher(partes[i]).matches()) {
                partes[i] = "***";
            }
        }
        return String.join("/", partes);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String recebido = request.getHeader(CABECALHO);
        String id = recebido != null && ID_SEGURO.matcher(recebido).matches() ? recebido : UUID.randomUUID().toString();
        MDC.put(MDC_REQUISICAO, id);
        response.setHeader(CABECALHO, id);
        long inicio = System.nanoTime();
        try {
            chain.doFilter(request, response);
        } finally {
            long ms = (System.nanoTime() - inicio) / 1_000_000;
            String rota = rotaSegura(request.getRequestURI());
            if (!rota.startsWith("/actuator/health")) { // sondas de saúde não poluem o log
                ACESSO.info("{} {} -> {} ({} ms)", request.getMethod(), rota, response.getStatus(), ms);
            }
            MDC.remove(MDC_REQUISICAO);
            MDC.remove(MDC_LOJA);
            MDC.remove(MDC_USUARIO);
        }
    }
}
