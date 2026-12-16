package br.com.mercadinho.api.dashboard;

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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * REL-02. Monta uma massa com devolução, cancelamento, título de cartão com baixa parcial e estorno, fiado com baixa
 * parcial, contas a pagar e um turno aberto, e confere que cada indicador do dashboard é o número da fonte de origem,
 * que vendas e liquidação não se somam e que loja e permissão são validadas na API. PostgreSQL isolado, migrações reais.
 */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class DashboardIntegracaoTest {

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
    String gerenteOutraLoja;
    String turnoCaixa;
    String turnoGerente;
    UUID arroz;
    UUID queijo;
    LocalDate hoje;
    JsonNode tituloCartao;
    JsonNode tituloFiado;
    String parcelaFiado;

    /**
     * Massa: a mesma do REL-01 (vendido 168,00; devolvido 90,00; líquido 78,00; três vendas; dois turnos fechados, um com
     * falta de 2,00) mais: turno aberto com fundo de 50,00 e uma venda de 40,00 toda a prazo (fiado) de um cliente
     * com baixa parcial de 15,00; título do cartão de 48,00 (taxa 2,00) com duas baixas e o estorno de uma delas;
     * despesas de 30,00 (vencida) e 20,00 (a vencer); queijo com mínimo de 10.
     */
    @BeforeEach
    void massa() throws Exception {
        hoje = LocalDate.now(FUSO);
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
        caixa = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        gerente = entrar(criarUsuario(loja1, PerfisPadrao.GERENTE), loja1);
        gerenteOutraLoja = entrar(criarUsuario(loja2, PerfisPadrao.GERENTE), loja2);
        arroz = novoProduto(loja1, "UN", "10.00", "20", "Arroz 5kg");
        queijo = novoProduto(loja1, "KG", "40.00", "5", "Queijo minas");
        turnoCaixa = abrirTurno(caixa, "PDV-1", "100.00");
        turnoGerente = abrirTurno(gerente, "PDV-2", "100.00");

        JsonNode v1 = corpo(vender(caixa, "v-1", turnoCaixa, "[" + item(arroz, "4", null) + "]",
                "[" + pag("DINHEIRO", "50.00", null) + "]").andExpect(status().isCreated()));
        JsonNode v2 = corpo(vender(caixa, "v-2", turnoCaixa, "[" + item(queijo, "2", null) + "]",
                "[" + pag("PIX", "30.00", "pix-1") + "," + pag("CARTAO_DEBITO", "50.00", "nsu-1") + "]").andExpect(status().isCreated()));
        JsonNode v3 = corpo(vender(gerente, "v-3", turnoGerente, "[" + item(arroz, "1", "2.00") + "," + item(queijo, "1", null) + "]",
                "[" + pag("CARTAO_CREDITO", "48.00", "nsu-2") + "]").andExpect(status().isCreated()));
        // os pagamentos em Pix e débito da venda que será cancelada também têm título (a apuração confere vendas em cartão e Pix com títulos)
        for (int i = 0; i < 2; i++) {
            JsonNode pg = v2.get("pagamentos").get(i);
            financeiro(gerente, "/contas-receber/pagamentos", "{\"pagamentoId\":\"" + pg.get("id").asText() + "\",\"chaveOperacao\":\"tit-v2-" + i
                    + "\",\"intermediario\":\"Adquirente X\",\"liquidado\":false,\"parcelas\":[{\"vencimento\":\"" + hoje.plusDays(1)
                    + "\",\"valorBruto\":" + pg.get("valor").decimalValue().toPlainString() + ",\"taxa\":0.00}]}").andExpect(status().isCreated());
        }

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
        fechar(caixa, turnoCaixa, "f-1", "138.00", "Troco errado na manhã").andExpect(status().isCreated());
        fechar(gerente, turnoGerente, "f-2", "90.00", null).andExpect(status().isCreated());

        // título do cartão: baixa parcial de 20,00 e uma segunda de 6,00 estornada
        tituloCartao = corpo(financeiro(gerente, "/contas-receber/pagamentos", "{\"pagamentoId\":\""
                + v3.get("pagamentos").get(0).get("id").asText() + "\",\"chaveOperacao\":\"tit-1\",\"intermediario\":\"Adquirente X\","
                + "\"liquidado\":false,\"parcelas\":[{\"vencimento\":\"" + hoje.plusDays(30) + "\",\"valorBruto\":48.00,\"taxa\":2.00}]}")
                .andExpect(status().isCreated()));
        String parcelaCartao = tituloCartao.get("parcelas").get(0).get("id").asText();
        receber(tituloCartao, parcelaCartao, "rec-1", "20.00", "TRANSFERENCIA", null).andExpect(status().isCreated());
        JsonNode baixa2 = corpo(receber(tituloCartao, parcelaCartao, "rec-2", "6.00", "TRANSFERENCIA", null).andExpect(status().isCreated()));
        mvc.perform(post(urlConta(tituloCartao) + "/baixas/" + baixa2.get("baixa").get("id").asText() + "/estornos")
                .header("Authorization", "Bearer " + gerente).contentType(MediaType.APPLICATION_JSON)
                .content("{\"chaveOperacao\":\"est-1\",\"motivo\":\"Lançada em duplicidade\"}")).andExpect(status().isCreated());

        // turno aberto e fiado com baixa parcial
        String operador3 = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        String turnoAberto = abrirTurno(operador3, "PDV-3", "50.00");
        UUID cliente = novoCliente();
        // venda de 40,00 toda a prazo: o título nasce com a venda e o numerário do turno não muda
        JsonNode v4 = corpo(mvc.perform(post("/api/v1/lojas/{l}/vendas", loja1).header("Authorization", "Bearer " + operador3)
                .contentType(MediaType.APPLICATION_JSON).content("{\"chaveOperacao\":\"v-4\",\"turnoId\":\"" + turnoAberto + "\",\"itens\":["
                        + item(queijo, "1", null) + "],\"pagamentos\":[],\"clienteId\":\"" + cliente + "\",\"fiado\":{\"valor\":40.00}}"))
                .andExpect(status().isCreated()));
        JsonNode lista = corpo(mvc.perform(get("/api/v1/lojas/{l}/financeiro/contas-receber", loja1).param("origem", "FIADO")
                .param("vendaId", v4.get("id").asText()).header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        tituloFiado = corpo(mvc.perform(get("/api/v1/lojas/{l}/financeiro/contas-receber/{c}", loja1, lista.get(0).get("id").asText())
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        parcelaFiado = tituloFiado.get("parcelas").get(0).get("id").asText();
        receber(tituloFiado, parcelaFiado, "rec-fi-1", "15.00", "PIX", "TX-FIADO-1").andExpect(status().isCreated());

        // contas a pagar: 30,00 vencida há 2 dias e 20,00 a vencer
        financeiro(gerente, "/contas-pagar/despesas", "{\"chaveOperacao\":\"desp-1\",\"descricao\":\"Aluguel da loja\",\"categoria\":\"Aluguel\","
                + "\"parcelas\":[{\"vencimento\":\"" + hoje.minusDays(2) + "\",\"valor\":30.00},{\"vencimento\":\"" + hoje.plusDays(5)
                + "\",\"valor\":20.00}]}").andExpect(status().isCreated());

        mvc.perform(put("/api/v1/lojas/{l}/estoque/produtos/{p}/politica", loja1, queijo).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"estoqueMinimo\":10,\"controlaValidade\":false}")).andExpect(status().isOk());
    }

    // ---------- vendas: o painel é o relatório de origem ----------

    @Test
    void vendasDoPainelSaoAsDoRelatorioComDevolucaoEEstorno() throws Exception {
        JsonNode d = dashboard(gerente, loja1, hoje, hoje);
        JsonNode rel = corpo(mvc.perform(get("/api/v1/lojas/{l}/relatorios/vendas", loja1).param("de", hoje.toString())
                .param("ate", hoje.toString()).header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));

        assertThat(valor(d, "vendas_liquidas")).isEqualByComparingTo(rel.get("totais").get("liquido").decimalValue());
        assertThat(valor(d, "vendas_liquidas")).isEqualByComparingTo("118.00"); // 168,00 + 40,00 (v4, a prazo) - 90,00
        assertThat(valor(d, "numero_vendas")).isEqualByComparingTo("4");
        assertThat(valor(d, "ticket_medio")).isEqualByComparingTo("29.50");     // 118,00 / 4
        assertThat(d.get("periodo").get("fuso").asText()).isEqualTo("America/Sao_Paulo");
        assertThat(d.get("atualizadoEm").asText()).isNotBlank();
        // as conferências entre as fontes fecham com devolução, cancelamento, estorno e baixa parcial
        assertThat(d.get("conferencias").size()).isGreaterThanOrEqualTo(3);
        for (JsonNode c : d.get("conferencias")) {
            if ("APURACAO_ITENS_SEM_CUSTO".equals(c.get("codigo").asText())) {
                continue; // aviso de custo incompleto (estoque sem recebimento anterior), não divergência entre fontes
            }
            assertThat(c.get("diferenca").decimalValue()).as(c.get("codigo").asText()).isEqualByComparingTo("0");
        }
    }

    @Test
    void cadaIndicadorDocumentaFormulaFonteReferenciaEOrigem() throws Exception {
        JsonNode d = dashboard(gerente, loja1, hoje, hoje);
        assertThat(d.get("indicadores").size()).isGreaterThanOrEqualTo(15);
        for (JsonNode i : d.get("indicadores")) {
            String chave = i.get("chave").asText();
            assertThat(i.get("fonte").asText()).as(chave + " fonte").isNotBlank();
            assertThat(i.get("referencia").asText()).as(chave + " referencia").isNotBlank();
            assertThat(i.get("origem").get("relatorio").asText()).as(chave + " origem").isNotBlank();
            if (i.get("estado").asText().equals("DISPONIVEL")) {
                assertThat(i.get("formula").asText()).as(chave + " formula").isNotBlank();
            }
        }
        assertThat(indicador(d, "vendas_liquidas").get("origem").get("relatorio").asText()).isEqualTo("VENDAS");
        assertThat(indicador(d, "caixa_diferenca").get("origem").get("relatorio").asText()).isEqualTo("FECHAMENTOS");
        assertThat(indicador(d, "estoque_baixo").get("origem").get("relatorio").asText()).isEqualTo("ALERTAS_ESTOQUE");
        assertThat(indicador(d, "contas_receber").get("origem").get("relatorio").asText()).isEqualTo("CONTAS_RECEBER");
    }

    // ---------- caixa: separa venda de entrada ----------

    @Test
    void caixaTemPosicaoDosTurnosAbertosEEntradasIguaisAApuracao() throws Exception {
        JsonNode d = dashboard(gerente, loja1, hoje, hoje);
        // turno aberto: só o fundo; o Pix da venda e o recebimento de fiado em Pix não entram no numerário
        assertThat(valor(d, "caixa_posicao")).isEqualByComparingTo("50.00");
        assertThat(valor(d, "caixa_diferenca")).isEqualByComparingTo("-2.00");

        JsonNode ap = corpo(mvc.perform(get("/api/v1/lojas/{l}/financeiro/apuracao", loja1).param("de", hoje.toString())
                .param("ate", hoje.toString()).header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        assertThat(valor(d, "caixa_entradas")).isEqualByComparingTo(ap.get("caixa").get("entradas").decimalValue());
        assertThat(valor(d, "caixa_saidas")).isEqualByComparingTo(ap.get("caixa").get("saidas").decimalValue());
    }

    // ---------- financeiro: fiado no saldo a receber, liquidação no caixa, sem dupla contagem ----------

    @Test
    void financeiroBateComAsFontesEFiadoFicaNoSaldoAReceber() throws Exception {
        JsonNode d = dashboard(gerente, loja1, hoje, hoje);
        assertThat(valor(d, "contas_pagar")).isEqualByComparingTo("50.00");
        assertThat(valor(d, "contas_pagar_vencidas")).isEqualByComparingTo("30.00");
        assertThat(valor(d, "fiado_em_aberto")).isEqualByComparingTo("25.00");    // 40,00 - 15,00

        JsonNode faixas = corpo(mvc.perform(get("/api/v1/lojas/{l}/financeiro/contas-receber/faixas-atraso", loja1)
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        assertThat(valor(d, "contas_receber")).isEqualByComparingTo(faixas.get("saldoTotal").decimalValue());
        assertThat(valor(d, "contas_receber_vencidas")).isEqualByComparingTo(faixas.get("saldoVencido").decimalValue());
        // o fiado está dentro do saldo a receber, e o estorno devolveu a segunda baixa do cartão ao saldo
        assertThat(valor(d, "contas_receber")).isGreaterThanOrEqualTo(valor(d, "fiado_em_aberto"));
    }

    @Test
    void liquidarFiadoMudaCaixaESaldoMasNaoAsVendas() throws Exception {
        JsonNode antes = dashboard(gerente, loja1, hoje, hoje);
        receber(tituloFiado, parcelaFiado, "rec-fi-2", "10.00", "PIX", "TX-FIADO-2").andExpect(status().isCreated());
        JsonNode depois = dashboard(gerente, loja1, hoje, hoje);

        assertThat(valor(depois, "vendas_liquidas")).isEqualByComparingTo(valor(antes, "vendas_liquidas"));
        assertThat(valor(depois, "numero_vendas")).isEqualByComparingTo(valor(antes, "numero_vendas"));
        assertThat(valor(depois, "fiado_em_aberto")).isEqualByComparingTo(valor(antes, "fiado_em_aberto").subtract(new BigDecimal("10.00")));
        assertThat(valor(depois, "caixa_recebimentos")).isEqualByComparingTo(valor(antes, "caixa_recebimentos").add(new BigDecimal("10.00")));
        for (JsonNode c : depois.get("conferencias")) {
            if ("APURACAO_ITENS_SEM_CUSTO".equals(c.get("codigo").asText())) {
                continue;
            }
            assertThat(c.get("diferenca").decimalValue()).as(c.get("codigo").asText()).isEqualByComparingTo("0");
        }
    }

    // ---------- estoque ----------

    @Test
    void estoqueBaixoEVencimentosVemDosAlertas() throws Exception {
        JsonNode d = dashboard(gerente, loja1, hoje, hoje);
        assertThat(valor(d, "estoque_baixo")).isEqualByComparingTo("1");
        assertThat(d.get("detalhes").get("estoqueBaixo").get(0).get("sku").asText()).isEqualTo("SKU-" + queijo);
        assertThat(valor(d, "vencimentos_proximos")).isEqualByComparingTo("0");
        assertThat(indicador(d, "vencimentos_proximos").get("mensagem").asText()).contains("Nenhum lote vence");
        JsonNode alertas = corpo(mvc.perform(get("/api/v1/lojas/{l}/estoque/alertas", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk()));
        assertThat(valor(d, "estoque_baixo")).isEqualByComparingTo(String.valueOf(alertas.get("abaixoDoMinimo").size()));
    }

    // ---------- ausência de dados, fonte indisponível e margem ----------

    @Test
    void periodoSemMovimentoEhSemDadosENaoZeroEMargemSoComCustoConhecido() throws Exception {
        JsonNode d = dashboard(gerente, loja1, hoje.minusDays(40), hoje.minusDays(30));
        for (String chave : new String[] {"vendas_liquidas", "numero_vendas", "ticket_medio"}) {
            assertThat(indicador(d, chave).get("estado").asText()).as(chave).isEqualTo("SEM_DADOS");
            assertThat(indicador(d, chave).get("valor").isNull()).as(chave).isTrue();
            assertThat(indicador(d, chave).get("mensagem").asText()).as(chave).isNotBlank();
        }
        // o critério padrão é o custo médio; produto vendido sem custo conhecido deixa a margem indisponível, com o motivo
        JsonNode margem = indicador(dashboard(gerente, loja1, hoje, hoje), "margem_bruta");
        assertThat(margem.get("estado").asText()).isEqualTo("INDISPONIVEL");
        assertThat(margem.get("valor").isNull()).isTrue();
        assertThat(margem.get("mensagem").asText()).contains("sem custo conhecido");
    }

    @Test
    void fonteIndisponivelDerrubaSoOsIndicadoresDelaEOsOutrosContinuam() throws Exception {
        jdbc.execute("alter table conta_pagar_parcela rename to conta_pagar_parcela_fora");
        try {
            JsonNode d = dashboard(gerente, loja1, hoje, hoje);
            assertThat(indicador(d, "contas_pagar").get("estado").asText()).isEqualTo("INDISPONIVEL");
            assertThat(indicador(d, "contas_pagar").get("valor").isNull()).isTrue();
            assertThat(indicador(d, "contas_pagar").get("mensagem").asText()).contains("não respondeu");
            // nenhum detalhe interno da falha chega ao cliente
            assertThat(indicador(d, "contas_pagar").get("mensagem").asText()).doesNotContain("conta_pagar").doesNotContain("SQL");
            assertThat(indicador(d, "vendas_liquidas").get("estado").asText()).isEqualTo("DISPONIVEL");
            assertThat(indicador(d, "contas_receber").get("estado").asText()).isEqualTo("DISPONIVEL");
        } finally {
            jdbc.execute("alter table conta_pagar_parcela_fora rename to conta_pagar_parcela");
        }
    }

    // ---------- acesso por loja e permissão ----------

    @Test
    void apiBloqueiaOutraLojaSemPermissaoSemSessaoEPeriodoInvalido() throws Exception {
        // gerente da loja 2 consultando a loja 1
        mvc.perform(consulta(gerenteOutraLoja, loja1, hoje, hoje)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("ACESSO_NEGADO"));
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'ACESSO_OUTRA_LOJA'", Integer.class, loja2))
                .isEqualTo(1);
        // operador de caixa não tem RELATORIO_CONSULTAR
        mvc.perform(consulta(caixa, loja1, hoje, hoje)).andExpect(status().isForbidden());
        // sem sessão
        mvc.perform(get("/api/v1/lojas/{l}/dashboard", loja1).param("de", hoje.toString()).param("ate", hoje.toString()))
                .andExpect(status().isUnauthorized());
        // período inválido
        mvc.perform(consulta(gerente, loja1, hoje, hoje.minusDays(1))).andExpect(status().isBadRequest());
        mvc.perform(consulta(gerente, loja1, hoje.minusDays(400), hoje)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/lojas/{l}/dashboard", loja1).header("Authorization", "Bearer " + gerente)).andExpect(status().isBadRequest());
    }

    @Test
    void outraLojaVeSoOsProprioNumerosSemVazamento() throws Exception {
        JsonNode d = dashboard(gerenteOutraLoja, loja2, hoje, hoje);
        assertThat(indicador(d, "vendas_liquidas").get("estado").asText()).isEqualTo("SEM_DADOS");
        assertThat(valor(d, "estoque_baixo")).isEqualByComparingTo("0");
        assertThat(indicador(d, "contas_pagar").get("estado").asText()).isEqualTo("SEM_DADOS");
        assertThat(indicador(d, "fiado_em_aberto").get("estado").asText()).isEqualTo("SEM_DADOS");
        assertThat(d.get("detalhes").get("estoqueBaixo").size()).isZero();
    }

    // ---------- apoio ----------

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

    MockHttpServletRequestBuilder consulta(String token, UUID loja, LocalDate de, LocalDate ate) {
        return get("/api/v1/lojas/{l}/dashboard", loja).param("de", de.toString()).param("ate", ate.toString())
                .header("Authorization", "Bearer " + token);
    }

    JsonNode dashboard(String token, UUID loja, LocalDate de, LocalDate ate) throws Exception {
        return corpo(mvc.perform(consulta(token, loja, de, ate)).andExpect(status().isOk()));
    }

    String urlConta(JsonNode conta) {
        return "/api/v1/lojas/" + loja1 + "/financeiro/contas-receber/" + conta.get("id").asText();
    }

    ResultActions receber(JsonNode conta, String parcelaId, String chave, String valor, String meio, String referencia) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"valor\":" + valor + ",\"meio\":\"" + meio + "\""
                + (referencia == null ? "" : ",\"referenciaExterna\":\"" + referencia + "\"") + "}";
        return mvc.perform(post(urlConta(conta) + "/parcelas/" + parcelaId + "/baixas").header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    ResultActions financeiro(String token, String caminho, String corpo) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/financeiro" + caminho, loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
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

    UUID novoCliente() {
        UUID id = UUID.randomUUID();
        UUID usuario = jdbc.queryForObject("select usuario_id from vinculo_loja where loja_id = ? limit 1", UUID.class, loja1);
        String doc = String.format("%014d", Math.abs(id.getMostSignificantBits() % 100000000000000L));
        jdbc.update("insert into cliente (id, loja_id, nome, nome_normalizado, documento, criado_por) values (?,?,?,?,?,?)",
                id, loja1, "Cliente " + id, "cliente " + id, doc, usuario);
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
