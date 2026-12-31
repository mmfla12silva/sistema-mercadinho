package br.com.mercadinho.api.acesso;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Limite de falhas de login por origem (MERC-REV-013). Dados sintéticos; cada teste usa endereços próprios. */
@Testcontainers
@SpringBootTest(properties = {
        "mercadinho.seguranca.login-origem.max-falhas=3",
        "mercadinho.seguranca.proxy-confiavel=10.0.0.9"})
@AutoConfigureMockMvc
class LimiteLoginOrigemIntegracaoTest {

    static final String SENHA = "senha-de-teste-123";
    static final String PROXY = "10.0.0.9";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired PerfisPadrao perfisPadrao;

    @Test
    void origemComMuitasFalhasRecebe429MesmoComSenhaCertaEOutraOrigemSegue() throws Exception {
        String email = novoUsuario();
        falhar("10.1.0.1", null, 3);

        login("10.1.0.1", null, email, SENHA)
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.codigo").value("MUITAS_TENTATIVAS"));
        login("10.1.0.1", null, email, SENHA).andExpect(status().isTooManyRequests());
        login("10.1.0.2", null, email, SENHA).andExpect(status().isOk());

        // um único registro por bloqueio, para a auditoria não ser inundada
        assertThat(jdbc.queryForObject(
                "select count(*) from auditoria where acao = 'LOGIN_ORIGEM_BLOQUEADA' and alvo_id = '10.1.0.1'",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void tentativaBloqueadaPelaOrigemNaoContaContraAConta() throws Exception {
        String email = novoUsuario();
        falhar("10.2.0.1", null, 3);
        for (int i = 0; i < 6; i++) {
            login("10.2.0.1", null, email, "errada").andExpect(status().isTooManyRequests());
        }
        login("10.2.0.2", null, email, SENHA).andExpect(status().isOk());
    }

    @Test
    void loginCertoNaoContaENaoZeraAsFalhas() throws Exception {
        String email = novoUsuario();
        falhar("10.3.0.1", null, 2);
        for (int i = 0; i < 5; i++) {
            login("10.3.0.1", null, email, SENHA).andExpect(status().isOk());
        }
        falhar("10.3.0.1", null, 1);
        login("10.3.0.1", null, email, SENHA).andExpect(status().isTooManyRequests());
    }

    @Test
    void atrasDoProxyConfiavelAOrigemEOEnderecoInformadoPorEle() throws Exception {
        String email = novoUsuario();
        falhar(PROXY, "192.168.0.10", 3);
        login(PROXY, "192.168.0.10", email, SENHA).andExpect(status().isTooManyRequests());
        login(PROXY, "192.168.0.11", email, SENHA).andExpect(status().isOk());
    }

    @Test
    void cabecalhoDeQuemNaoEOProxyEIgnorado() throws Exception {
        String email = novoUsuario();
        for (int i = 0; i < 3; i++) {
            login("10.4.0.1", "192.168.9." + i, "ninguem" + i + "@teste.local", "errada").andExpect(status().isUnauthorized());
        }
        login("10.4.0.1", "192.168.9.99", email, SENHA).andExpect(status().isTooManyRequests());
    }

    private void falhar(String remoto, String real, int vezes) throws Exception {
        for (int i = 0; i < vezes; i++) {
            login(remoto, real, "ninguem" + i + "@teste.local", "errada").andExpect(status().isUnauthorized());
        }
    }

    private ResultActions login(String remoto, String real, String email, String senha) throws Exception {
        var pedido = post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"senha\":\"" + senha + "\"}")
                .with(r -> {
                    r.setRemoteAddr(remoto);
                    return r;
                });
        if (real != null) {
            pedido.header("X-Real-IP", real);
        }
        return mvc.perform(pedido);
    }

    private String novoUsuario() {
        UUID loja = UUID.randomUUID();
        jdbc.update("insert into loja (id, nome) values (?, ?)", loja, "Loja " + loja);
        perfisPadrao.garantir(loja);
        UUID perfil = jdbc.queryForObject("select id from perfil where loja_id = ? and nome = ?", UUID.class, loja,
                PerfisPadrao.OPERADOR_CAIXA);
        UUID id = UUID.randomUUID();
        String email = id + "@teste.local";
        jdbc.update("insert into usuario (id, nome, email, senha_hash) values (?,?,?,?)", id, "Teste", email, encoder.encode(SENHA));
        jdbc.update("insert into vinculo_loja (id, usuario_id, loja_id, perfil_id) values (?,?,?,?)", UUID.randomUUID(), id,
                loja, perfil);
        return email;
    }
}
