package br.com.mercadinho.api.comum;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Erros que o contêiner web redireciona para {@code /error}. Precisa de servidor real: o MockMvc não faz o
 * redirecionamento e por isso não reproduz o defeito (erro qualquer chegando ao cliente como 401). Dados sintéticos.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "mercadinho.bootstrap.admin-email=admin@erros.test",
        "mercadinho.bootstrap.admin-senha=senha-de-teste-123"
})
class ErrosHttpIntegracaoTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @LocalServerPort int porta;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;

    private final HttpClient http = HttpClient.newHttpClient();
    private String token;
    private String loja;

    @BeforeEach
    void entrar() throws Exception {
        HttpResponse<String> resposta = chamar("POST", "/api/v1/auth/login", null, "application/json",
                "{\"email\":\"admin@erros.test\",\"senha\":\"senha-de-teste-123\"}");
        JsonNode corpo = json.readTree(resposta.body());
        token = corpo.get("token").asText();
        loja = corpo.at("/sessao/loja/id").asText();
    }

    @Test
    void rotaInexistenteResponde404EMantemASessao() throws Exception {
        conferirErro(chamar("GET", "/api/v1/lojas/" + loja + "/nao-existe", token, null, null), 404, "ROTA_NAO_ENCONTRADA");
        conferirSessaoValida();
    }

    @Test
    void metodoNaoPermitidoResponde405() throws Exception {
        conferirErro(chamar("DELETE", "/api/v1/lojas/" + loja + "/produtos", token, null, null), 405, "METODO_NAO_PERMITIDO");
        conferirSessaoValida();
    }

    @Test
    void tipoDeConteudoNaoSuportadoResponde415() throws Exception {
        conferirErro(chamar("POST", "/api/v1/lojas/" + loja + "/produtos", token, "text/plain", "x"), 415,
                "TIPO_NAO_SUPORTADO");
        conferirSessaoValida();
    }

    @Test
    void falhaInternaResponde500SemDetalhesEMantemASessao() throws Exception {
        jdbc.execute("alter table fornecedor rename to fornecedor_indisponivel");
        try {
            HttpResponse<String> resposta = chamar("GET", "/api/v1/lojas/" + loja + "/fornecedores", token, null, null);
            conferirErro(resposta, 500, "ERRO_INTERNO");
            assertThat(resposta.body()).doesNotContainIgnoringCase("fornecedor").doesNotContain("Exception");
        } finally {
            jdbc.execute("alter table fornecedor_indisponivel rename to fornecedor");
        }
        conferirSessaoValida();
    }

    @Test
    void semSessaoValidaContinua401() throws Exception {
        for (String invalido : new String[] {null, "token-que-nao-existe"}) {
            conferirErro(chamar("GET", "/api/v1/lojas/" + loja + "/produtos", invalido, null, null), 401, "NAO_AUTENTICADO");
            conferirErro(chamar("GET", "/api/v1/lojas/" + loja + "/nao-existe", invalido, null, null), 401,
                    "NAO_AUTENTICADO");
            conferirErro(chamar("GET", "/error", invalido, null, null), 401, "NAO_AUTENTICADO");
        }
    }

    private void conferirErro(HttpResponse<String> resposta, int status, String codigo) throws IOException {
        assertThat(resposta.statusCode()).isEqualTo(status);
        JsonNode corpo = json.readTree(resposta.body());
        assertThat(corpo.path("codigo").asText()).isEqualTo(codigo);
        assertThat(corpo.path("mensagem").asText()).isNotBlank();
    }

    private void conferirSessaoValida() throws Exception {
        assertThat(chamar("GET", "/api/v1/auth/sessao", token, null, null).statusCode()).isEqualTo(200);
    }

    private HttpResponse<String> chamar(String metodo, String caminho, String bearer, String tipo, String corpo)
            throws IOException, InterruptedException {
        HttpRequest.Builder pedido = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + porta + caminho))
                .method(metodo, corpo == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(corpo));
        if (bearer != null) {
            pedido.header("Authorization", "Bearer " + bearer);
        }
        if (tipo != null) {
            pedido.header("Content-Type", tipo);
        }
        return http.send(pedido.build(), HttpResponse.BodyHandlers.ofString());
    }
}
