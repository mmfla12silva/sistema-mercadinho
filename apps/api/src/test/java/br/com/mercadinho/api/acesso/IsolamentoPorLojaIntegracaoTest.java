package br.com.mercadinho.api.acesso;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * SEC-01: varredura de TODAS as rotas por loja da API. Sem sessão, todas respondem 401; com a sessão de um
 * administrador de outra loja, nenhuma devolve sucesso, 404 ou erro de servidor (só 403, ou 400 quando o corpo
 * é validado antes da autorização) e as rotas de leitura respondem exatamente 403. Uma rota nova sem a checagem
 * de loja quebra este teste.
 */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class IsolamentoPorLojaIntegracaoTest {

    static final String SENHA = "senha-de-teste-123";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired PerfisPadrao perfisPadrao;
    @Autowired @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mapeamento;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper json;

    @Test
    void todaRotaPorLojaExigeSessaoENaoAtendeOutraLoja() throws Exception {
        UUID loja1 = novaLoja("Loja 1");
        UUID loja2 = novaLoja("Loja 2");
        String tokenLoja2 = entrar(criarAdmin(loja2), loja2);

        List<String> falhas = new ArrayList<>();
        int varridas = 0;
        int negadas = 0;
        for (Map.Entry<RequestMappingInfo, HandlerMethod> e : mapeamento.getHandlerMethods().entrySet()) {
            var padroes = e.getKey().getPathPatternsCondition().getPatternValues();
            for (String padrao : padroes) {
                if (!padrao.startsWith("/api/v1/lojas/{lojaId}")) {
                    continue;
                }
                for (var metodo : e.getKey().getMethodsCondition().getMethods()) {
                    varridas++;
                    String rotulo = metodo + " " + padrao;
                    var semSessao = requisicao(e.getValue(), metodo.asHttpMethod(), padrao, loja1);
                    int s1 = mvc.perform(semSessao).andReturn().getResponse().getStatus();
                    if (s1 != 401) {
                        falhas.add(rotulo + " sem sessão respondeu " + s1);
                    }
                    var outraLoja = requisicao(e.getValue(), metodo.asHttpMethod(), padrao, loja1)
                            .header("Authorization", "Bearer " + tokenLoja2);
                    int s2 = mvc.perform(outraLoja).andReturn().getResponse().getStatus();
                    boolean leitura = metodo.asHttpMethod() == HttpMethod.GET;
                    boolean ok = s2 == 403 || (!leitura && s2 == 400);
                    if (s2 == 403) {
                        negadas++;
                    }
                    if (!ok) {
                        falhas.add(rotulo + " com a sessão de outra loja respondeu " + s2);
                    }
                }
            }
        }
        assertThat(varridas).as("rotas por loja varridas").isGreaterThan(80);
        assertThat(falhas).as("rotas sem isolamento por loja").isEmpty();
        // a maior parte das rotas nega por autorização (403); o resto é validação de corpo antes da checagem
        assertThat(negadas).isGreaterThan(varridas / 2);
    }

    private MockHttpServletRequestBuilder requisicao(HandlerMethod h, HttpMethod metodo, String padrao, UUID loja) {
        String caminho = padrao;
        var nomes = new org.springframework.core.DefaultParameterNameDiscoverer();
        for (MethodParameter p : h.getMethodParameters()) {
            p.initParameterNameDiscovery(nomes);
            PathVariable pv = p.getParameterAnnotation(PathVariable.class);
            if (pv != null) {
                String nome = pv.name().isEmpty() ? pv.value() : pv.name();
                if (nome.isEmpty()) {
                    nome = p.getParameterName();
                }
                String valor = "lojaId".equals(nome) ? loja.toString()
                        : p.getParameterType() == UUID.class ? UUID.randomUUID().toString() : "1";
                caminho = caminho.replace("{" + nome + "}", valor);
            }
        }
        // variáveis de rota que o método não declara (ou com regex) ficam com valor simples
        caminho = caminho.replaceAll("\\{[^}]*}", "1");
        MockHttpServletRequestBuilder b = MockMvcRequestBuilders.request(metodo, caminho);
        for (MethodParameter p : h.getMethodParameters()) {
            p.initParameterNameDiscovery(nomes);
            RequestParam rp = p.getParameterAnnotation(RequestParam.class);
            if (rp != null && rp.required() && rp.defaultValue().equals(org.springframework.web.bind.annotation.ValueConstants.DEFAULT_NONE)) {
                String nome = rp.name().isEmpty() ? rp.value() : rp.name();
                if (nome.isEmpty()) {
                    nome = p.getParameterName();
                }
                Class<?> t = p.getParameterType();
                String valor = t == LocalDate.class ? "2026-01-01" : t == UUID.class ? UUID.randomUUID().toString()
                        : (t == int.class || t == long.class || Number.class.isAssignableFrom(t)) ? "1"
                        : (t == boolean.class || t == Boolean.class) ? "true" : "x";
                b.param(nome, valor);
            }
        }
        if (metodo != HttpMethod.GET && metodo != HttpMethod.DELETE) {
            b.contentType(MediaType.APPLICATION_JSON).content("{}");
        }
        return b;
    }

    UUID novaLoja(String nome) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into loja (id, nome) values (?, ?)", id, nome);
        perfisPadrao.garantir(id);
        return id;
    }

    String criarAdmin(UUID loja) {
        UUID perfilId = jdbc.queryForObject("select id from perfil where loja_id = ? and nome = ?", UUID.class, loja, PerfisPadrao.ADMINISTRADOR);
        UUID id = UUID.randomUUID();
        String email = id + "@teste.local";
        jdbc.update("insert into usuario (id, nome, email, senha_hash) values (?,?,?,?)", id, "Teste", email, encoder.encode(SENHA));
        jdbc.update("insert into vinculo_loja (id, usuario_id, loja_id, perfil_id) values (?,?,?,?)", UUID.randomUUID(), id, loja, perfilId);
        return email;
    }

    String entrar(String email, UUID loja) throws Exception {
        String corpo = "{\"email\":\"" + email + "\",\"senha\":\"" + SENHA + "\",\"lojaId\":\"" + loja + "\"}";
        String resp = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content(corpo))
                .andReturn().getResponse().getContentAsString();
        return json.readTree(resp).get("token").asText();
    }
}
