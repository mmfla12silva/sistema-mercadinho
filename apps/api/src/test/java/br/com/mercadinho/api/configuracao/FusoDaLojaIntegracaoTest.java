package br.com.mercadinho.api.configuracao;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import br.com.mercadinho.api.acesso.PerfisPadrao;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * MERC-REV-017: cada loja tem o seu fuso. Vendas em instantes fixos às 23h59 e às 00h01 de Cuiabá aparecem no dia local
 * certo em Painel, relatório de vendas e apuração financeira, e a mudança do fuso é validada, restrita e auditada.
 */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class FusoDaLojaIntegracaoTest {

    static final String SENHA = "senha-de-teste-123";
    static final LocalDate DIA = LocalDate.parse("2026-03-10");

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired PerfisPadrao perfisPadrao;
    @Autowired ObjectMapper json;

    UUID loja1;
    String gerente;
    String caixa;

    /** Uma venda de 10,00 às 23h59 do dia 10 e uma de 20,00 às 00h01 do dia 11, no horário de Cuiabá (UTC-4). */
    @BeforeEach
    void massa() throws Exception {
        loja1 = novaLoja("Loja Cuiabá");
        caixa = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        gerente = entrar(criarUsuario(loja1, PerfisPadrao.GERENTE), loja1);
        UUID arroz = novoProduto(loja1, "UN", "10.00", "20", "Arroz 5kg");
        String turno = abrirTurno(caixa, "PDV-1", "100.00");
        vendaEm(turno, "f-1", arroz, "1", "10.00", "2026-03-10T23:59:00-04:00");
        vendaEm(turno, "f-2", arroz, "2", "20.00", "2026-03-11T00:01:00-04:00");
    }

    @Test
    void lojaNovaUsaCuiabaEPainelRelatorioEApuracaoSeparamAMeiaNoite() throws Exception {
        conferir(DIA, "10.00");
        conferir(DIA.plusDays(1), "20.00");
        assertThat(dashboard(gerente, loja1, DIA, DIA).get("periodo").get("fuso").asText()).isEqualTo("America/Cuiaba");
    }

    @Test
    void trocarOFusoDaLojaMudaODiaDaVendaEFicaAuditado() throws Exception {
        definirFuso(gerente, "America/Sao_Paulo").andExpect(status().isOk()).andExpect(jsonPath("$.fuso").value("America/Sao_Paulo"));
        // 23h59 em Cuiabá já é 00h59 do dia 11 em São Paulo
        conferir(DIA.plusDays(1), "30.00");
        assertThat(indicador(dashboard(gerente, loja1, DIA, DIA), "vendas_liquidas").get("estado").asText()).isEqualTo("SEM_DADOS");
        mvc.perform(get("/api/v1/lojas/{l}/configuracao", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.loja.fuso").value("America/Sao_Paulo"));
        assertThat(jdbc.queryForObject("select detalhe from auditoria where loja_id = ? and acao = 'LOJA_FUSO_ALTERADO'",
                String.class, loja1)).contains("America/Cuiaba").contains("America/Sao_Paulo");
    }

    @Test
    void fusoInvalidoOuSemPermissaoNaoMudaNada() throws Exception {
        definirFuso(gerente, "Europe/Paris").andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("FUSO_INVALIDO"));
        definirFuso(gerente, "").andExpect(status().isBadRequest());
        definirFuso(caixa, "America/Sao_Paulo").andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("select fuso from loja where id = ?", String.class, loja1)).isEqualTo("America/Cuiaba");
    }

    @Test
    void sessaoInformaOFusoDaLoja() throws Exception {
        mvc.perform(get("/api/v1/auth/sessao").header("Authorization", "Bearer " + caixa))
                .andExpect(status().isOk()).andExpect(jsonPath("$.loja.fuso").value("America/Cuiaba"));
    }

    // ---------- apoio ----------

    void conferir(LocalDate dia, String total) throws Exception {
        assertThat(valor(dashboard(gerente, loja1, dia, dia), "vendas_liquidas")).isEqualByComparingTo(total);
        JsonNode relatorio = corpo(mvc.perform(get("/api/v1/lojas/{l}/relatorios/vendas", loja1).param("de", dia.toString())
                .param("ate", dia.toString()).header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        assertThat(relatorio.get("porDia")).hasSize(1);
        assertThat(relatorio.get("porDia").get(0).get("dia").asText()).isEqualTo(dia.toString());
        JsonNode apuracao = corpo(mvc.perform(get("/api/v1/lojas/{l}/financeiro/apuracao", loja1).param("de", dia.toString())
                .param("ate", dia.toString()).header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        assertThat(apuracao.get("competencia").get("vendas").decimalValue()).isEqualByComparingTo(total);
    }

    void vendaEm(String turno, String chave, UUID produto, String qtd, String total, String instante) throws Exception {
        String id = corpo(vender(caixa, chave, turno, "[" + item(produto, qtd, null) + "]", "[" + pag("DINHEIRO", total, null) + "]")
                .andExpect(status().isCreated())).get("id").asText();
        jdbc.execute("alter table venda disable trigger user");
        try {
            jdbc.update("update venda set criado_em = ? where id = ?", OffsetDateTime.parse(instante), UUID.fromString(id));
        } finally {
            jdbc.execute("alter table venda enable trigger user");
        }
    }

    ResultActions definirFuso(String token, String fuso) throws Exception {
        return mvc.perform(put("/api/v1/lojas/{l}/configuracao/fuso", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"fuso\":\"" + fuso + "\"}"));
    }

    JsonNode indicador(JsonNode d, String chave) {
        for (JsonNode i : d.get("indicadores")) {
            if (i.get("chave").asText().equals(chave)) {
                return i;
            }
        }
        throw new AssertionError("indicador ausente: " + chave);
    }

    BigDecimal valor(JsonNode d, String chave) {
        JsonNode i = indicador(d, chave);
        assertThat(i.get("estado").asText()).as(chave + ": " + i.get("mensagem").asText()).isEqualTo("DISPONIVEL");
        return i.get("valor").decimalValue();
    }

    JsonNode dashboard(String token, UUID loja, LocalDate de, LocalDate ate) throws Exception {
        return corpo(mvc.perform(consulta(token, loja, de, ate)).andExpect(status().isOk()));
    }

    MockHttpServletRequestBuilder consulta(String token, UUID loja, LocalDate de, LocalDate ate) {
        return get("/api/v1/lojas/{l}/dashboard", loja).param("de", de.toString()).param("ate", ate.toString())
                .header("Authorization", "Bearer " + token);
    }

    String item(UUID produto, String qtd, String desconto) {
        return "{\"produtoId\":\"" + produto + "\",\"quantidade\":" + qtd + (desconto == null ? "" : ",\"desconto\":" + desconto) + "}";
    }

    String pag(String meio, String valor, String referencia) {
        return "{\"meio\":\"" + meio + "\",\"valor\":" + valor
                + (referencia == null ? "" : ",\"referenciaExterna\":\"" + referencia + "\"") + "}";
    }

    ResultActions vender(String token, String chave, String turnoId, String itens, String pagamentos) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"turnoId\":\"" + turnoId + "\",\"itens\":" + itens
                + ",\"pagamentos\":" + pagamentos + "}";
        return mvc.perform(post("/api/v1/lojas/{l}/vendas", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    String abrirTurno(String token, String terminal, String fundo) throws Exception {
        String corpo = "{\"chaveOperacao\":\"t-" + UUID.randomUUID() + "\",\"terminal\":\"" + terminal + "\",\"fundoInicial\":" + fundo + "}";
        return corpo(mvc.perform(post("/api/v1/lojas/{l}/caixa/turnos", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isCreated())).get("id").asText();
    }

    UUID novoProduto(UUID loja, String unidade, String preco, String saldo, String descricao) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into produto (id, loja_id, sku, descricao, unidade, preco_atual) values (?,?,?,?,?,?)",
                id, loja, "SKU-" + id, descricao, unidade, new BigDecimal(preco));
        jdbc.update("insert into estoque_saldo (produto_id, loja_id, quantidade) values (?,?,?)", id, loja, new BigDecimal(saldo));
        return id;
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
        jdbc.update("insert into usuario (id, nome, email, senha_hash) values (?,?,?,?)", id, "Teste " + perfil, email, encoder.encode(SENHA));
        jdbc.update("insert into vinculo_loja (id, usuario_id, loja_id, perfil_id) values (?,?,?,?)", UUID.randomUUID(), id, loja, perfilId);
        return email;
    }

    String entrar(String email, UUID loja) throws Exception {
        String corpo = "{\"email\":\"" + email + "\",\"senha\":\"" + SENHA + "\",\"lojaId\":\"" + loja + "\"}";
        String resp = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content(corpo))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(resp).get("token").asText();
    }

    JsonNode corpo(ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString());
    }
}
