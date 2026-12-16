package br.com.mercadinho.api.maquininha;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import br.com.mercadinho.api.acesso.PerfisPadrao;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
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
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** PDV-05 com o padrão da API (provedor desativado): não simula aprovação e o registro manual segue como antes. */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class MaquininhaDesativadaIntegracaoTest {

    static final String SENHA = "senha-de-teste-123";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired PerfisPadrao perfisPadrao;
    @Autowired ObjectMapper json;

    @Test
    void semProvedorHomologadoARotaRecusaECartaoManualContinuaFuncionando() throws Exception {
        UUID loja = UUID.randomUUID();
        jdbc.update("insert into loja (id, nome) values (?, ?)", loja, "Loja");
        perfisPadrao.garantir(loja);
        String token = entrar(criarUsuario(loja, PerfisPadrao.OPERADOR_CAIXA), loja);
        UUID produto = UUID.randomUUID();
        jdbc.update("insert into produto (id, loja_id, sku, descricao, unidade, preco_atual) values (?,?,?,?,?,?)",
                produto, loja, "SKU-" + produto, "Produto", "UN", new BigDecimal("10.00"));
        jdbc.update("insert into estoque_saldo (produto_id, loja_id, quantidade) values (?,?,?)", produto, loja, new BigDecimal("10"));
        String turno = json.readTree(mvc.perform(post("/api/v1/lojas/{l}/caixa/turnos", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"chaveOperacao\":\"t-1\",\"terminal\":\"PDV-1\",\"fundoInicial\":50.00}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).get("id").asText();

        mvc.perform(post("/api/v1/lojas/{l}/maquininha/transacoes", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"chaveOperacao\":\"c-1\",\"turnoId\":\"" + turno + "\",\"meio\":\"CARTAO_DEBITO\",\"valor\":10.00}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("MAQUININHA_NAO_CONFIGURADA"));
        assertThat(jdbc.queryForObject("select count(*) from cartao_transacao", Integer.class)).isZero();

        // o registro manual de cartão da venda (referência externa) segue valendo, sem exigir autorização extra
        mvc.perform(post("/api/v1/lojas/{l}/vendas", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"chaveOperacao\":\"v-1\",\"turnoId\":\"" + turno + "\",\"itens\":[{\"produtoId\":\"" + produto
                        + "\",\"quantidade\":1}],\"pagamentos\":[{\"meio\":\"CARTAO_DEBITO\",\"valor\":10.00,\"referenciaExterna\":\"NSU-1\"}]}"))
                .andExpect(status().isCreated());
    }

    String criarUsuario(UUID loja, String perfil) {
        UUID perfilId = jdbc.queryForObject("select id from perfil where loja_id = ? and nome = ?", UUID.class, loja, perfil);
        UUID id = UUID.randomUUID();
        String email = id + "@teste.local";
        jdbc.update("insert into usuario (id, nome, email, senha_hash) values (?,?,?,?)", id, "Teste", email, encoder.encode(SENHA));
        jdbc.update("insert into vinculo_loja (id, usuario_id, loja_id, perfil_id) values (?,?,?,?)", UUID.randomUUID(), id, loja, perfilId);
        return email;
    }

    String entrar(String email, UUID loja) throws Exception {
        String corpo = "{\"email\":\"" + email + "\",\"senha\":\"" + SENHA + "\",\"lojaId\":\"" + loja + "\"}";
        return json.readTree(mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content(corpo))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("token").asText();
    }
}
