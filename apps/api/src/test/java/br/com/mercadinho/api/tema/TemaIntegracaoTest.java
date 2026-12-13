package br.com.mercadinho.api.tema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import br.com.mercadinho.api.acesso.PerfisPadrao;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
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

/** UX-02: tema por loja. Dados sintéticos; PostgreSQL isolado com as migrações Flyway reais. */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class TemaIntegracaoTest {

    static final String SENHA = "senha-de-teste-123";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired PerfisPadrao perfisPadrao;
    @Autowired ObjectMapper json;

    UUID loja1;
    UUID loja2;
    String admin;
    String caixa;
    String estoquista;
    String adminOutraLoja;

    @BeforeEach
    void cenario() throws Exception {
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
        admin = entrar(criarUsuario(loja1, PerfisPadrao.ADMINISTRADOR), loja1);
        caixa = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        estoquista = entrar(criarUsuario(loja1, PerfisPadrao.ESTOQUISTA), loja1);
        adminOutraLoja = entrar(criarUsuario(loja2, PerfisPadrao.ADMINISTRADOR), loja2);
    }

    @Test
    void lojaSemTemaGravadoUsaOPadraoETodoUsuarioDaLojaConsulta() throws Exception {
        for (String token : new String[] {admin, caixa, estoquista}) {
            mvc.perform(get(url(loja1)).header("Authorization", "Bearer " + token)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.versao").value(0)).andExpect(jsonPath("$.corPrimaria").value("#0F766E"))
                    .andExpect(jsonPath("$.personalizado").value(false));
        }
        mvc.perform(get(url(loja1))).andExpect(status().isUnauthorized());
        mvc.perform(get(url(loja1)).header("Authorization", "Bearer " + adminOutraLoja)).andExpect(status().isForbidden());
    }

    @Test
    void soQuemTemPermissaoDaLojaGrava() throws Exception {
        gravar(caixa, loja1, 0, "#1D4ED8").andExpect(status().isForbidden());
        gravar(estoquista, loja1, 0, "#1D4ED8").andExpect(status().isForbidden());
        gravar(adminOutraLoja, loja1, 0, "#1D4ED8").andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("select count(*) from loja_tema", Integer.class)).isZero();
    }

    @Test
    void administradorGravaComVersaoAuditoriaEIsolamentoPorLoja() throws Exception {
        gravar(admin, loja1, 0, "#1d4ed8").andExpect(status().isOk()).andExpect(jsonPath("$.versao").value(1))
                .andExpect(jsonPath("$.corPrimaria").value("#1D4ED8")).andExpect(jsonPath("$.personalizado").value(true));
        // quem opera o caixa já enxerga o tema salvo
        mvc.perform(get(url(loja1)).header("Authorization", "Bearer " + caixa))
                .andExpect(jsonPath("$.corPrimaria").value("#1D4ED8"));
        // a outra loja segue no padrão
        mvc.perform(get(url(loja2)).header("Authorization", "Bearer " + adminOutraLoja))
                .andExpect(jsonPath("$.versao").value(0)).andExpect(jsonPath("$.corPrimaria").value("#0F766E"));
        // versão velha: 409 e nada muda
        gravar(admin, loja1, 0, "#7C2D12").andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("VERSAO_DESATUALIZADA"));
        mvc.perform(get(url(loja1)).header("Authorization", "Bearer " + admin)).andExpect(jsonPath("$.corPrimaria").value("#1D4ED8"));
        // restaurar o padrão é gravar a cor padrão
        gravar(admin, loja1, 1, "#0F766E").andExpect(status().isOk()).andExpect(jsonPath("$.versao").value(2))
                .andExpect(jsonPath("$.personalizado").value(false));
        String detalhe = jdbc.queryForObject("select detalhe from auditoria where loja_id = ? and acao = 'LOJA_TEMA_ALTERADO' order by criada_em desc limit 1",
                String.class, loja1);
        assertThat(detalhe).contains("v1->v2").contains("#1D4ED8 -> #0F766E");
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'LOJA_TEMA_ALTERADO'",
                Integer.class, loja1)).isEqualTo(2);
    }

    @Test
    void recusaCorForaDoFormatoOuSemContraste() throws Exception {
        gravar(admin, loja1, 0, "azul").andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("COR_INVALIDA"));
        gravar(admin, loja1, 0, "#12345").andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("COR_INVALIDA"));
        // amarelo e cinza-claro não sustentam texto branco nem link sobre fundo claro
        gravar(admin, loja1, 0, "#FACC15").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("CONTRASTE_INSUFICIENTE"));
        gravar(admin, loja1, 0, "#F8FAFC").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("CONTRASTE_INSUFICIENTE"));
        assertThat(jdbc.queryForObject("select count(*) from loja_tema", Integer.class)).isZero();
    }

    @Test
    void contrasteSegueAFormulaDaWcag() {
        assertThat(TemaService.razaoContraste("#000000", "#FFFFFF")).isBetween(20.99, 21.01);
        assertThat(TemaService.razaoContraste("#0F766E", "#FFFFFF")).isGreaterThan(5.0);
    }

    String url(UUID loja) {
        return "/api/v1/lojas/" + loja + "/tema";
    }

    ResultActions gravar(String token, UUID loja, int versao, String cor) throws Exception {
        return mvc.perform(put(url(loja)).header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"versao\":" + versao + ",\"corPrimaria\":\"" + cor + "\"}"));
    }

    UUID novaLoja(String nome) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into loja (id, nome) values (?, ?)", id, nome);
        perfisPadrao.garantir(id);
        return id;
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
        String resp = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content(corpo))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(resp).get("token").asText();
    }
}
