package br.com.mercadinho.api.auditoria;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import br.com.mercadinho.api.acesso.PerfisPadrao;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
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

/** OPS-01: a consulta liga ação a usuário, loja e horário; logs e auditoria compartilham o id da requisição. */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class AuditoriaConsultaTest {

    static final String SENHA = "senha-de-teste-123";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired PerfisPadrao perfisPadrao;
    @Autowired ObjectMapper json;

    final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    Logger acessoLog;

    @BeforeEach
    void capturarLogs() {
        acessoLog = (Logger) LoggerFactory.getLogger("mercadinho.acesso");
        logs.start();
        acessoLog.addAppender(logs);
    }

    @AfterEach
    void soltarLogs() {
        acessoLog.detachAppender(logs);
    }

    @Test
    void consultaLigaAcaoAUsuarioLojaEHorario() throws Exception {
        UUID loja = novaLoja("Loja A");
        UUID admin = criarUsuario("ana@teste.local", "Ana Admin", loja, PerfisPadrao.ADMINISTRADOR);
        UUID outra = novaLoja("Loja B");
        UUID adminOutra = criarUsuario("bia@teste.local", "Bia Outra", outra, PerfisPadrao.ADMINISTRADOR);
        String token = entrar("ana@teste.local", loja, "req-login-ana-0001");
        entrar("bia@teste.local", outra, "req-login-bia-0001");

        mvc.perform(get("/api/v1/lojas/{l}/auditoria", loja).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].lojaId").value(loja.toString()))
                .andExpect(jsonPath("$[0].operadorId").value(admin.toString()))
                .andExpect(jsonPath("$[0].operadorNome").value("Ana Admin"))
                .andExpect(jsonPath("$[0].operadorEmail").value("ana@teste.local"))
                .andExpect(jsonPath("$[0].acao").value("LOGIN_SUCESSO"))
                .andExpect(jsonPath("$[0].criadaEm").exists())
                .andExpect(jsonPath("$[0].requisicaoId").value("req-login-ana-0001"))
                // nada da outra loja aparece
                .andExpect(jsonPath("$[?(@.operadorId == '" + adminOutra + "')]", hasSize(0)));
    }

    @Test
    void consultaContinuaDoDeslocamentoSemRepetirRegistros() throws Exception {
        UUID loja = novaLoja("Loja A");
        criarUsuario("ana6@teste.local", "Ana", loja, PerfisPadrao.ADMINISTRADOR);
        entrar("ana6@teste.local", loja, null);
        String token = entrar("ana6@teste.local", loja, null);

        String primeira = mvc.perform(get("/api/v1/lojas/{l}/auditoria", loja).param("limite", "1")
                        .header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$", hasSize(1)))
                .andReturn().getResponse().getContentAsString();
        String segunda = mvc.perform(get("/api/v1/lojas/{l}/auditoria", loja).param("limite", "1").param("deslocamento", "1")
                        .header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$", hasSize(1)))
                .andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(segunda).get(0).get("id").asText())
                .isNotEqualTo(json.readTree(primeira).get(0).get("id").asText());
    }

    @Test
    void filtrosPorUsuarioAcaoEPeriodo() throws Exception {
        UUID loja = novaLoja("Loja A");
        UUID ana = criarUsuario("ana2@teste.local", "Ana", loja, PerfisPadrao.ADMINISTRADOR);
        UUID caixa = criarUsuario("caixa@teste.local", "Caixa", loja, PerfisPadrao.OPERADOR_CAIXA);
        String tokenAna = entrar("ana2@teste.local", loja, null);
        String tokenCaixa = entrar("caixa@teste.local", loja, null);
        // negativa de acesso do operador de caixa (auditada)
        mvc.perform(get("/api/v1/lojas/{l}/auditoria", loja).header("Authorization", "Bearer " + tokenCaixa))
                .andExpect(status().isForbidden());

        mvc.perform(get("/api/v1/lojas/{l}/auditoria", loja).param("operadorId", caixa.toString())
                        .header("Authorization", "Bearer " + tokenAna))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.operadorId != '" + caixa + "')]", hasSize(0)))
                .andExpect(jsonPath("$[*].acao").value(org.hamcrest.Matchers.hasItems("LOGIN_SUCESSO", "ACESSO_NEGADO")));

        mvc.perform(get("/api/v1/lojas/{l}/auditoria", loja).param("acao", "ACESSO_NEGADO")
                        .header("Authorization", "Bearer " + tokenAna))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].operadorId").value(caixa.toString()));

        mvc.perform(get("/api/v1/lojas/{l}/auditoria", loja).param("de", "2999-01-01T00:00:00Z")
                        .header("Authorization", "Bearer " + tokenAna))
                .andExpect(jsonPath("$", hasSize(0)));
        mvc.perform(get("/api/v1/lojas/{l}/auditoria", loja).param("ate", "2000-01-01T00:00:00Z")
                        .header("Authorization", "Bearer " + tokenAna))
                .andExpect(jsonPath("$", hasSize(0)));
        assertThat(ana).isNotNull();
    }

    @Test
    void filtraPorModuloEMantemIsolamentoEPermissaoNoAcessoDireto() throws Exception {
        UUID loja = novaLoja("Loja A");
        UUID outra = novaLoja("Loja B");
        criarUsuario("ana5@teste.local", "Ana", loja, PerfisPadrao.ADMINISTRADOR);
        criarUsuario("bia5@teste.local", "Bia", outra, PerfisPadrao.ADMINISTRADOR);
        criarUsuario("caixa5@teste.local", "Caixa", loja, PerfisPadrao.OPERADOR_CAIXA);
        String tokenAna = entrar("ana5@teste.local", loja, null);
        String tokenBia = entrar("bia5@teste.local", outra, null);
        String tokenCaixa = entrar("caixa5@teste.local", loja, null);

        // uma alteração de perfil gera registro do módulo PERFIL, na loja da Ana
        UUID perfilCaixa = jdbc.queryForObject("select id from perfil where loja_id = ? and nome = ?", UUID.class, loja, PerfisPadrao.OPERADOR_CAIXA);
        mvc.perform(put("/api/v1/lojas/{l}/perfis/{p}", loja, perfilCaixa).header("Authorization", "Bearer " + tokenAna)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nome\":\"Operador de Caixa\",\"permissoes\":[\"PDV_OPERAR\",\"CAIXA_OPERAR\"]}"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/v1/lojas/{l}/auditoria", loja).param("modulo", "PERFIL")
                        .header("Authorization", "Bearer " + tokenAna))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].acao").value("PERFIL_ALTERADO"))
                .andExpect(jsonPath("$[?(@.alvoTipo != 'PERFIL')]", hasSize(0)))
                .andExpect(jsonPath("$[0].lojaId").value(loja.toString()));

        // sem AUDITORIA_CONSULTAR: recusado (e o acesso direto é auditado)
        mvc.perform(get("/api/v1/lojas/{l}/auditoria", loja).header("Authorization", "Bearer " + tokenCaixa))
                .andExpect(status().isForbidden());
        // sem sessão
        mvc.perform(get("/api/v1/lojas/{l}/auditoria", loja)).andExpect(status().is4xxClientError());
        // administrador de outra loja não lê a trilha desta
        mvc.perform(get("/api/v1/lojas/{l}/auditoria", loja).header("Authorization", "Bearer " + tokenBia))
                .andExpect(status().isForbidden());
        // e a consulta da outra loja não contém registros da primeira
        mvc.perform(get("/api/v1/lojas/{l}/auditoria", outra).param("modulo", "PERFIL")
                        .header("Authorization", "Bearer " + tokenBia))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void requisicaoGanhaIdQueApareceNaRespostaNoLogENaAuditoria() throws Exception {
        UUID loja = novaLoja("Loja A");
        criarUsuario("ana3@teste.local", "Ana", loja, PerfisPadrao.ADMINISTRADOR);
        String token = entrar("ana3@teste.local", loja, null);
        logs.list.clear();

        String idGerado = mvc.perform(get("/api/v1/lojas/{l}/auditoria", loja).param("acao", "X")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Request-Id"))
                .andReturn().getResponse().getHeader("X-Request-Id");
        assertThat(idGerado).hasSize(36);

        // id enviado pelo cliente é preservado; valor inseguro é descartado e substituído
        mvc.perform(get("/api/v1/saude").header("X-Request-Id", "cliente-abc-123456"))
                .andExpect(header().string("X-Request-Id", is("cliente-abc-123456")));
        String substituido = mvc.perform(get("/api/v1/saude").header("X-Request-Id", "x\ny; <script>"))
                .andReturn().getResponse().getHeader("X-Request-Id");
        assertThat(substituido).hasSize(36).doesNotContain("script");

        // a linha de acesso carrega requisição, loja e usuário no MDC e não vaza query string nem token
        ILoggingEvent evento = logs.list.stream()
                .filter(e -> e.getFormattedMessage().contains("/auditoria")).findFirst().orElseThrow();
        assertThat(evento.getMDCPropertyMap())
                .containsEntry("requisicaoId", idGerado)
                .containsEntry("lojaId", loja.toString())
                .containsKey("usuarioId");
        assertThat(evento.getFormattedMessage()).contains("200").doesNotContain("acao=").doesNotContain(token);
    }

    @Test
    void acaoSensivelAuditadaGuardaOIdDaRequisicaoDoLog() throws Exception {
        UUID loja = novaLoja("Loja A");
        criarUsuario("ana4@teste.local", "Ana", loja, PerfisPadrao.ADMINISTRADOR);
        entrar("ana4@teste.local", loja, "req-correlacao-77");
        String gravado = jdbc.queryForObject(
                "select requisicao_id from auditoria where loja_id = ? and acao = 'LOGIN_SUCESSO'", String.class, loja);
        assertThat(gravado).isEqualTo("req-correlacao-77");
    }

    // ---------- apoio ----------

    UUID novaLoja(String nome) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into loja (id, nome) values (?, ?)", id, nome);
        perfisPadrao.garantir(id);
        return id;
    }

    UUID criarUsuario(String email, String nome, UUID loja, String perfil) {
        UUID perfilId = jdbc.queryForObject("select id from perfil where loja_id = ? and nome = ?", UUID.class, loja, perfil);
        UUID id = UUID.randomUUID();
        jdbc.update("insert into usuario (id, nome, email, senha_hash) values (?,?,?,?)", id, nome, email, encoder.encode(SENHA));
        jdbc.update("insert into vinculo_loja (id, usuario_id, loja_id, perfil_id) values (?,?,?,?)",
                UUID.randomUUID(), id, loja, perfilId);
        return id;
    }

    String entrar(String email, UUID loja, String requisicaoId) throws Exception {
        var req = post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"senha\":\"" + SENHA + "\",\"lojaId\":\"" + loja + "\"}");
        if (requisicaoId != null) {
            req.header("X-Request-Id", requisicaoId);
        }
        String corpo = mvc.perform(req).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode no = json.readTree(corpo);
        return no.get("token").asText();
    }
}
