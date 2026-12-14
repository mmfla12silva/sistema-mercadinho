package br.com.mercadinho.api.tema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import br.com.mercadinho.api.acesso.PerfisPadrao;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import javax.imageio.ImageIO;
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

/** UX-02: logotipo próprio da loja. Dados sintéticos; PostgreSQL isolado com as migrações Flyway reais. */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class LogoIntegracaoTest {

    static final String SENHA = "senha-de-teste-123";
    static final String SVG_OK = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 10 10\"><rect width=\"10\" height=\"10\" fill=\"#0F766E\"/></svg>";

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
    String adminOutraLoja;

    @BeforeEach
    void cenario() throws Exception {
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
        admin = entrar(criarUsuario(loja1, PerfisPadrao.ADMINISTRADOR), loja1);
        caixa = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        adminOutraLoja = entrar(criarUsuario(loja2, PerfisPadrao.ADMINISTRADOR), loja2);
    }

    @Test
    void lojaSemLogotipoUsaAMarcaPadraoETodoUsuarioDaLojaConsulta() throws Exception {
        mvc.perform(get(url(loja1)).header("Authorization", "Bearer " + caixa)).andExpect(status().isOk())
                .andExpect(jsonPath("$.versao").value(0)).andExpect(jsonPath("$.personalizado").value(false))
                .andExpect(jsonPath("$.tipo").doesNotExist()).andExpect(jsonPath("$.dados").doesNotExist());
        mvc.perform(get(url(loja1))).andExpect(status().isUnauthorized());
        mvc.perform(get(url(loja1)).header("Authorization", "Bearer " + adminOutraLoja)).andExpect(status().isForbidden());
    }

    @Test
    void soQuemTemPermissaoDaLojaGrava() throws Exception {
        gravar(caixa, loja1, 0, "image/svg+xml", b64(SVG_OK)).andExpect(status().isForbidden());
        gravar(adminOutraLoja, loja1, 0, "image/svg+xml", b64(SVG_OK)).andExpect(status().isForbidden());
        mvc.perform(delete(url(loja1) + "?versao=0").header("Authorization", "Bearer " + caixa)).andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("select count(*) from loja_logo where loja_id in (?, ?)", Integer.class, loja1, loja2)).isZero();
    }

    @Test
    void administradorGravaPngESvgComVersaoAuditoriaEIsolamentoPorLoja() throws Exception {
        String png = b64(png(64, 32));
        gravar(admin, loja1, 0, "image/png", png).andExpect(status().isOk()).andExpect(jsonPath("$.versao").value(1))
                .andExpect(jsonPath("$.tipo").value("image/png")).andExpect(jsonPath("$.dados").value(png))
                .andExpect(jsonPath("$.personalizado").value(true));
        // quem opera o caixa já enxerga o logotipo salvo; a outra loja segue na marca padrão
        mvc.perform(get(url(loja1)).header("Authorization", "Bearer " + caixa)).andExpect(jsonPath("$.dados").value(png));
        mvc.perform(get(url(loja2)).header("Authorization", "Bearer " + adminOutraLoja)).andExpect(jsonPath("$.versao").value(0))
                .andExpect(jsonPath("$.personalizado").value(false));
        // versão velha: 409 e nada muda
        gravar(admin, loja1, 0, "image/svg+xml", b64(SVG_OK)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("VERSAO_DESATUALIZADA"));
        mvc.perform(get(url(loja1)).header("Authorization", "Bearer " + admin)).andExpect(jsonPath("$.tipo").value("image/png"));
        gravar(admin, loja1, 1, "image/svg+xml", b64(SVG_OK)).andExpect(status().isOk()).andExpect(jsonPath("$.versao").value(2))
                .andExpect(jsonPath("$.tipo").value("image/svg+xml"));
        // restaurar a marca padrão
        mvc.perform(delete(url(loja1) + "?versao=1").header("Authorization", "Bearer " + admin)).andExpect(status().isConflict());
        mvc.perform(delete(url(loja1) + "?versao=2").header("Authorization", "Bearer " + admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.versao").value(3)).andExpect(jsonPath("$.personalizado").value(false))
                .andExpect(jsonPath("$.dados").doesNotExist());
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'LOJA_LOGO_ALTERADO'", Integer.class, loja1))
                .isEqualTo(3);
        String detalhe = jdbc.queryForObject("select detalhe from auditoria where loja_id = ? and acao = 'LOJA_LOGO_ALTERADO' order by criada_em desc limit 1",
                String.class, loja1);
        assertThat(detalhe).contains("v2->v3").contains("marca padrão");
    }

    @Test
    void recusaTipoTamanhoDimensoesEArquivoQueNaoECoerente() throws Exception {
        gravar(admin, loja1, 0, "image/jpeg", b64(png(8, 8))).andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("LOGO_TIPO_INVALIDO"));
        gravar(admin, loja1, 0, "image/png", "isto não é base64!").andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("LOGO_INVALIDO"));
        // SVG se passando por PNG e PNG se passando por SVG
        gravar(admin, loja1, 0, "image/png", b64(SVG_OK)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("LOGO_INVALIDO"));
        gravar(admin, loja1, 0, "image/svg+xml", b64(png(8, 8))).andExpect(status().isBadRequest());
        // PNG pequeno em bytes mas grande em pixels: recusado sem decodificar
        gravar(admin, loja1, 0, "image/png", b64(png(3000, 3000))).andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("LOGO_DIMENSOES"));
        // mais de 512 KB
        String grande = "<svg xmlns=\"http://www.w3.org/2000/svg\">" + "<!-- " + "x".repeat(600 * 1024) + " --></svg>";
        gravar(admin, loja1, 0, "image/svg+xml", b64(grande)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("LOGO_GRANDE_DEMAIS"));
        assertThat(jdbc.queryForObject("select count(*) from loja_logo where loja_id in (?, ?)", Integer.class, loja1, loja2)).isZero();
    }

    @Test
    void recusaSvgComScriptEventoOuRecursoExterno() throws Exception {
        String[] inseguros = {
            "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>",
            "<svg xmlns=\"http://www.w3.org/2000/svg\" onload=\"alert(1)\"></svg>",
            "<svg xmlns=\"http://www.w3.org/2000/svg\"><foreignObject><div/></foreignObject></svg>",
            "<svg xmlns=\"http://www.w3.org/2000/svg\"><image href=\"https://exemplo.test/x.png\"/></svg>",
            "<svg xmlns=\"http://www.w3.org/2000/svg\"><a href=\"javascript:alert(1)\"><rect/></a></svg>",
            "<svg xmlns=\"http://www.w3.org/2000/svg\"><rect style=\"fill:url(https://exemplo.test/x)\"/></svg>",
            "<!DOCTYPE svg [<!ENTITY x \"y\">]><svg xmlns=\"http://www.w3.org/2000/svg\"/>",
            "<svg xmlns=\"http://www.w3.org/2000/svg\"><SCRIPT>alert(1)</SCRIPT></svg>",
            "<svg xmlns=\"http://www.w3.org/2000/svg\"><use href=\"https://exemplo.test/x.svg#a\"/></svg>",
        };
        for (String svg : inseguros) {
            gravar(admin, loja1, 0, "image/svg+xml", b64(svg)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.codigo").value(svg.contains("<!DOCTYPE") ? "LOGO_INVALIDO" : "LOGO_SVG_INSEGURO"));
        }
        // gradiente com referência interna é permitido
        String comGradiente = "<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\"><defs><linearGradient id=\"g\"/></defs><rect fill=\"url(#g)\"/></svg>";
        gravar(admin, loja1, 0, "image/svg+xml", b64(comGradiente)).andExpect(status().isOk());
    }

    String url(UUID loja) {
        return "/api/v1/lojas/" + loja + "/logo";
    }

    ResultActions gravar(String token, UUID loja, int versao, String tipo, String dados) throws Exception {
        return mvc.perform(put(url(loja)).header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"versao\":" + versao + ",\"tipo\":\"" + tipo + "\",\"dados\":\"" + dados + "\"}"));
    }

    static String b64(String texto) {
        return b64(texto.getBytes(StandardCharsets.UTF_8));
    }

    static String b64(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    static byte[] png(int largura, int altura) throws Exception {
        var saida = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(largura, altura, BufferedImage.TYPE_INT_RGB), "png", saida);
        return saida.toByteArray();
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
