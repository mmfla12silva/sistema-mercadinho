package br.com.mercadinho.api.contingencia;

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
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** PDV-04: política de contingência e venda concluída sem rede. Dados sintéticos; PostgreSQL isolado com Flyway real. */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class ContingenciaIntegracaoTest {

    static final String SENHA = "senha-de-teste-123";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired PerfisPadrao perfisPadrao;
    @Autowired ObjectMapper json;
    @Autowired br.com.mercadinho.api.venda.VendaService vendaService;

    UUID loja1;
    UUID loja2;
    String caixa;
    String gerente;
    String estoquista;
    String outraLojaGerente;
    String turnoPdv1;
    UUID arroz;

    @BeforeEach
    void cenario() throws Exception {
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
        caixa = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        gerente = entrar(criarUsuario(loja1, PerfisPadrao.GERENTE), loja1);
        estoquista = entrar(criarUsuario(loja1, PerfisPadrao.ESTOQUISTA), loja1);
        outraLojaGerente = entrar(criarUsuario(loja2, PerfisPadrao.GERENTE), loja2);
        arroz = novoProduto(loja1, "10.00", "10");
        turnoPdv1 = abrirTurno(caixa, loja1, "PDV-1", "100.00");
    }

    // ---------- política ----------

    @Test
    void semPoliticaGravadaNadaEPermitidoEAVendaEmContingenciaERecusadaSemRegistrar() throws Exception {
        mvc.perform(get("/api/v1/lojas/{l}/contingencia", loja1).param("terminal", "PDV-1").header("Authorization", "Bearer " + caixa))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.versao").value(0))
                .andExpect(jsonPath("$.permitida").value(false))
                .andExpect(jsonPath("$.fechamento").value("MANTER_TURNO_ABERTO"));

        vender(caixa, "c-0", turnoPdv1, "DINHEIRO", "10.00", null, true)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("CONTINGENCIA_NAO_PERMITIDA"));
        assertThat(contagem("venda")).isZero();
        assertThat(saldo(arroz)).isEqualByComparingTo("10");
    }

    @Test
    void soQuemConfiguraGravaAPoliticaEElaFicaVersionadaAuditadaEIsoladaPorLoja() throws Exception {
        gravarPolitica(caixa, 0, true, false, "[\"PDV-1\"]").andExpect(status().isForbidden());
        gravarPolitica(estoquista, 0, true, false, "[\"PDV-1\"]").andExpect(status().isForbidden());
        gravarPolitica(gerente, 0, true, false, "[]").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("TERMINAIS_OBRIGATORIOS"));
        gravarPolitica(gerente, 0, false, true, "[\"PDV-1\"]").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("POLITICA_INCOERENTE"));

        gravarPolitica(gerente, 0, true, false, "[\"pdv-1\",\" PDV-1 \",\"PDV-2\"]").andExpect(status().isOk())
                .andExpect(jsonPath("$.versao").value(1))
                .andExpect(jsonPath("$.terminais.length()").value(2));
        // edição concorrente: quem ainda vê a versão 0 não sobrescreve
        gravarPolitica(gerente, 0, false, false, "[]").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("VERSAO_DESATUALIZADA"));
        gravarPolitica(gerente, 1, true, true, "[\"PDV-1\"]").andExpect(status().isOk()).andExpect(jsonPath("$.versao").value(2));

        assertThat(jdbc.queryForObject("select count(*) from contingencia_politica_historico where loja_id = ?", Integer.class, loja1)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'CONTINGENCIA_POLITICA_ALTERADA'",
                Integer.class, loja1)).isEqualTo(2);
        // o histórico é imutável no banco
        org.junit.jupiter.api.Assertions.assertThrows(Exception.class,
                () -> jdbc.update("update contingencia_politica_historico set venda_avulsa = false where loja_id = ?", loja1));
        // a outra loja não enxerga nem herda a regra
        mvc.perform(get("/api/v1/lojas/{l}/contingencia", loja2).param("terminal", "PDV-1").header("Authorization", "Bearer " + outraLojaGerente))
                .andExpect(jsonPath("$.versao").value(0)).andExpect(jsonPath("$.permitida").value(false));
        // e a sessão de uma loja não opera a rota de outra
        mvc.perform(get("/api/v1/lojas/{l}/contingencia", loja1).header("Authorization", "Bearer " + outraLojaGerente))
                .andExpect(status().isForbidden());
    }

    // ---------- venda em contingência ----------

    @Test
    void vendaEmContingenciaNoTerminalAutorizadoGuardaOrigemHorarioEVersaoEOReenvioNaoDuplica() throws Exception {
        gravarPolitica(gerente, 0, true, false, "[\"PDV-1\"]").andExpect(status().isOk());
        OffsetDateTime quando = OffsetDateTime.now().minusMinutes(3);

        JsonNode v = corpo(vender(caixa, "c-1", turnoPdv1, "DINHEIRO", "50.00", null, true, quando)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.origem").value("CONTINGENCIA"))
                .andExpect(jsonPath("$.troco").value(40.00)));
        assertThat(v.get("realizadaEm").asText()).isNotBlank();
        assertThat(jdbc.queryForObject("select politica_contingencia_versao from venda where loja_id = ?", Integer.class, loja1)).isEqualTo(1);
        assertThat(saldo(arroz)).isEqualByComparingTo("9");

        // reconexão repetida (resposta perdida): mesma venda, sem nova baixa nem novo lançamento no caixa
        vender(caixa, "c-1", turnoPdv1, "DINHEIRO", "50.00", null, true, quando)
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(v.get("id").asText()));
        assertThat(contagem("venda")).isEqualTo(1);
        assertThat(saldo(arroz)).isEqualByComparingTo("9");
        assertThat(jdbc.queryForObject("select count(*) from caixa_movimento where tipo = 'VENDA' and loja_id = ?", Integer.class, loja1)).isEqualTo(1);
        // venda feita com rede segue ONLINE
        vender(caixa, "o-1", turnoPdv1, "DINHEIRO", "10.00", null, false)
                .andExpect(status().isCreated()).andExpect(jsonPath("$.origem").value("ONLINE"));
    }

    @Test
    void reenvioDaVendaJaRegistradaFuncionaMesmoSeAPoliticaFoiRevogadaDepois() throws Exception {
        gravarPolitica(gerente, 0, true, false, "[\"PDV-1\"]").andExpect(status().isOk());
        vender(caixa, "c-2", turnoPdv1, "DINHEIRO", "10.00", null, true).andExpect(status().isCreated());
        gravarPolitica(gerente, 1, false, false, "[]").andExpect(status().isOk());

        vender(caixa, "c-2", turnoPdv1, "DINHEIRO", "10.00", null, true).andExpect(status().isOk());
        vender(caixa, "c-3", turnoPdv1, "DINHEIRO", "10.00", null, true)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("CONTINGENCIA_NAO_PERMITIDA"));
        assertThat(contagem("venda")).isEqualTo(1);
    }

    @Test
    void terminalForaDaListaMeioNaoPermitidoEDescontoSaoRecusadosSemRegistrar() throws Exception {
        gravarPolitica(gerente, 0, true, false, "[\"PDV-9\"]").andExpect(status().isOk());
        vender(caixa, "c-4", turnoPdv1, "DINHEIRO", "10.00", null, true)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("CONTINGENCIA_TERMINAL_NAO_PERMITIDO"));

        gravarPolitica(gerente, 1, true, false, "[\"PDV-1\"]").andExpect(status().isOk());
        vender(caixa, "c-5", turnoPdv1, "PIX", "10.00", "TX-OFF-1", true)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("CONTINGENCIA_MEIO_NAO_PERMITIDO"));
        mvc.perform(post("/api/v1/lojas/{l}/vendas", loja1).header("Authorization", "Bearer " + caixa).contentType(MediaType.APPLICATION_JSON)
                .content(corpoVenda("c-6", turnoPdv1, "[{\"produtoId\":\"" + arroz + "\",\"quantidade\":1,\"desconto\":1.00}]",
                        "[{\"meio\":\"DINHEIRO\",\"valor\":10.00}]", true, OffsetDateTime.now())))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("CONTINGENCIA_DESCONTO_NAO_PERMITIDO"));
        assertThat(contagem("venda")).isZero();
        assertThat(saldo(arroz)).isEqualByComparingTo("10");
    }

    @Test
    void cartaoEPixEmContingenciaExigemPoliticaEReferenciaDuplicadaViraConflitoParaTratar() throws Exception {
        gravarPolitica(gerente, 0, true, true, "[\"PDV-1\"]").andExpect(status().isOk());
        vender(caixa, "c-7", turnoPdv1, "PIX", "10.00", "TX-OFF-2", true).andExpect(status().isCreated());
        // a mesma transação enviada em outra venda: pagamento incerto, a API não cria segunda venda
        vender(caixa, "c-8", turnoPdv1, "PIX", "10.00", "TX-OFF-2", true)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("REFERENCIA_PAGAMENTO_JA_REGISTRADA"));
        assertThat(contagem("venda")).isEqualTo(1);
    }

    @Test
    void horarioForaDoPeriodoDoTurnoEInvalido() throws Exception {
        gravarPolitica(gerente, 0, true, false, "[\"PDV-1\"]").andExpect(status().isOk());
        vender(caixa, "c-9", turnoPdv1, "DINHEIRO", "10.00", null, true, OffsetDateTime.now().plusHours(2))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("CONTINGENCIA_DATA_INVALIDA"));
        vender(caixa, "c-10", turnoPdv1, "DINHEIRO", "10.00", null, true, OffsetDateTime.now().minusDays(2))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("CONTINGENCIA_DATA_INVALIDA"));
        assertThat(contagem("venda")).isZero();
    }

    @Test
    void vendaEmContingenciaAposFechamentoDoTurnoERecusadaESeguePreservandoOTurnoOriginal() throws Exception {
        gravarPolitica(gerente, 0, true, false, "[\"PDV-1\"]").andExpect(status().isOk());
        vender(caixa, "c-11", turnoPdv1, "DINHEIRO", "10.00", null, true).andExpect(status().isCreated());
        mvc.perform(post("/api/v1/lojas/{l}/caixa/turnos/{t}/fechar", loja1, turnoPdv1).header("Authorization", "Bearer " + caixa)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"chaveOperacao\":\"f-1\",\"valorContado\":110.00}"))
                .andExpect(status().isCreated());
        // o turno fechado não aceita a venda atrasada: o fechamento fica intacto e o cliente mantém a venda como pendência
        vender(caixa, "c-12", turnoPdv1, "DINHEIRO", "10.00", null, true)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("TURNO_FECHADO"));
        assertThat(contagem("venda")).isEqualTo(1);
        assertThat(jdbc.queryForObject("select total_vendas from fechamento_turno where turno_id = ?::uuid", BigDecimal.class, turnoPdv1))
                .isEqualByComparingTo("10.00");
    }

    @Test
    void doisTerminaisVendendoAUltimaUnidadeEmContingenciaConflitamNaReconexaoSoComSaldoNegativoDesligado() throws Exception {
        gravarPolitica(gerente, 0, true, false, "[\"PDV-1\",\"PDV-2\"]").andExpect(status().isOk());
        String turnoPdv2 = abrirTurno(gerente, loja1, "PDV-2", "50.00");
        UUID ultima = novoProduto(loja1, "10.00", "1");

        // a política vigente do piloto aceita saldo negativo: as duas vendas (já feitas na loja) entram e o saldo evidencia a falta
        vender(caixa, "u-1", turnoPdv1, ultima, "DINHEIRO", "10.00").andExpect(status().isCreated());
        vender(gerente, "u-2", turnoPdv2, ultima, "DINHEIRO", "10.00").andExpect(status().isCreated());
        assertThat(saldo(ultima)).isEqualByComparingTo("-1");

        // com o saldo negativo desligado, a segunda venda da mesma unidade vira conflito para tratar, sem registrar nada
        UUID outra = novoProduto(loja1, "10.00", "1");
        org.springframework.test.util.ReflectionTestUtils.setField(vendaService, "permitirSaldoNegativo", false);
        try {
            vender(caixa, "u-3", turnoPdv1, outra, "DINHEIRO", "10.00").andExpect(status().isCreated());
            vender(gerente, "u-4", turnoPdv2, outra, "DINHEIRO", "10.00")
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("ESTOQUE_INSUFICIENTE"));
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(vendaService, "permitirSaldoNegativo", true);
        }
        assertThat(saldo(outra)).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("select count(*) from venda where loja_id = ? and chave_operacao = 'u-4'", Integer.class, loja1)).isZero();
        // o reenvio após o tratamento (estoque recebido) usa a mesma chave e funciona
        jdbc.update("update estoque_saldo set quantidade = 5 where produto_id = ?", outra);
        vender(gerente, "u-4", turnoPdv2, outra, "DINHEIRO", "10.00").andExpect(status().isCreated());
    }

    ResultActions vender(String token, String chave, String turno, UUID produto, String meio, String valor) throws Exception {
        String itens = "[{\"produtoId\":\"" + produto + "\",\"quantidade\":1,\"precoEsperado\":10.00}]";
        String pagamentos = "[{\"meio\":\"" + meio + "\",\"valor\":" + valor + "}]";
        return mvc.perform(post("/api/v1/lojas/{l}/vendas", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(corpoVenda(chave, turno, itens, pagamentos, true, OffsetDateTime.now().minusMinutes(1))));
    }

    // ---------- apoio ----------

    ResultActions gravarPolitica(String token, int versao, boolean avulsa, boolean cartaoPix, String terminais) throws Exception {
        return mvc.perform(put("/api/v1/lojas/{l}/contingencia/politica", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"versao\":" + versao + ",\"vendaAvulsa\":" + avulsa + ",\"cartaoPix\":" + cartaoPix + ",\"terminais\":" + terminais + "}"));
    }

    String corpoVenda(String chave, String turno, String itens, String pagamentos, boolean contingencia, OffsetDateTime quando) {
        return "{\"chaveOperacao\":\"" + chave + "\",\"turnoId\":\"" + turno + "\",\"itens\":" + itens + ",\"pagamentos\":" + pagamentos
                + (contingencia ? ",\"contingencia\":{\"realizadaEm\":\"" + quando + "\"}" : "") + "}";
    }

    ResultActions vender(String token, String chave, String turno, String meio, String valor, String ref, boolean contingencia) throws Exception {
        return vender(token, chave, turno, meio, valor, ref, contingencia, OffsetDateTime.now().minusMinutes(1));
    }

    ResultActions vender(String token, String chave, String turno, String meio, String valor, String ref, boolean contingencia,
                         OffsetDateTime quando) throws Exception {
        String itens = "[{\"produtoId\":\"" + arroz + "\",\"quantidade\":1,\"precoEsperado\":10.00}]";
        String pagamentos = "[{\"meio\":\"" + meio + "\",\"valor\":" + valor + (ref == null ? "" : ",\"referenciaExterna\":\"" + ref + "\"") + "}]";
        return mvc.perform(post("/api/v1/lojas/{l}/vendas", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpoVenda(chave, turno, itens, pagamentos, contingencia, quando)));
    }

    String abrirTurno(String token, UUID loja, String terminal, String fundo) throws Exception {
        String corpo = "{\"chaveOperacao\":\"t-" + UUID.randomUUID() + "\",\"terminal\":\"" + terminal + "\",\"fundoInicial\":" + fundo + "}";
        return corpo(mvc.perform(post("/api/v1/lojas/{l}/caixa/turnos", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isCreated())).get("id").asText();
    }

    int contagem(String tabela) {
        return jdbc.queryForObject("select count(*) from " + tabela + " where loja_id = ?", Integer.class, loja1);
    }

    BigDecimal saldo(UUID produto) {
        return jdbc.queryForObject("select coalesce((select quantidade from estoque_saldo where produto_id = ?), 0)", BigDecimal.class, produto);
    }

    UUID novoProduto(UUID loja, String preco, String saldo) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into produto (id, loja_id, sku, descricao, unidade, preco_atual) values (?,?,?,?,?,?)",
                id, loja, "SKU-" + id, "Produto " + id, "UN", new BigDecimal(preco));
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

    JsonNode corpo(ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString());
    }
}
