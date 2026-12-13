package br.com.mercadinho.api.relatorio;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import br.com.mercadinho.api.acesso.PerfisPadrao;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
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

/**
 * REL-01. Monta uma "massa de homologação" sintética (vendas em todos os meios, desconto, devolução, cancelamento
 * e dois fechamentos, um com falta) e confere que os totais dos relatórios batem com o que está nos lançamentos.
 * PostgreSQL isolado com as migrações Flyway reais.
 */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class RelatorioIntegracaoTest {

    static final String SENHA = "senha-de-teste-123";
    static final ZoneId FUSO = ZoneId.of("America/Sao_Paulo");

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
    String caixa;
    String gerente;
    String outraLoja;
    String turnoCaixa;
    String turnoGerente;
    UUID arroz;   // UN, R$ 10,00, saldo inicial 20
    UUID queijo;  // KG, R$ 40,00, saldo inicial 5
    LocalDate hoje;

    /**
     * Massa: v1 (caixa) 4 arroz = 40,00 em dinheiro (entregou 50,00, troco 10,00); v2 (caixa) 2 queijo = 80,00 em Pix 30,00
     * + débito 50,00; v3 (gerente) 1 arroz com desconto de 2,00 + 1 queijo = 48,00 no crédito. O gerente devolve 1 arroz
     * da v1 (10,00 em dinheiro) e cancela a v2 (restitui Pix e débito). Vendido 168,00; devolvido 90,00; líquido 78,00.
     */
    @BeforeEach
    void massa() throws Exception {
        hoje = LocalDate.now(FUSO);
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
        caixa = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        gerente = entrar(criarUsuario(loja1, PerfisPadrao.GERENTE), loja1);
        outraLoja = entrar(criarUsuario(loja2, PerfisPadrao.GERENTE), loja2);
        arroz = novoProduto(loja1, "UN", "10.00", "20", "Arroz 5kg");
        queijo = novoProduto(loja1, "KG", "40.00", "5", "Queijo minas");
        turnoCaixa = abrirTurno(caixa, "PDV-1", "100.00");
        turnoGerente = abrirTurno(gerente, "PDV-2", "100.00");

        JsonNode v1 = corpo(vender(caixa, "v-1", turnoCaixa, "[" + item(arroz, "4", null) + "]",
                "[" + pag("DINHEIRO", "50.00", null) + "]").andExpect(status().isCreated()));
        JsonNode v2 = corpo(vender(caixa, "v-2", turnoCaixa, "[" + item(queijo, "2", null) + "]",
                "[" + pag("PIX", "30.00", "pix-1") + "," + pag("CARTAO_DEBITO", "50.00", "nsu-1") + "]").andExpect(status().isCreated()));
        vender(gerente, "v-3", turnoGerente, "[" + item(arroz, "1", "2.00") + "," + item(queijo, "1", null) + "]",
                "[" + pag("CARTAO_CREDITO", "48.00", "nsu-2") + "]").andExpect(status().isCreated());

        String itemV1 = v1.get("itens").get(0).get("id").asText();
        mvc.perform(post("/api/v1/lojas/{l}/vendas/{v}/devolucoes", loja1, v1.get("id").asText()).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"chaveOperacao\":\"d-1\",\"turnoId\":\"" + turnoGerente
                        + "\",\"motivo\":\"Cliente desistiu\",\"itens\":[{\"vendaItemId\":\"" + itemV1
                        + "\",\"quantidade\":1,\"destino\":\"REVENDA\"}],\"restituicoes\":[" + pag("DINHEIRO", "10.00", null) + "]}"))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/v1/lojas/{l}/vendas/{v}/cancelamento", loja1, v2.get("id").asText()).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"chaveOperacao\":\"c-1\",\"turnoId\":\"" + turnoGerente
                        + "\",\"motivo\":\"Venda lançada errada\",\"restituicoes\":[" + pag("PIX", "30.00", "pix-est-1") + ","
                        + pag("CARTAO_DEBITO", "50.00", "nsu-est-1") + "]}"))
                .andExpect(status().isCreated());

        // fechamentos: caixa esperado 140,00 (100 + 40), contado 138,00 (falta de 2,00); gerente esperado 90,00, contado 90,00
        fechar(caixa, turnoCaixa, "f-1", "138.00", "Troco errado na manhã").andExpect(status().isCreated());
        fechar(gerente, turnoGerente, "f-2", "90.00", null).andExpect(status().isCreated());
    }

    // ---------- vendas ----------

    @Test
    void totaisDeVendasBatemComOsLancamentosPorMeioEPorDia() throws Exception {
        mvc.perform(relatorio(gerente, "vendas", hoje, hoje))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.periodo.fuso").value("America/Sao_Paulo"))
                .andExpect(jsonPath("$.totais.quantidadeVendas").value(3))
                .andExpect(jsonPath("$.totais.bruto").value(170.00))
                .andExpect(jsonPath("$.totais.descontos").value(2.00))
                .andExpect(jsonPath("$.totais.vendido").value(168.00))
                .andExpect(jsonPath("$.totais.quantidadeDevolucoes").value(2))
                .andExpect(jsonPath("$.totais.devolvido").value(90.00))
                .andExpect(jsonPath("$.totais.liquido").value(78.00))
                // o troco nunca é receita: dinheiro recebido é 50,00 entregues - 10,00 de troco
                .andExpect(jsonPath("$.porMeio[?(@.meio=='DINHEIRO')].recebido").value(40.00))
                .andExpect(jsonPath("$.porMeio[?(@.meio=='DINHEIRO')].restituido").value(10.00))
                .andExpect(jsonPath("$.porMeio[?(@.meio=='DINHEIRO')].liquido").value(30.00))
                .andExpect(jsonPath("$.porMeio[?(@.meio=='PIX')].liquido").value(0.00))
                .andExpect(jsonPath("$.porMeio[?(@.meio=='CARTAO_DEBITO')].recebido").value(50.00))
                .andExpect(jsonPath("$.porMeio[?(@.meio=='CARTAO_DEBITO')].liquido").value(0.00))
                .andExpect(jsonPath("$.porMeio[?(@.meio=='CARTAO_CREDITO')].liquido").value(48.00))
                .andExpect(jsonPath("$.conferencia.diferencaMeios").value(0.00))
                .andExpect(jsonPath("$.conferencia.diferencaRestituicoes").value(0.00))
                .andExpect(jsonPath("$.porDia.length()").value(1))
                .andExpect(jsonPath("$.porDia[0].dia").value(hoje.toString()))
                .andExpect(jsonPath("$.porDia[0].quantidadeVendas").value(3))
                .andExpect(jsonPath("$.porDia[0].liquido").value(78.00));

        // contra a fonte: a soma direta das tabelas é o mesmo número do relatório
        assertThat(jdbc.queryForObject("select sum(total) from venda where loja_id = ?", BigDecimal.class, loja1)).isEqualByComparingTo("168.00");
        assertThat(jdbc.queryForObject("select sum(valor_total) from venda_devolucao where loja_id = ?", BigDecimal.class, loja1)).isEqualByComparingTo("90.00");
    }

    @Test
    void periodoSemMovimentoVemZeradoEOutraLojaNaoVeNada() throws Exception {
        mvc.perform(relatorio(gerente, "vendas", hoje.minusDays(5), hoje.minusDays(1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totais.quantidadeVendas").value(0))
                .andExpect(jsonPath("$.totais.liquido").value(0.00))
                .andExpect(jsonPath("$.porDia.length()").value(0));
        mvc.perform(relatorio(outraLoja, "vendas", hoje, hoje))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.codigo").value("ACESSO_NEGADO"));
        mvc.perform(get("/api/v1/lojas/{l}/relatorios/vendas", loja2).param("de", hoje.toString()).param("ate", hoje.toString())
                .header("Authorization", "Bearer " + outraLoja))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totais.quantidadeVendas").value(0));
    }

    @Test
    void periodoInvalidoOuMuitoLongoEhRecusado() throws Exception {
        mvc.perform(relatorio(gerente, "vendas", hoje, hoje.minusDays(1)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("PERIODO_INVALIDO"));
        mvc.perform(relatorio(gerente, "vendas", hoje.minusDays(366), hoje))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("PERIODO_MUITO_LONGO"));
        mvc.perform(relatorio(gerente, "vendas", hoje.minusDays(365), hoje)).andExpect(status().isOk());
    }

    // ---------- permissões ----------

    @Test
    void soQuemTemRelatorioConsultarAcessaERelatoriosExigemSessao() throws Exception {
        for (String r : new String[] {"vendas", "vendas/csv", "fechamentos", "fechamentos/csv"}) {
            mvc.perform(relatorio(caixa, r, hoje, hoje)).andExpect(status().isForbidden());
            mvc.perform(get("/api/v1/lojas/{l}/relatorios/" + r, loja1).param("de", hoje.toString()).param("ate", hoje.toString()))
                    .andExpect(status().isUnauthorized());
        }
        mvc.perform(get("/api/v1/lojas/{l}/relatorios/estoque", loja1).header("Authorization", "Bearer " + caixa)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/relatorios/estoque/csv", loja1).header("Authorization", "Bearer " + caixa)).andExpect(status().isForbidden());
        // a negativa fica na auditoria
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'ACESSO_NEGADO'", Integer.class, loja1))
                .isGreaterThanOrEqualTo(6);
    }

    // ---------- estoque ----------

    @Test
    void posicaoDeEstoqueRefletePosVendaDevolucaoECancelamento() throws Exception {
        // arroz: 20 - 4 - 1 + 1 (devolvido para revenda) = 16; queijo: 5 - 2 - 1 + 2 (cancelamento) = 4
        UUID inativo = novoProduto(loja1, "UN", "5.00", "7", "Item descontinuado");
        jdbc.update("update produto set ativo = false where id = ?", inativo);
        UUID semMovimento = UUID.randomUUID();
        jdbc.update("insert into produto (id, loja_id, sku, descricao, unidade, preco_atual) values (?,?,?,?,?,?)",
                semMovimento, loja1, "SKU-" + semMovimento, "Zebra sem saldo", "UN", new BigDecimal("3.00"));

        mvc.perform(get("/api/v1/lojas/{l}/relatorios/estoque", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.itens.length()").value(3))
                .andExpect(jsonPath("$.itens[?(@.sku=='SKU-" + arroz + "')].saldo").value(16.0))
                .andExpect(jsonPath("$.itens[?(@.sku=='SKU-" + queijo + "')].saldo").value(4.0))
                .andExpect(jsonPath("$.itens[?(@.sku=='SKU-" + queijo + "')].valorVenda").value(160.00))
                .andExpect(jsonPath("$.itens[?(@.sku=='SKU-" + semMovimento + "')].saldo").value(0.0))
                .andExpect(jsonPath("$.totais.produtos").value(3))
                .andExpect(jsonPath("$.totais.semSaldo").value(1))
                .andExpect(jsonPath("$.totais.valorVenda").value(320.00));
        // com inativos entram o produto e o saldo dele
        mvc.perform(get("/api/v1/lojas/{l}/relatorios/estoque", loja1).param("incluirInativos", "true")
                .header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.itens.length()").value(4))
                .andExpect(jsonPath("$.totais.valorVenda").value(355.00));
        mvc.perform(get("/api/v1/lojas/{l}/relatorios/estoque", loja1).param("q", "queijo").header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.itens.length()").value(1));
        // o saldo do relatório é o do razão
        assertThat(jdbc.queryForObject("select sum(quantidade) from estoque_movimento where produto_id = ?", BigDecimal.class, arroz))
                .isEqualByComparingTo("-4");
        // outra loja não enxerga os produtos desta
        mvc.perform(get("/api/v1/lojas/{l}/relatorios/estoque", loja2).header("Authorization", "Bearer " + outraLoja))
                .andExpect(jsonPath("$.itens.length()").value(0)).andExpect(jsonPath("$.totais.valorVenda").value(0.00));
    }

    @Test
    void saldoNegativoApareceNoRelatorio() throws Exception {
        jdbc.update("update estoque_saldo set quantidade = -2 where produto_id = ?", arroz);
        mvc.perform(get("/api/v1/lojas/{l}/relatorios/estoque", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.totais.comSaldoNegativo").value(1))
                .andExpect(jsonPath("$.itens[?(@.sku=='SKU-" + arroz + "')].valorVenda").value(-20.00));
    }

    // ---------- fechamentos ----------

    @Test
    void fechamentosBatemComOsTurnosEComAsVendasDoPeriodo() throws Exception {
        mvc.perform(relatorio(gerente, "fechamentos", hoje, hoje))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totais.quantidade").value(2))
                .andExpect(jsonPath("$.totais.esperado").value(230.00))
                .andExpect(jsonPath("$.totais.contado").value(228.00))
                .andExpect(jsonPath("$.totais.diferenca").value(-2.00))
                .andExpect(jsonPath("$.totais.comDiferenca").value(1))
                .andExpect(jsonPath("$.turnosAbertos").value(0))
                .andExpect(jsonPath("$.fechamentos[?(@.terminal=='PDV-1')].diferenca").value(-2.00))
                .andExpect(jsonPath("$.fechamentos[?(@.terminal=='PDV-1')].justificativa").value("Troco errado na manhã"))
                .andExpect(jsonPath("$.fechamentos[?(@.terminal=='PDV-2')].devolucoes").value(10.00));

        // o total do relatório é a soma das linhas gravadas nos fechamentos
        assertThat(jdbc.queryForObject("select sum(esperado) from fechamento_turno where loja_id = ?", BigDecimal.class, loja1)).isEqualByComparingTo("230.00");
        // o dinheiro das vendas dos fechamentos é o dinheiro líquido do relatório de vendas (recebido - troco)
        JsonNode vendas = corpo(mvc.perform(relatorio(gerente, "vendas", hoje, hoje)));
        JsonNode fech = corpo(mvc.perform(relatorio(gerente, "fechamentos", hoje, hoje)));
        assertThat(fech.get("totais").get("vendasDinheiro").decimalValue())
                .isEqualByComparingTo(meio(vendas, "DINHEIRO").get("recebido").decimalValue());
        assertThat(fech.get("totais").get("cartaoDebito").decimalValue())
                .isEqualByComparingTo(meio(vendas, "CARTAO_DEBITO").get("recebido").decimalValue());
        assertThat(fech.get("totais").get("cartaoCredito").decimalValue())
                .isEqualByComparingTo(meio(vendas, "CARTAO_CREDITO").get("recebido").decimalValue());
        assertThat(fech.get("totais").get("pix").decimalValue())
                .isEqualByComparingTo(meio(vendas, "PIX").get("recebido").decimalValue());
    }

    @Test
    void turnoAindaAbertoNaoEntraNosTotaisMasEhContado() throws Exception {
        String outro = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        abrirTurno(outro, "PDV-3", "50.00");
        mvc.perform(relatorio(gerente, "fechamentos", hoje, hoje))
                .andExpect(jsonPath("$.totais.quantidade").value(2))
                .andExpect(jsonPath("$.turnosAbertos").value(1));
        mvc.perform(relatorio(gerente, "fechamentos", hoje.minusDays(3), hoje.minusDays(1)))
                .andExpect(jsonPath("$.totais.quantidade").value(0))
                .andExpect(jsonPath("$.turnosAbertos").value(0));
    }

    // ---------- CSV ----------

    @Test
    void csvDeVendasPorDiaEPorMeioTemTotalIgualAoRelatorioEFicaAuditado() throws Exception {
        var porDia = mvc.perform(relatorio(gerente, "vendas/csv", hoje, hoje)).andExpect(status().isOk()).andReturn().getResponse();
        assertThat(porDia.getContentType()).startsWith("text/csv");
        assertThat(porDia.getHeader("Content-Disposition")).contains("attachment").contains("vendas-por-dia-" + hoje);
        byte[] bruto = porDia.getContentAsByteArray();
        assertThat(bruto[0]).isEqualTo((byte) 0xEF);   // BOM para o Excel abrir em UTF-8
        String[] linhas = new String(bruto, 3, bruto.length - 3, StandardCharsets.UTF_8).split("\r\n");
        assertThat(linhas[0]).isEqualTo("dia;vendas;vendido;devolvido;liquido");
        assertThat(linhas[1]).isEqualTo(hoje + ";3;168,00;90,00;78,00");
        assertThat(linhas[2]).isEqualTo("TOTAL;3;168,00;90,00;78,00");

        String porMeio = mvc.perform(relatorio(gerente, "vendas/csv", hoje, hoje).param("visao", "MEIO"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(porMeio).contains("DINHEIRO;40,00;10,00;30,00\r\n").contains("CARTAO_CREDITO;48,00;0,00;48,00\r\n")
                .contains("TOTAL;168,00;90,00;78,00\r\n");
        mvc.perform(relatorio(gerente, "vendas/csv", hoje, hoje).param("visao", "XYZ"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("VISAO_INVALIDA"));

        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'RELATORIO_EXPORTADO' and alvo_id = 'VENDAS_DIA'",
                Integer.class, loja1)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'RELATORIO_EXPORTADO' and alvo_id = 'VENDAS_MEIO'",
                Integer.class, loja1)).isEqualTo(1);
    }

    @Test
    void csvDeEstoqueEFechamentosTemTotalESanitizaTextoDigitadoContraFormula() throws Exception {
        jdbc.update("update produto set descricao = ? where id = ?", "=HYPERLINK(\"http://x\";\"y\")", queijo);
        String estoque = mvc.perform(get("/api/v1/lojas/{l}/relatorios/estoque/csv", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(estoque).contains("sku;descricao;unidade;ativo;saldo;preco_atual;valor_venda\r\n")
                .contains(";\"'=HYPERLINK(\"\"http://x\"\";\"\"y\"\")\";KG;SIM;4,000;40,00;160,00\r\n")
                .contains("TOTAL;;;;;;320,00\r\n")
                .doesNotContain(";=HYPERLINK");

        String fech = mvc.perform(relatorio(gerente, "fechamentos/csv", hoje, hoje))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(fech).contains("fechado_em;terminal;operador;").contains(";-2,00;Troco errado na manhã;")
                .contains("TOTAL;;;;40,00;;;;;230,00;228,00;-2,00;;50,00;48,00;30,00\r\n");
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'RELATORIO_EXPORTADO'", Integer.class, loja1))
                .isEqualTo(2);
    }

    // ---------- apoio ----------

    JsonNode meio(JsonNode vendas, String meio) {
        for (JsonNode m : vendas.get("porMeio")) {
            if (m.get("meio").asText().equals(meio)) {
                return m;
            }
        }
        throw new AssertionError("meio ausente: " + meio);
    }

    org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder relatorio(String token, String nome, LocalDate de, LocalDate ate) {
        return get("/api/v1/lojas/{l}/relatorios/" + nome, loja1).param("de", de.toString()).param("ate", ate.toString())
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

    ResultActions fechar(String token, String turnoId, String chave, String contado, String justificativa) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"valorContado\":" + contado
                + (justificativa == null ? "" : ",\"justificativa\":\"" + justificativa + "\"") + "}";
        return mvc.perform(post("/api/v1/lojas/{l}/caixa/turnos/{t}/fechar", loja1, turnoId).header("Authorization", "Bearer " + token)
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
