package br.com.mercadinho.api.financeiro;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import br.com.mercadinho.api.acesso.PerfisPadrao;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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

/** FIN-01. Dados sintéticos; PostgreSQL isolado com as migrações Flyway reais. */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class ContaPagarIntegracaoTest {

    static final String SENHA = "senha-de-teste-123";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired PerfisPadrao perfisPadrao;
    @Autowired ObjectMapper json;
    @Autowired ContaPagarService service;

    UUID loja1;
    UUID loja2;
    String gerente;
    String caixa;
    String estoquista;
    String gerente2;
    UUID fornecedor;
    UUID produto;
    LocalDate hoje;

    @BeforeEach
    void cenario() throws Exception {
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
        gerente = entrar(criarUsuario(loja1, PerfisPadrao.GERENTE), loja1);
        caixa = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        estoquista = entrar(criarUsuario(loja1, PerfisPadrao.ESTOQUISTA), loja1);
        gerente2 = entrar(criarUsuario(loja2, PerfisPadrao.GERENTE), loja2);
        fornecedor = novoFornecedor(gerente, loja1, "Distribuidora " + UUID.randomUUID());
        produto = novoProduto(loja1);
        hoje = service.hoje(loja1);
    }

    // ---------- critério: compra a prazo gera a obrigação uma vez ----------

    @Test
    void compraAPrazoGeraObrigacaoUmaUnicaVez() throws Exception {
        JsonNode pedido = pedidoAprovado();
        String corpo = compra(pedido, "c1", parcela(hoje.plusDays(15), "300.00"), parcela(hoje.plusDays(30), "200.50"));

        JsonNode conta = corpo(postar(gerente, "/contas-pagar/compras", corpo).andExpect(status().isCreated()));
        assertThat(conta.get("origem").asText()).isEqualTo("COMPRA");
        assertThat(conta.get("valorTotal").decimalValue()).isEqualByComparingTo("500.50");
        assertThat(conta.get("saldo").decimalValue()).isEqualByComparingTo("500.50");
        assertThat(conta.get("situacao").asText()).isEqualTo("ABERTA");
        assertThat(conta.get("fornecedorId").asText()).isEqualTo(fornecedor.toString());
        assertThat(conta.get("parcelas")).hasSize(2);
        assertThat(conta.get("parcelas").get(0).get("numero").asInt()).isEqualTo(1);

        // reenvio idempotente devolve a original, sem nova obrigação
        JsonNode igual = corpo(postar(gerente, "/contas-pagar/compras", corpo).andExpect(status().isOk()));
        assertThat(igual.get("id").asText()).isEqualTo(conta.get("id").asText());
        // outra chave para o mesmo pedido não gera segunda obrigação
        postar(gerente, "/contas-pagar/compras", compra(pedido, "c2", parcela(hoje.plusDays(15), "500.50")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("OBRIGACAO_JA_GERADA"));
        // mesma chave com outro conteúdo
        postar(gerente, "/contas-pagar/compras", compra(pedido, "c1", parcela(hoje.plusDays(15), "999.00")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("CHAVE_OPERACAO_REUTILIZADA"));
        assertThat(jdbc.queryForObject("select count(*) from conta_pagar where loja_id = ?", Integer.class, loja1)).isEqualTo(1);
    }

    @Test
    void requisicoesSimultaneasParaOMesmoPedidoGeramUmaObrigacao() throws Exception {
        JsonNode pedido = pedidoAprovado();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Integer>> f = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                String chave = i % 2 == 0 ? "mesma" : "outra-" + i;
                f.add(pool.submit(() -> postar(gerente, "/contas-pagar/compras",
                        compra(pedido, chave, parcela(hoje.plusDays(10), "100.00"))).andReturn().getResponse().getStatus()));
            }
            int criadas = 0;
            for (Future<Integer> x : f) {
                int s = x.get();
                assertThat(s).isIn(200, 201, 409);
                if (s == 201) {
                    criadas++;
                }
            }
            assertThat(criadas).isEqualTo(1);
        } finally {
            pool.shutdown();
        }
        assertThat(jdbc.queryForObject("select count(*) from conta_pagar where loja_id = ?", Integer.class, loja1)).isEqualTo(1);
    }

    @Test
    void pedidoEmRascunhoOuCanceladoNaoGeraObrigacao() throws Exception {
        JsonNode rascunho = corpo(mvc.perform(post("/api/v1/lojas/{l}/compras/pedidos", loja1)
                .header("Authorization", "Bearer " + gerente).contentType(MediaType.APPLICATION_JSON)
                .content("{\"fornecedorId\":\"" + fornecedor + "\",\"itens\":[{\"produtoId\":\"" + produto
                        + "\",\"quantidade\":1,\"custoUnitario\":4}]}")).andExpect(status().isCreated()));
        postar(gerente, "/contas-pagar/compras", compra(rascunho, "r1", parcela(hoje.plusDays(5), "4.00")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("PEDIDO_NAO_FATURAVEL"));
        postar(gerente, "/contas-pagar/compras", "{\"pedidoId\":\"" + UUID.randomUUID() + "\",\"chaveOperacao\":\"x\","
                + "\"parcelas\":[" + parcela(hoje, "1.00") + "]}").andExpect(status().isNotFound());
    }

    @Test
    void parcelasInvalidasSaoRecusadas() throws Exception {
        JsonNode pedido = pedidoAprovado();
        postar(gerente, "/contas-pagar/compras", compra(pedido, "p1", parcela(hoje, "10.005")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("VALOR_INVALIDO"));
        postar(gerente, "/contas-pagar/compras", compra(pedido, "p2", parcela(hoje, "0")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("VALOR_INVALIDO"));
        postar(gerente, "/contas-pagar/compras", compra(pedido, "p3")).andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("select count(*) from conta_pagar where loja_id = ?", Integer.class, loja1)).isZero();
    }

    // ---------- critério: pagamento parcial mantém o saldo correto ----------

    @Test
    void pagamentoParcialMantemSaldoEQuitacaoFechaAParcela() throws Exception {
        JsonNode conta = contaDeCompra("g1", parcela(hoje.plusDays(10), "100.00"), parcela(hoje.plusDays(40), "50.00"));
        String parcela1 = conta.get("parcelas").get(0).get("id").asText();
        String parcela2 = conta.get("parcelas").get(1).get("id").asText();

        JsonNode r1 = corpo(pagar(gerente, conta, parcela1, "pg1", "30.00", null).andExpect(status().isCreated()));
        assertThat(r1.get("baixa").get("tipo").asText()).isEqualTo("PAGAMENTO");
        assertThat(r1.get("conta").get("valorPago").decimalValue()).isEqualByComparingTo("30.00");
        assertThat(r1.get("conta").get("saldo").decimalValue()).isEqualByComparingTo("120.00");
        assertThat(r1.get("conta").get("situacao").asText()).isEqualTo("PARCIAL");
        assertThat(r1.get("conta").get("parcelas").get(0).get("saldo").decimalValue()).isEqualByComparingTo("70.00");
        assertThat(r1.get("conta").get("parcelas").get(0).get("situacao").asText()).isEqualTo("PARCIAL");

        // acima do saldo da parcela é recusado e nada muda
        pagar(gerente, conta, parcela1, "pg2", "70.01", null).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.codigo").value("VALOR_ACIMA_DO_SALDO"));
        pagar(gerente, conta, parcela1, "pg3", "70.00", null).andExpect(status().isCreated());
        JsonNode meio = corpo(mvc.perform(get(urlConta(conta)).header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        assertThat(meio.get("parcelas").get(0).get("situacao").asText()).isEqualTo("QUITADA");
        assertThat(meio.get("saldo").decimalValue()).isEqualByComparingTo("50.00");
        assertThat(meio.get("situacao").asText()).isEqualTo("PARCIAL");

        pagar(gerente, conta, parcela2, "pg4", "50.00", null).andExpect(status().isCreated());
        JsonNode fim = corpo(mvc.perform(get(urlConta(conta)).header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        assertThat(fim.get("situacao").asText()).isEqualTo("QUITADA");
        assertThat(fim.get("saldo").decimalValue()).isEqualByComparingTo("0");
        assertThat(fim.get("baixas")).hasSize(3);
        // parcela quitada não recebe mais
        pagar(gerente, conta, parcela2, "pg5", "0.01", null).andExpect(status().isUnprocessableEntity());
    }

    @Test
    void reenvioDaMesmaBaixaNaoPagaDeNovoENemSobConcorrencia() throws Exception {
        JsonNode conta = contaDeCompra("g2", parcela(hoje.plusDays(10), "100.00"));
        String parcela = conta.get("parcelas").get(0).get("id").asText();
        pagar(gerente, conta, parcela, "dup", "40.00", null).andExpect(status().isCreated());
        pagar(gerente, conta, parcela, "dup", "40.00", null).andExpect(status().isOk());
        pagar(gerente, conta, parcela, "dup", "41.00", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CHAVE_OPERACAO_REUTILIZADA"));
        assertThat(pagoNoBanco(conta)).isEqualByComparingTo("40.00");

        // pagamentos simultâneos com chaves diferentes nunca passam do saldo de 60,00
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Integer>> f = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                String chave = "sim-" + i;
                f.add(pool.submit(() -> pagar(gerente, conta, parcela, chave, "20.00", null).andReturn().getResponse().getStatus()));
            }
            int aceitos = 0;
            for (Future<Integer> x : f) {
                int s = x.get();
                assertThat(s).isIn(201, 422);
                if (s == 201) {
                    aceitos++;
                }
            }
            assertThat(aceitos).isEqualTo(3);
        } finally {
            pool.shutdown();
        }
        assertThat(pagoNoBanco(conta)).isEqualByComparingTo("100.00");
    }

    @Test
    void pagamentoValidaMeioDataEValor() throws Exception {
        JsonNode conta = contaDeCompra("g3", parcela(hoje.plusDays(10), "100.00"));
        String parcela = conta.get("parcelas").get(0).get("id").asText();
        pagar(gerente, conta, parcela, "v1", "10.00", hoje.plusDays(1)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("DATA_FUTURA"));
        pagar(gerente, conta, parcela, "v2", "0", null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("VALOR_INVALIDO"));
        pagar(gerente, conta, parcela, "v3", "10.001", null).andExpect(status().isBadRequest());
        mvc.perform(post(urlConta(conta) + "/parcelas/" + parcela + "/baixas").header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"chaveOperacao\":\"v4\",\"valor\":10,\"meio\":\"FIADO\"}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("MEIO_INVALIDO"));
        pagar(gerente, conta, UUID.randomUUID().toString(), "v5", "10.00", null).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.codigo").value("PARCELA_NAO_ENCONTRADA"));
        assertThat(pagoNoBanco(conta)).isEqualByComparingTo("0");
    }

    // ---------- critério: estorno recompõe o saldo ----------

    @Test
    void estornoRecompoeOSaldoSemAlterarABaixaOriginal() throws Exception {
        JsonNode conta = contaDeCompra("e1", parcela(hoje.plusDays(10), "100.00"));
        String parcela = conta.get("parcelas").get(0).get("id").asText();
        JsonNode b1 = corpo(pagar(gerente, conta, parcela, "ep1", "60.00", null).andExpect(status().isCreated()));
        String baixa = b1.get("baixa").get("id").asText();
        assertThat(b1.get("conta").get("saldo").decimalValue()).isEqualByComparingTo("40.00");

        JsonNode e = corpo(estornar(gerente, conta, baixa, "es1", "Pagamento em duplicidade").andExpect(status().isCreated()));
        assertThat(e.get("baixa").get("tipo").asText()).isEqualTo("ESTORNO");
        assertThat(e.get("baixa").get("baixaOrigemId").asText()).isEqualTo(baixa);
        assertThat(e.get("baixa").get("valor").decimalValue()).isEqualByComparingTo("60.00");
        assertThat(e.get("conta").get("saldo").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(e.get("conta").get("situacao").asText()).isEqualTo("ABERTA");
        assertThat(e.get("conta").get("baixas")).hasSize(2);

        // reenvio devolve o mesmo estorno; novo estorno da mesma baixa é recusado
        estornar(gerente, conta, baixa, "es1", "Pagamento em duplicidade").andExpect(status().isOk());
        estornar(gerente, conta, baixa, "es2", "Outra tentativa").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("BAIXA_JA_ESTORNADA"));
        // estorno não é estornável, e o motivo é obrigatório
        estornar(gerente, conta, e.get("baixa").get("id").asText(), "es3", "Estornar o estorno").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("BAIXA_NAO_ESTORNAVEL"));
        estornar(gerente, conta, baixa, "es4", " ").andExpect(status().isBadRequest());
        assertThat(pagoNoBanco(conta)).isEqualByComparingTo("0");

        // a parcela volta a aceitar o valor integral
        pagar(gerente, conta, parcela, "ep2", "100.00", null).andExpect(status().isCreated());

        // baixas são imutáveis no banco
        assertThatThrownBy(() -> jdbc.update("update conta_pagar_baixa set valor = 1 where id = ?", UUID.fromString(baixa)))
                .hasMessageContaining("imutável");
        assertThatThrownBy(() -> jdbc.update("delete from conta_pagar_baixa where id = ?", UUID.fromString(baixa)))
                .hasMessageContaining("imutável");
    }

    @Test
    void estornosSimultaneosDaMesmaBaixaRecompoemUmaVez() throws Exception {
        JsonNode conta = contaDeCompra("e2", parcela(hoje.plusDays(10), "100.00"));
        String parcela = conta.get("parcelas").get(0).get("id").asText();
        pagar(gerente, conta, parcela, "ec0", "100.00", null).andExpect(status().isCreated());
        JsonNode atual = corpo(mvc.perform(get(urlConta(conta)).header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        String baixa = atual.get("baixas").get(0).get("id").asText();
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Future<Integer>> f = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                String chave = "ec-" + i;
                f.add(pool.submit(() -> estornar(gerente, conta, baixa, chave, "Estorno simultâneo").andReturn().getResponse().getStatus()));
            }
            int ok = 0;
            for (Future<Integer> x : f) {
                int s = x.get();
                assertThat(s).isIn(201, 409);
                if (s == 201) {
                    ok++;
                }
            }
            assertThat(ok).isEqualTo(1);
        } finally {
            pool.shutdown();
        }
        assertThat(pagoNoBanco(conta)).isEqualByComparingTo("0");
    }

    // ---------- critério: o fluxo distingue realizado de previsto ----------

    @Test
    void fluxoDistingueRealizadoDePrevistoEAcompanhaPagamentoEEstorno() throws Exception {
        JsonNode conta = contaDeCompra("f1", parcela(hoje.plusDays(5), "100.00"), parcela(hoje.plusDays(20), "200.00"));
        String p1 = conta.get("parcelas").get(0).get("id").asText();
        JsonNode despesa = corpo(postar(gerente, "/contas-pagar/despesas", despesa("d1", "Aluguel da loja",
                parcela(hoje.plusDays(5), "1000.00"))).andExpect(status().isCreated()));
        assertThat(despesa.get("origem").asText()).isEqualTo("DESPESA");

        // sem pagamento: tudo previsto, nada realizado
        JsonNode antes = fluxo(gerente, hoje, hoje.plusDays(30));
        assertThat(antes.get("totais").get("saidaRealizada").decimalValue()).isEqualByComparingTo("0");
        assertThat(antes.get("totais").get("saidaPrevista").decimalValue()).isEqualByComparingTo("1300.00");
        assertThat(antes.get("dias")).hasSize(2); // dia +5 (100 + 1000) e dia +20 (200)
        assertThat(antes.get("dias").get(0).get("saidaPrevista").decimalValue()).isEqualByComparingTo("1100.00");

        // pagamento parcial de 40: 40 realizado hoje; previsto cai para 60 no vencimento
        JsonNode pg = corpo(pagar(gerente, conta, p1, "fp1", "40.00", null).andExpect(status().isCreated()));
        JsonNode meio = fluxo(gerente, hoje, hoje.plusDays(30));
        assertThat(meio.get("totais").get("saidaRealizada").decimalValue()).isEqualByComparingTo("40.00");
        assertThat(meio.get("totais").get("saidaPrevista").decimalValue()).isEqualByComparingTo("1260.00");
        assertThat(meio.get("totais").get("saidaProjetada").decimalValue()).isEqualByComparingTo("1300.00");
        assertThat(meio.get("dias").get(0).get("data").asText()).isEqualTo(hoje.toString());
        assertThat(meio.get("dias").get(0).get("pago").decimalValue()).isEqualByComparingTo("40.00");
        assertThat(meio.get("dias").get(0).get("saidaPrevista").decimalValue()).isEqualByComparingTo("0");

        // estorno: o realizado líquido volta a zero e o previsto recupera o saldo original
        estornar(gerente, conta, pg.get("baixa").get("id").asText(), "fe1", "Pagamento lançado na obrigação errada")
                .andExpect(status().isCreated());
        JsonNode depois = fluxo(gerente, hoje, hoje.plusDays(30));
        assertThat(depois.get("totais").get("pago").decimalValue()).isEqualByComparingTo("40.00");
        assertThat(depois.get("totais").get("estornado").decimalValue()).isEqualByComparingTo("40.00");
        assertThat(depois.get("totais").get("saidaRealizada").decimalValue()).isEqualByComparingTo("0");
        assertThat(depois.get("totais").get("saidaPrevista").decimalValue()).isEqualByComparingTo("1300.00");

        // período fora do vencimento não traz previsto; parcela vencida antes do período aparece como vencido
        JsonNode fora = fluxo(gerente, hoje.plusDays(25), hoje.plusDays(30));
        assertThat(fora.get("dias")).isEmpty();
        assertThat(fora.get("totais").get("vencidoAntesDoPeriodo").decimalValue()).isEqualByComparingTo("1300.00");

        mvc.perform(get("/api/v1/lojas/{l}/financeiro/fluxo-caixa?de={d}&ate={a}", loja1, hoje, hoje.plusDays(400))
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/lojas/{l}/financeiro/fluxo-caixa?de={d}&ate={a}", loja1, hoje, hoje.minusDays(1))
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isBadRequest());
    }

    @Test
    void parcelaVencidaFicaMarcadaEmAtrasoEListagemFiltra() throws Exception {
        JsonNode a = contaDeCompra("l1", parcela(hoje.minusDays(3), "80.00"));
        assertThat(a.get("parcelas").get(0).get("emAtraso").asBoolean()).isTrue();
        JsonNode b = corpo(postar(gerente, "/contas-pagar/despesas", despesa("l2", "Energia elétrica",
                parcela(hoje.plusDays(9), "300.00"))).andExpect(status().isCreated()));
        pagar(gerente, a, a.get("parcelas").get(0).get("id").asText(), "l3", "80.00", null).andExpect(status().isCreated());

        listar(gerente, "").andExpect(jsonPath("$.length()").value(2));
        listar(gerente, "?situacao=QUITADA").andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(a.get("id").asText()));
        listar(gerente, "?situacao=ABERTA&origem=DESPESA").andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(b.get("id").asText()))
                .andExpect(jsonPath("$[0].proximoVencimento").value(hoje.plusDays(9).toString()));
        listar(gerente, "?vencimentoDe=" + hoje).andExpect(jsonPath("$.length()").value(1));
        listar(gerente, "?situacao=XYZ").andExpect(status().isBadRequest());
        // a conta quitada não está mais em atraso
        JsonNode quitada = corpo(mvc.perform(get(urlConta(a)).header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        assertThat(quitada.get("parcelas").get(0).get("emAtraso").asBoolean()).isFalse();
    }

    // ---------- acesso, loja e auditoria ----------

    @Test
    void permissoesELojaSaoValidadasNaApiEAcoesSaoAuditadas() throws Exception {
        JsonNode conta = contaDeCompra("a1", parcela(hoje.plusDays(10), "100.00"));
        String parcela = conta.get("parcelas").get(0).get("id").asText();
        JsonNode pg = corpo(pagar(gerente, conta, parcela, "a2", "10.00", null).andExpect(status().isCreated()));

        // caixa e estoquista não gerenciam nem consultam o financeiro
        for (String token : List.of(caixa, estoquista)) {
            postar(token, "/contas-pagar/despesas", despesa("x-" + token.hashCode(), "Despesa", parcela(hoje, "5.00")))
                    .andExpect(status().isForbidden());
            pagar(token, conta, parcela, "x2-" + token.hashCode(), "1.00", null).andExpect(status().isForbidden());
            estornar(token, conta, pg.get("baixa").get("id").asText(), "x3-" + token.hashCode(), "Sem permissão")
                    .andExpect(status().isForbidden());
            mvc.perform(get(urlConta(conta)).header("Authorization", "Bearer " + token)).andExpect(status().isForbidden());
            mvc.perform(get("/api/v1/lojas/{l}/financeiro/fluxo-caixa", loja1).header("Authorization", "Bearer " + token))
                    .andExpect(status().isForbidden());
        }
        // gerente de outra loja: rota de outra loja é negada; na própria loja a obrigação não existe
        mvc.perform(get(urlConta(conta)).header("Authorization", "Bearer " + gerente2)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/financeiro/contas-pagar/{id}", loja2, conta.get("id").asText())
                .header("Authorization", "Bearer " + gerente2)).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/lojas/{l}/financeiro/contas-pagar/{c}/parcelas/{p}/baixas", loja2, conta.get("id").asText(), parcela)
                .header("Authorization", "Bearer " + gerente2).contentType(MediaType.APPLICATION_JSON)
                .content("{\"chaveOperacao\":\"o1\",\"valor\":1,\"meio\":\"PIX\"}")).andExpect(status().isNotFound());
        assertThat(pagoNoBanco(conta)).isEqualByComparingTo("10.00");

        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'CONTA_PAGAR_GERADA'",
                Integer.class, loja1)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'CONTA_PAGAR_BAIXA'",
                Integer.class, loja1)).isEqualTo(1);
    }

    @Test
    void despesaExigeDescricaoEFornecedorDaLoja() throws Exception {
        postar(gerente, "/contas-pagar/despesas", "{\"chaveOperacao\":\"s1\",\"descricao\":\"ab\",\"parcelas\":[" + parcela(hoje, "5.00") + "]}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("DESCRICAO_INVALIDA"));
        postar(gerente, "/contas-pagar/despesas", "{\"chaveOperacao\":\"s2\",\"descricao\":\"Taxa\",\"fornecedorId\":\""
                + UUID.randomUUID() + "\",\"parcelas\":[" + parcela(hoje, "5.00") + "]}").andExpect(status().isNotFound());
        JsonNode ok = corpo(postar(gerente, "/contas-pagar/despesas", despesa("s3", "Taxa bancária", parcela(hoje, "5.00")))
                .andExpect(status().isCreated()));
        assertThat(ok.get("numero").asInt()).isEqualTo(1);
        JsonNode segunda = corpo(postar(gerente, "/contas-pagar/despesas", despesa("s4", "Taxa bancária 2", parcela(hoje, "5.00")))
                .andExpect(status().isCreated()));
        assertThat(segunda.get("numero").asInt()).isEqualTo(2);
    }

    // ---------- apoio ----------

    BigDecimal pagoNoBanco(JsonNode conta) {
        return jdbc.queryForObject("select coalesce(sum(valor_pago), 0) from conta_pagar_parcela where conta_id = ?",
                BigDecimal.class, UUID.fromString(conta.get("id").asText()));
    }

    String parcela(LocalDate vencimento, String valor) {
        return "{\"vencimento\":\"" + vencimento + "\",\"valor\":" + valor + "}";
    }

    String compra(JsonNode pedido, String chave, String... parcelas) {
        return "{\"pedidoId\":\"" + pedido.get("id").asText() + "\",\"chaveOperacao\":\"" + chave
                + "\",\"documentoRef\":\"NF 456\",\"parcelas\":[" + String.join(",", parcelas) + "]}";
    }

    String despesa(String chave, String descricao, String... parcelas) {
        return "{\"chaveOperacao\":\"" + chave + "\",\"descricao\":\"" + descricao + "\",\"categoria\":\"FIXA\",\"parcelas\":["
                + String.join(",", parcelas) + "]}";
    }

    JsonNode contaDeCompra(String chave, String... parcelas) throws Exception {
        return corpo(postar(gerente, "/contas-pagar/compras", compra(pedidoAprovado(), chave, parcelas))
                .andExpect(status().isCreated()));
    }

    JsonNode pedidoAprovado() throws Exception {
        JsonNode p = corpo(mvc.perform(post("/api/v1/lojas/{l}/compras/pedidos", loja1).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"fornecedorId\":\"" + fornecedor + "\",\"itens\":[{\"produtoId\":\""
                        + produto + "\",\"quantidade\":10,\"custoUnitario\":5}]}")).andExpect(status().isCreated()));
        return corpo(mvc.perform(post("/api/v1/lojas/{l}/compras/pedidos/{id}/aprovar", loja1, p.get("id").asText())
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
    }

    String urlConta(JsonNode conta) {
        return "/api/v1/lojas/" + loja1 + "/financeiro/contas-pagar/" + conta.get("id").asText();
    }

    ResultActions postar(String token, String caminho, String corpo) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/financeiro" + caminho, loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    ResultActions pagar(String token, JsonNode conta, String parcelaId, String chave, String valor, LocalDate data) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"valor\":" + valor + ",\"meio\":\"PIX\""
                + (data == null ? "" : ",\"dataPagamento\":\"" + data + "\"") + "}";
        return mvc.perform(post(urlConta(conta) + "/parcelas/" + parcelaId + "/baixas").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    ResultActions estornar(String token, JsonNode conta, String baixaId, String chave, String motivo) throws Exception {
        return mvc.perform(post(urlConta(conta) + "/baixas/" + baixaId + "/estornos").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"chaveOperacao\":\"" + chave + "\",\"motivo\":\"" + motivo + "\"}"));
    }

    JsonNode fluxo(String token, LocalDate de, LocalDate ate) throws Exception {
        return corpo(mvc.perform(get("/api/v1/lojas/{l}/financeiro/fluxo-caixa?de={d}&ate={a}", loja1, de, ate)
                .header("Authorization", "Bearer " + token)).andExpect(status().isOk()));
    }

    ResultActions listar(String token, String query) throws Exception {
        return mvc.perform(get("/api/v1/lojas/{l}/financeiro/contas-pagar" + query, loja1)
                .header("Authorization", "Bearer " + token)).andExpect(status().is(query.contains("XYZ") ? 400 : 200));
    }

    UUID novoFornecedor(String token, UUID loja, String nome) throws Exception {
        JsonNode f = corpo(mvc.perform(post("/api/v1/lojas/{l}/fornecedores", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"nome\":\"" + nome + "\",\"documento\":\"12345678000190\"}"))
                .andExpect(status().isCreated()));
        return UUID.fromString(f.get("id").asText());
    }

    UUID novoProduto(UUID loja) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into produto (id, loja_id, sku, descricao, unidade, preco_atual) values (?,?,?,?,?,?)",
                id, loja, "SKU-" + id, "Produto " + id, "UN", new BigDecimal("9.90"));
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
