package br.com.mercadinho.api.financeiro;

import static org.assertj.core.api.Assertions.assertThat;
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
import java.util.Map;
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

/** FIN-03. Dados sintéticos; PostgreSQL isolado com as migrações Flyway reais. */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class ContaReceberIntegracaoTest {

    static final String SENHA = "senha-de-teste-123";
    static final String CABECALHO = "tipo;meio;referencia;data;data_credito;bruto;taxa;liquido\n";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired PerfisPadrao perfisPadrao;
    @Autowired ObjectMapper json;
    @Autowired ContaReceberService service;

    UUID loja1;
    UUID loja2;
    String caixa;      // operador 1: vende no turno 1
    String caixa2;     // operador 2: recebe em outro turno e terminal
    String gerente;
    String gerente2;
    String turno1;
    String turno2;
    UUID produto;
    LocalDate hoje;

    @BeforeEach
    void cenario() throws Exception {
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
        caixa = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        caixa2 = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        gerente = entrar(criarUsuario(loja1, PerfisPadrao.GERENTE), loja1);
        gerente2 = entrar(criarUsuario(loja2, PerfisPadrao.GERENTE), loja2);
        produto = novoProduto(loja1, "10.00", "1000");
        turno1 = abrirTurno(caixa, "PDV-1", "100.00");
        turno2 = abrirTurno(caixa2, "PDV-2", "50.00");
        hoje = service.hoje(loja1);
    }

    // ---------- critério: venda à vista liquidada não cria saldo em aberto ----------

    @Test
    void vendaAVistaLiquidadaNaoCriaSaldoEmAberto() throws Exception {
        JsonNode venda = vender("v-pix", "2", pix("20.00", "TX-LIQ"));
        String pagamento = venda.get("pagamentos").get(0).get("id").asText();

        JsonNode conta = corpo(postar(gerente, "/contas-receber/pagamentos",
                titulo(pagamento, "t-pix", true, hoje.toString(), "PSP Teste", parcela(hoje, "20.00", "0.10")))
                .andExpect(status().isCreated()));
        assertThat(conta.get("origem").asText()).isEqualTo("PIX");
        assertThat(conta.get("situacao").asText()).isEqualTo("QUITADA");
        assertThat(conta.get("saldo").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(conta.get("valorBruto").decimalValue()).isEqualByComparingTo("20.00");
        assertThat(conta.get("valorLiquido").decimalValue()).isEqualByComparingTo("19.90");
        assertThat(conta.get("baixas")).hasSize(1);
        assertThat(conta.get("baixas").get(0).get("meio").asText()).isEqualTo("PIX");

        // nada em aberto na agenda, nas faixas de atraso, na listagem ou na projeção
        assertThat(faixas(gerente, "").get("saldoTotal").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(lista(gerente, "?situacao=ABERTA")).isEmpty();
        assertThat(lista(gerente, "?situacao=QUITADA")).hasSize(1);
        assertThat(projecao(gerente, hoje, hoje.plusDays(5)).get("totais").get("entradaPrevista").decimalValue())
                .isEqualByComparingTo("0.00");

        // reenvio com a mesma chave devolve o original, sem outro título nem outra baixa
        postar(gerente, "/contas-receber/pagamentos", titulo(pagamento, "t-pix", true, hoje.toString(), "PSP Teste",
                parcela(hoje, "20.00", "0.10"))).andExpect(status().isOk());
        assertThat(contagem("conta_receber")).isEqualTo(1);
        assertThat(contagem("conta_receber_baixa")).isEqualTo(1);

        // dinheiro entra no caixa: não gera título
        JsonNode dinheiro = vender("v-din", "1", "{\"meio\":\"DINHEIRO\",\"valor\":10.00}");
        postar(gerente, "/contas-receber/pagamentos", titulo(dinheiro.get("pagamentos").get(0).get("id").asText(), "t-din", false,
                null, "Ninguém", parcela(hoje, "10.00", "0.00")))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.codigo").value("PAGAMENTO_EM_DINHEIRO"));
    }

    // ---------- critério: cartão parcelado gera agenda única com bruto, taxas e líquido ----------

    @Test
    void cartaoParceladoGeraAgendaUnicaEPreservaBrutoTaxasELiquido() throws Exception {
        JsonNode venda = vender("v-cc", "10", credito("100.00", "NSU-100"));
        String pagamento = venda.get("pagamentos").get(0).get("id").asText();
        String corpo = titulo(pagamento, "t-cc", false, null, "Adquirente X",
                parcela(hoje.plusDays(30), "33.33", "1.00"), parcela(hoje.plusDays(60), "33.33", "1.00"),
                parcela(hoje.plusDays(90), "33.34", "1.01"));

        JsonNode conta = corpo(postar(gerente, "/contas-receber/pagamentos", corpo).andExpect(status().isCreated()));
        assertThat(conta.get("origem").asText()).isEqualTo("CARTAO");
        assertThat(conta.get("intermediario").asText()).isEqualTo("Adquirente X");
        assertThat(conta.get("valorBruto").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(conta.get("taxaTotal").decimalValue()).isEqualByComparingTo("3.01");
        assertThat(conta.get("valorLiquido").decimalValue()).isEqualByComparingTo("96.99");
        assertThat(conta.get("saldo").decimalValue()).isEqualByComparingTo("96.99");
        assertThat(conta.get("parcelas")).hasSize(3);
        assertThat(conta.get("parcelas").get(2).get("valorBruto").decimalValue()).isEqualByComparingTo("33.34");
        assertThat(conta.get("parcelas").get(2).get("taxa").decimalValue()).isEqualByComparingTo("1.01");
        assertThat(conta.get("parcelas").get(2).get("valor").decimalValue()).isEqualByComparingTo("32.33");
        assertThat(conta.get("vendaId").asText()).isEqualTo(venda.get("id").asText());

        // agenda única: reenvio devolve a original; outra chave para o mesmo pagamento é conflito; mesma chave com outro
        // conteúdo também
        assertThat(corpo(postar(gerente, "/contas-receber/pagamentos", corpo).andExpect(status().isOk())).get("id").asText())
                .isEqualTo(conta.get("id").asText());
        postar(gerente, "/contas-receber/pagamentos", titulo(pagamento, "t-cc-2", false, null, "Adquirente X",
                parcela(hoje.plusDays(30), "100.00", "3.00"))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("TITULO_JA_GERADO"));
        postar(gerente, "/contas-receber/pagamentos", titulo(pagamento, "t-cc", false, null, "Adquirente X",
                parcela(hoje.plusDays(30), "100.00", "3.00"))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CHAVE_OPERACAO_REUTILIZADA"));
        assertThat(contagem("conta_receber")).isEqualTo(1);

        // a soma do bruto precisa fechar com o pagamento; débito e Pix não parcelam; taxa não passa do bruto
        JsonNode outra = vender("v-cc2", "5", credito("50.00", "NSU-50"));
        String pg2 = outra.get("pagamentos").get(0).get("id").asText();
        postar(gerente, "/contas-receber/pagamentos", titulo(pg2, "t-2a", false, null, "Adquirente X",
                parcela(hoje.plusDays(30), "49.00", "1.00"))).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.codigo").value("TOTAL_DIVERGENTE_DO_PAGAMENTO"));
        postar(gerente, "/contas-receber/pagamentos", titulo(pg2, "t-2b", false, null, "Adquirente X",
                parcela(hoje.plusDays(30), "50.00", "50.00"))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("TAXA_INVALIDA"));
        JsonNode debito = vender("v-db", "1", "{\"meio\":\"CARTAO_DEBITO\",\"valor\":10.00,\"referenciaExterna\":\"NSU-D1\"}");
        postar(gerente, "/contas-receber/pagamentos", titulo(debito.get("pagamentos").get(0).get("id").asText(), "t-db", false,
                null, "Adquirente X", parcela(hoje.plusDays(1), "5.00", "0.10"), parcela(hoje.plusDays(2), "5.00", "0.10")))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.codigo").value("PARCELAMENTO_NAO_PERMITIDO"));
        // pagamento de outra loja não existe para esta
        postar(gerente2, "/contas-receber/pagamentos", titulo(pagamento, "t-x", false, null, "Adquirente X",
                parcela(hoje, "100.00", "3.00")), loja2).andExpect(status().isNotFound());
    }

    // ---------- critério: baixas simultâneas não excedem o saldo; reenvio não duplica ----------

    @Test
    void baixasSimultaneasNaoExcedemOSaldoEReenvioNaoDuplica() throws Exception {
        JsonNode conta = contaDeCartao("cc-1", "10", "NSU-C1", parcela(hoje.minusDays(1), "100.00", "0.00"));
        String parcela = conta.get("parcelas").get(0).get("id").asText();

        // 8 baixas distintas de 30 contra um saldo de 100: no máximo 3 passam
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Integer>> f = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                String chave = "sim-" + i;
                f.add(pool.submit(() -> receberTransferencia(gerente, conta, parcela, chave, "30.00")
                        .andReturn().getResponse().getStatus()));
            }
            int aceitas = 0;
            for (Future<Integer> x : f) {
                int s = x.get();
                assertThat(s).isIn(201, 422);
                if (s == 201) {
                    aceitas++;
                }
            }
            assertThat(aceitas).isEqualTo(3);
        } finally {
            pool.shutdown();
        }
        assertThat(recebidoNoBanco(conta)).isEqualByComparingTo("90.00");

        // a mesma baixa reenviada, inclusive em paralelo, vale uma vez só
        ExecutorService pool2 = Executors.newFixedThreadPool(6);
        try {
            List<Future<Integer>> f = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                f.add(pool2.submit(() -> receberTransferencia(gerente, conta, parcela, "mesma", "10.00")
                        .andReturn().getResponse().getStatus()));
            }
            int criadas = 0;
            for (Future<Integer> x : f) {
                int s = x.get();
                assertThat(s).isIn(200, 201);
                if (s == 201) {
                    criadas++;
                }
            }
            assertThat(criadas).isEqualTo(1);
        } finally {
            pool2.shutdown();
        }
        assertThat(recebidoNoBanco(conta)).isEqualByComparingTo("100.00");
        receberTransferencia(gerente, conta, parcela, "alem", "0.01").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.codigo").value("VALOR_ACIMA_DO_SALDO"));
        // mesma chave com outro valor
        receberTransferencia(gerente, conta, parcela, "mesma", "20.00").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CHAVE_OPERACAO_REUTILIZADA"));
        assertThat(contagemBaixas(conta)).isEqualTo(4);
        JsonNode atual = obter(gerente, conta);
        assertThat(atual.get("situacao").asText()).isEqualTo("QUITADA");
        assertThat(atual.get("saldo").decimalValue()).isEqualByComparingTo("0.00");
    }

    // ---------- critério: estorno recompõe o saldo ----------

    @Test
    void estornoRecompoeOSaldoSemAlterarABaixaOriginalEComprovanteEhNumerado() throws Exception {
        JsonNode conta = contaDeCartao("cc-2", "10", "NSU-C2", parcela(hoje.plusDays(10), "100.00", "2.00"));
        String parcela = conta.get("parcelas").get(0).get("id").asText();

        JsonNode b1 = corpo(receberTransferencia(gerente, conta, parcela, "b1", "60.00").andExpect(status().isCreated()));
        JsonNode b2 = corpo(receberTransferencia(gerente, conta, parcela, "b2", "38.00").andExpect(status().isCreated()));
        assertThat(b2.get("conta").get("situacao").asText()).isEqualTo("QUITADA");
        String baixa1 = b1.get("baixa").get("id").asText();

        JsonNode est = corpo(estornar(gerente, conta, baixa1, "e1", "Repasse devolvido pela adquirente", null)
                .andExpect(status().isCreated()));
        assertThat(est.get("baixa").get("tipo").asText()).isEqualTo("ESTORNO");
        assertThat(est.get("baixa").get("baixaOrigemId").asText()).isEqualTo(baixa1);
        assertThat(est.get("conta").get("saldo").decimalValue()).isEqualByComparingTo("60.00");
        assertThat(est.get("conta").get("situacao").asText()).isEqualTo("PARCIAL");
        // a baixa original permanece e o banco a protege
        assertThat(jdbc.queryForObject("select valor from conta_receber_baixa where id = ?::uuid", BigDecimal.class, baixa1))
                .isEqualByComparingTo("60.00");
        org.junit.jupiter.api.Assertions.assertThrows(Exception.class,
                () -> jdbc.update("update conta_receber_baixa set valor = 1 where id = ?::uuid", baixa1));
        org.junit.jupiter.api.Assertions.assertThrows(Exception.class,
                () -> jdbc.update("update conta_receber_parcela set valor = 1 where id = ?::uuid", parcela));

        // reenvio devolve o mesmo estorno; segundo estorno da mesma baixa e estorno de estorno são recusados
        estornar(gerente, conta, baixa1, "e1", "Repasse devolvido pela adquirente", null).andExpect(status().isOk());
        estornar(gerente, conta, baixa1, "e2", "Outra tentativa", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("BAIXA_JA_ESTORNADA"));
        estornar(gerente, conta, est.get("baixa").get("id").asText(), "e3", "Estorno do estorno", null)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("BAIXA_NAO_ESTORNAVEL"));
        assertThat(recebidoNoBanco(conta)).isEqualByComparingTo("38.00");

        // estornos simultâneos da mesma baixa recompõem uma vez só
        String baixa2 = b2.get("baixa").get("id").asText();
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Future<Integer>> f = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                String chave = "ee-" + i;
                f.add(pool.submit(() -> estornar(gerente, conta, baixa2, chave, "Simultâneo", null)
                        .andReturn().getResponse().getStatus()));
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
        assertThat(recebidoNoBanco(conta)).isEqualByComparingTo("0.00");
        assertThat(obter(gerente, conta).get("saldo").decimalValue()).isEqualByComparingTo("98.00");

        // comprovantes numerados em sequência, do recebimento e do estorno
        JsonNode c1 = comprovante(gerente, conta, baixa1);
        JsonNode c2 = comprovante(gerente, conta, est.get("baixa").get("id").asText());
        assertThat(c1.get("tipo").asText()).isEqualTo("RECEBIMENTO");
        assertThat(c1.get("valor").decimalValue()).isEqualByComparingTo("60.00");
        assertThat(c2.get("tipo").asText()).isEqualTo("ESTORNO");
        assertThat(c2.get("numero").asInt()).isGreaterThan(c1.get("numero").asInt());
        assertThat(jdbc.queryForObject("select count(distinct numero_comprovante) = count(*) from conta_receber_baixa where loja_id = ?",
                Boolean.class, loja1)).isTrue();
    }

    // ---------- critério: o fechamento não soma a venda e a liquidação como duas entradas ----------

    @Test
    void fechamentoNaoSomaAVendaEALiquidacaoComoDuasEntradas() throws Exception {
        JsonNode venda = vender("v-f", "10", credito("100.00", "NSU-F"));
        JsonNode conta = corpo(postar(gerente, "/contas-receber/pagamentos", titulo(venda.get("pagamentos").get(0).get("id").asText(),
                "t-f", false, null, "Adquirente X", parcela(hoje, "100.00", "4.00"))).andExpect(status().isCreated()));
        String parcela = conta.get("parcelas").get(0).get("id").asText();
        receberTransferencia(gerente, conta, parcela, "liq-f", "96.00").andExpect(status().isCreated());

        // numerário do turno: só o fundo; o cartão é só conferência com a maquininha e não dobra com a liquidação
        mvc.perform(get("/api/v1/lojas/{l}/caixa/turnos/{t}/conciliacao", loja1, turno1).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalVendas").value(0))
                .andExpect(jsonPath("$.totalRecebimentos").value(0))
                .andExpect(jsonPath("$.totalCartaoCredito").value(100.00))
                .andExpect(jsonPath("$.esperado").value(100.00));
        JsonNode fech = corpo(fechar(caixa, turno1, "fc-1", "100.00").andExpect(status().isCreated()));
        assertThat(fech.get("esperado").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(fech.get("totalCartaoCredito").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(fech.get("totalRecebimentos").decimalValue()).isEqualByComparingTo("0.00");

        // a entrada aparece uma vez, pelo líquido, na projeção
        JsonNode p = projecao(gerente, hoje, hoje.plusDays(1)).get("totais");
        assertThat(p.get("entradaRealizada").decimalValue()).isEqualByComparingTo("96.00");
        assertThat(p.get("entradaPrevista").decimalValue()).isEqualByComparingTo("0.00");
    }

    // ---------- fiado ----------

    @Test
    void fiadoGeraTituloComVencimentoBloqueiaClienteECobraBaixaEmOutroTurno() throws Exception {
        UUID cliente = novoCliente();
        JsonNode venda = vender("v-fi", "10", "{\"meio\":\"DINHEIRO\",\"valor\":100.00}");
        BigDecimal estoqueAntes = saldoEstoque();
        int vendasAntes = contagem("venda");

        JsonNode conta = corpo(postar(caixa, "/contas-receber/fiado", fiado(venda, cliente, "fi-1", "100.00", null))
                .andExpect(status().isCreated()));
        assertThat(conta.get("origem").asText()).isEqualTo("FIADO");
        assertThat(conta.get("clienteId").asText()).isEqualTo(cliente.toString());
        assertThat(conta.get("prazoDias").asInt()).isEqualTo(15);
        assertThat(conta.get("parcelas")).hasSize(1);
        assertThat(LocalDate.parse(conta.get("parcelas").get(0).get("vencimento").asText())).isEqualTo(CalendarioExpediente.proximoComExpediente(hoje.plusDays(15)));
        // reenvio não duplica o título
        postar(caixa, "/contas-receber/fiado", fiado(venda, cliente, "fi-1", "100.00", null)).andExpect(status().isOk());
        assertThat(contagem("conta_receber")).isEqualTo(1);
        String parcela = conta.get("parcelas").get(0).get("id").asText();

        // saldo em aberto bloqueia nova venda a prazo do mesmo cliente (e só dele)
        JsonNode venda2 = vender("v-fi2", "5", "{\"meio\":\"DINHEIRO\",\"valor\":50.00}");
        postar(caixa, "/contas-receber/fiado", fiado(venda2, cliente, "fi-2", "50.00", null)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CLIENTE_BLOQUEADO_FIADO"));
        assertThat(fiadoDoCliente(caixa, cliente).get("bloqueado").asBoolean()).isTrue();
        assertThat(fiadoDoCliente(caixa, cliente).get("saldoEmAberto").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(fiadoDoCliente(caixa, UUID.randomUUID()).get("bloqueado").asBoolean()).isFalse();

        // baixa parcial em dinheiro, em outro turno e terminal: entra no numerário do turno que recebeu
        JsonNode parcial = corpo(receber(caixa2, conta, parcela, "r-1", "40.00", "DINHEIRO", null, turno2)
                .andExpect(status().isCreated()));
        assertThat(parcial.get("conta").get("saldo").decimalValue()).isEqualByComparingTo("60.00");
        assertThat(parcial.get("baixa").get("turnoId").asText()).isEqualTo(turno2);
        assertThat(parcial.get("baixa").get("caixaMovimentoId").asText()).isNotBlank();
        mvc.perform(get("/api/v1/lojas/{l}/caixa/turnos/{t}/conciliacao", loja1, turno2).header("Authorization", "Bearer " + caixa2))
                .andExpect(jsonPath("$.totalRecebimentos").value(40.00))
                .andExpect(jsonPath("$.totalVendas").value(0))
                .andExpect(jsonPath("$.esperado").value(90.00));
        mvc.perform(get("/api/v1/lojas/{l}/caixa/turnos/{t}/conciliacao", loja1, turno1).header("Authorization", "Bearer " + caixa))
                .andExpect(jsonPath("$.totalRecebimentos").value(0))
                .andExpect(jsonPath("$.esperado").value(250.00));
        // não gera nova venda nem baixa de estoque
        assertThat(contagem("venda")).isEqualTo(vendasAntes + 1); // só a venda do segundo cenário acima
        assertThat(saldoEstoque()).isEqualByComparingTo(estoqueAntes.subtract(new BigDecimal("5")));
        // baixa parcial mantém o bloqueio
        assertThat(fiadoDoCliente(caixa, cliente).get("bloqueado").asBoolean()).isTrue();
        assertThat(fiadoDoCliente(caixa, cliente).get("saldoEmAberto").decimalValue()).isEqualByComparingTo("60.00");
        postar(caixa, "/contas-receber/fiado", fiado(venda2, cliente, "fi-2", "50.00", null)).andExpect(status().isConflict());

        // quitação integral por Pix, no meio correto e com a referência: libera o cliente
        JsonNode quita = corpo(receber(caixa2, conta, parcela, "r-2", "60.00", "PIX", "TX-FIADO-1", null)
                .andExpect(status().isCreated()));
        assertThat(quita.get("conta").get("situacao").asText()).isEqualTo("QUITADA");
        assertThat(quita.get("baixa").get("meio").asText()).isEqualTo("PIX");
        assertThat(quita.get("baixa").get("caixaMovimentoId").isNull()).isTrue();
        assertThat(fiadoDoCliente(caixa, cliente).get("bloqueado").asBoolean()).isFalse();
        // o Pix não mexeu no numerário do turno
        mvc.perform(get("/api/v1/lojas/{l}/caixa/turnos/{t}/conciliacao", loja1, turno2).header("Authorization", "Bearer " + caixa2))
                .andExpect(jsonPath("$.esperado").value(90.00));
        // a mesma referência não é recebida duas vezes
        JsonNode outro = corpo(postar(caixa, "/contas-receber/fiado", fiado(venda2, cliente, "fi-2", "50.00", 30))
                .andExpect(status().isCreated()));
        assertThat(outro.get("prazoDias").asInt()).isEqualTo(30);
        receber(caixa2, outro, outro.get("parcelas").get(0).get("id").asText(), "r-3", "10.00", "PIX", "TX-FIADO-1", null)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("REFERENCIA_JA_UTILIZADA"));
        // com o saldo de volta a zero para o cliente? não: o novo título está em aberto e bloqueia de novo
        assertThat(fiadoDoCliente(caixa, cliente).get("bloqueado").asBoolean()).isTrue();

        // estorno do Pix reabre o saldo do primeiro título e mantém o bloqueio
        JsonNode estPix = corpo(estornar(gerente, conta, quita.get("baixa").get("id").asText(), "est-pix", "Pix devolvido ao cliente", null)
                .andExpect(status().isCreated()));
        assertThat(estPix.get("conta").get("saldo").decimalValue()).isEqualByComparingTo("60.00");
        assertThat(fiadoDoCliente(caixa, cliente).get("saldoEmAberto").decimalValue()).isEqualByComparingTo("110.00");

        // estorno do dinheiro exige o turno de onde ele sai
        String baixaDinheiro = parcial.get("baixa").get("id").asText();
        estornar(gerente, conta, baixaDinheiro, "est-din", "Recebido por engano", null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("TURNO_OBRIGATORIO"));
        String turnoGerente = abrirTurno(gerente, "PDV-3", "100.00");
        estornar(gerente, conta, baixaDinheiro, "est-din", "Recebido por engano", turno2).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("TURNO_DE_OUTRO_OPERADOR"));
        JsonNode estDin = corpo(estornar(gerente, conta, baixaDinheiro, "est-din", "Recebido por engano", turnoGerente)
                .andExpect(status().isCreated()));
        assertThat(estDin.get("conta").get("saldo").decimalValue()).isEqualByComparingTo("100.00");
        mvc.perform(get("/api/v1/lojas/{l}/caixa/turnos/{t}/conciliacao", loja1, turnoGerente).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.totalRecebimentos").value(-40.00))
                .andExpect(jsonPath("$.esperado").value(60.00));
        assertThat(fiadoDoCliente(caixa, cliente).get("saldoEmAberto").decimalValue()).isEqualByComparingTo("150.00");

        // fechar o turno que recebeu consolida a linha de recebimentos; turno fechado não recebe mais
        JsonNode fech = corpo(fechar(caixa2, turno2, "fc-2", "50.00").andExpect(status().isCreated()));
        assertThat(fech.get("totalRecebimentos").decimalValue()).isEqualByComparingTo("40.00");
        assertThat(fech.get("esperado").decimalValue()).isEqualByComparingTo("90.00");
        assertThat(fech.get("diferenca").decimalValue()).isEqualByComparingTo("-40.00");
        receber(caixa2, conta, parcela, "r-late", "10.00", "DINHEIRO", null, turno2).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("TURNO_FECHADO"));
    }

    @Test
    void fiadoValidaPrazoValorVendaEUmTituloPorVenda() throws Exception {
        UUID cliente = novoCliente();
        JsonNode venda = vender("v-v", "3", "{\"meio\":\"DINHEIRO\",\"valor\":30.00}");
        postar(caixa, "/contas-receber/fiado", fiado(venda, cliente, "p-1", "30.00", 20)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("PRAZO_FIADO_INVALIDO"));
        postar(caixa, "/contas-receber/fiado", fiado(venda, cliente, "p-2", "30.01", null)).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.codigo").value("VALOR_ACIMA_DA_VENDA"));
        postar(caixa, "/contas-receber/fiado", fiado(venda, cliente, "p-3", "0", null)).andExpect(status().isBadRequest());
        postar(caixa, "/contas-receber/fiado", "{\"vendaId\":\"" + venda.get("id").asText() + "\",\"chaveOperacao\":\"p-4\",\"valor\":10}")
                .andExpect(status().isBadRequest());
        postar(caixa, "/contas-receber/fiado", fiado(venda, cliente, "p-5", "10.00", 30)).andExpect(status().isCreated());
        // outra chave para a mesma venda não gera segundo título, mesmo de outro cliente
        postar(caixa, "/contas-receber/fiado", fiado(venda, novoCliente(), "p-6", "10.00", 30)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("FIADO_JA_GERADO"));
        // venda cancelada não gera título
        JsonNode cancelada = vender("v-c", "1", "{\"meio\":\"DINHEIRO\",\"valor\":10.00}");
        String turnoGerente = abrirTurno(gerente, "PDV-9", "100.00");
        mvc.perform(post("/api/v1/lojas/{l}/vendas/{v}/cancelamento", loja1, cancelada.get("id").asText())
                .header("Authorization", "Bearer " + gerente).contentType(MediaType.APPLICATION_JSON)
                .content("{\"chaveOperacao\":\"c-1\",\"turnoId\":\"" + turnoGerente + "\",\"motivo\":\"Cliente desistiu\","
                        + "\"restituicoes\":[{\"meio\":\"DINHEIRO\",\"valor\":10.00}]}"))
                .andExpect(status().isCreated());
        postar(caixa, "/contas-receber/fiado", fiado(cancelada, novoCliente(), "p-7", "10.00", null))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("VENDA_CANCELADA"));
    }

    @Test
    void fiadoDoMesmoClienteSimultaneoGeraUmTituloSo() throws Exception {
        UUID cliente = novoCliente();
        List<JsonNode> vendas = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            vendas.add(vender("vs-" + i, "1", "{\"meio\":\"DINHEIRO\",\"valor\":10.00}"));
        }
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Future<Integer>> f = new ArrayList<>();
            for (int i = 0; i < vendas.size(); i++) {
                JsonNode v = vendas.get(i);
                String chave = "fs-" + i;
                f.add(pool.submit(() -> postar(caixa, "/contas-receber/fiado", fiado(v, cliente, chave, "10.00", null))
                        .andReturn().getResponse().getStatus()));
            }
            int criadas = 0;
            for (Future<Integer> x : f) {
                int s = x.get();
                assertThat(s).isIn(201, 409);
                if (s == 201) {
                    criadas++;
                }
            }
            assertThat(criadas).isEqualTo(1);
        } finally {
            pool.shutdown();
        }
        assertThat(contagem("conta_receber")).isEqualTo(1);
    }

    // ---------- dinheiro, Pix e cartão: regras do meio ----------

    @Test
    void regrasDeMeioTurnoEReferencia() throws Exception {
        JsonNode conta = contaDeCartao("cc-r", "10", "NSU-R", parcela(hoje.plusDays(3), "100.00", "0.00"));
        String parcela = conta.get("parcelas").get(0).get("id").asText();

        receber(caixa2, conta, parcela, "m-1", "10.00", "DINHEIRO", null, null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("TURNO_OBRIGATORIO"));
        receber(caixa2, conta, parcela, "m-2", "10.00", "PIX", "TX-1", turno2).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("TURNO_SO_PARA_DINHEIRO"));
        receber(caixa2, conta, parcela, "m-3", "10.00", "PIX", null, null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("REFERENCIA_OBRIGATORIA"));
        receber(caixa2, conta, parcela, "m-4", "10.00", "CHEQUE", null, null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("MEIO_INVALIDO"));
        receber(caixa2, conta, parcela, "m-5", "10.00", "DINHEIRO", "X", turno2).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("REFERENCIA_NAO_APLICAVEL"));
        // o turno de outro operador não recebe o dinheiro
        receber(caixa2, conta, parcela, "m-6", "10.00", "DINHEIRO", null, turno1).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("TURNO_DE_OUTRO_OPERADOR"));
        // dinheiro entra na data da baixa; data futura é recusada nos demais meios
        mvc.perform(post(urlConta(conta) + "/parcelas/" + parcela + "/baixas").header("Authorization", "Bearer " + caixa2)
                .contentType(MediaType.APPLICATION_JSON).content("{\"chaveOperacao\":\"m-7\",\"valor\":10,\"meio\":\"DINHEIRO\","
                        + "\"turnoId\":\"" + turno2 + "\",\"dataRecebimento\":\"" + hoje.minusDays(1) + "\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("DATA_DO_DINHEIRO"));
        mvc.perform(post(urlConta(conta) + "/parcelas/" + parcela + "/baixas").header("Authorization", "Bearer " + caixa2)
                .contentType(MediaType.APPLICATION_JSON).content("{\"chaveOperacao\":\"m-8\",\"valor\":10,\"meio\":\"TRANSFERENCIA\","
                        + "\"dataRecebimento\":\"" + hoje.plusDays(1) + "\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("DATA_FUTURA"));
        assertThat(contagemBaixas(conta)).isZero();
        assertThat(contagem("caixa_movimento")).isEqualTo(2); // só os dois fundos iniciais
    }

    // ---------- conciliação (FIN-02) ----------

    @Test
    void recebimentoPodeSerConfirmadoPorTransacaoConciliada() throws Exception {
        JsonNode venda = vender("v-cn", "2", credito("20.00", "NSU-CN"));
        JsonNode conta = corpo(postar(gerente, "/contas-receber/pagamentos", titulo(venda.get("pagamentos").get(0).get("id").asText(),
                "t-cn", false, null, "Adquirente X", parcela(hoje.plusDays(30), "20.00", "0.00")))
                .andExpect(status().isCreated()));
        String parcela = conta.get("parcelas").get(0).get("id").asText();
        String csv = CABECALHO + "VENDA;CARTAO_CREDITO;NSU-CN;" + hoje + ";" + hoje.plusDays(30) + ";20,00;0,80;19,20\n"
                + "VENDA;PIX;TX-SEM-VENDA;" + hoje + ";" + hoje + ";15,00;0,07;14,93\n";
        mvc.perform(post("/api/v1/lojas/{l}/conciliacao/arquivos", loja1).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("adquirente", "Adquirente X", "nomeArquivo", "ext.csv", "csv", csv))))
                .andExpect(status().isCreated());
        String conciliada = transacao("NSU-CN");
        String pendente = transacao("TX-SEM-VENDA");

        // a agenda esperava 20,00 líquidos, mas o extrato conciliado trouxe 19,20: a transação limita o que ela confirma
        // transação pendente ou de outra venda não confirma; a conciliada, sim, até o seu líquido
        receberConciliado(gerente, conta, parcela, "cn-1", "19.20", pendente).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.codigo").value("TRANSACAO_NAO_CONCILIADA"));
        receberConciliado(gerente, conta, parcela, "cn-2", "10.00", conciliada).andExpect(status().isCreated())
                .andExpect(jsonPath("$.baixa.conciliacaoTransacaoId").value(conciliada));
        receberConciliado(gerente, conta, parcela, "cn-3", "9.21", conciliada).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.codigo").value("VALOR_ACIMA_DA_TRANSACAO"));
        receberConciliado(gerente, conta, parcela, "cn-4", "9.20", conciliada).andExpect(status().isCreated())
                .andExpect(jsonPath("$.conta.situacao").value("PARCIAL")).andExpect(jsonPath("$.conta.saldo").value(0.80));
        // transação inexistente
        receberConciliado(gerente, conta, parcela, "cn-5", "0.50", UUID.randomUUID().toString()).andExpect(status().isNotFound());
        // transação de outra venda
        JsonNode outraVenda = vender("v-cn2", "1", credito("10.00", "NSU-OUTRA"));
        JsonNode outra = corpo(postar(gerente, "/contas-receber/pagamentos", titulo(outraVenda.get("pagamentos").get(0).get("id").asText(),
                "t-cn2", false, null, "Adquirente X", parcela(hoje.plusDays(30), "10.00", "0.00")))
                .andExpect(status().isCreated()));
        receberConciliado(gerente, outra, outra.get("parcelas").get(0).get("id").asText(), "cn-6", "5.00", conciliada)
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.codigo").value("TRANSACAO_DE_OUTRA_VENDA"));
    }

    // ---------- divergências ----------

    @Test
    void divergenciaDeLiquidacaoFicaRegistradaSemAlterarOSaldoEPodeSerResolvida() throws Exception {
        JsonNode conta = contaDeCartao("cc-d", "10", "NSU-DV", parcela(hoje, "100.00", "3.00"));
        String parcela = conta.get("parcelas").get(0).get("id").asText();

        JsonNode d = corpo(divergencia(gerente, conta, parcela, "dv-1", "90.00", "Adquirente reteve valor de chargeback")
                .andExpect(status().isCreated()));
        JsonNode div = d.get("divergencia");
        assertThat(div.get("valorEsperado").decimalValue()).isEqualByComparingTo("97.00");
        assertThat(div.get("valorRecebido").decimalValue()).isEqualByComparingTo("90.00");
        assertThat(div.get("diferenca").decimalValue()).isEqualByComparingTo("-7.00");
        assertThat(div.get("situacao").asText()).isEqualTo("ABERTA");
        assertThat(d.get("conta").get("saldo").decimalValue()).isEqualByComparingTo("97.00");
        divergencia(gerente, conta, parcela, "dv-1", "90.00", "Adquirente reteve valor de chargeback").andExpect(status().isOk());
        divergencia(gerente, conta, parcela, "dv-1", "80.00", "Outro valor").andExpect(status().isConflict());
        divergencia(gerente, conta, parcela, "dv-2", "97.00", "Sem diferença").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.codigo").value("SEM_DIVERGENCIA"));
        assertThat(contagem("conta_receber_divergencia")).isEqualTo(1);

        String id = div.get("id").asText();
        mvc.perform(post(urlConta(conta) + "/divergencias/" + id + "/resolucao").header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"resolucao\":\"Contestação aberta junto à adquirente\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.divergencia.situacao").value("RESOLVIDA"));
        mvc.perform(post(urlConta(conta) + "/divergencias/" + id + "/resolucao").header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"resolucao\":\"Outra decisão\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("DIVERGENCIA_JA_RESOLVIDA"));
        org.junit.jupiter.api.Assertions.assertThrows(Exception.class,
                () -> jdbc.update("update conta_receber_divergencia set valor_recebido = 1 where id = ?::uuid", id));
        assertThat(obter(gerente, conta).get("divergencias")).hasSize(1);
    }

    // ---------- agenda por faixa de atraso e projeção de caixa ----------

    @Test
    void saldoPorFaixaDeAtrasoEProjecaoDeCaixaComContasAPagar() throws Exception {
        JsonNode venda = vender("v-ag", "10", credito("100.00", "NSU-AG"));
        JsonNode conta = corpo(postar(gerente, "/contas-receber/pagamentos", titulo(venda.get("pagamentos").get(0).get("id").asText(),
                "t-ag", false, null, "Adquirente X",
                parcela(hoje.plusDays(5), "25.00", "0.00"), parcela(hoje.minusDays(10), "25.00", "0.00"),
                parcela(hoje.minusDays(45), "25.00", "0.00"), parcela(hoje.minusDays(100), "25.00", "0.00")))
                .andExpect(status().isCreated()));
        JsonNode f = faixas(gerente, "");
        Map<String, BigDecimal> saldo = new java.util.HashMap<>();
        f.get("faixas").forEach(x -> saldo.put(x.get("faixa").asText(), x.get("saldo").decimalValue()));
        assertThat(saldo.get("A_VENCER")).isEqualByComparingTo("25.00");
        assertThat(saldo.get("ATRASO_1_30")).isEqualByComparingTo("25.00");
        assertThat(saldo.get("ATRASO_31_60")).isEqualByComparingTo("25.00");
        assertThat(saldo.get("ATRASO_61_90")).isEqualByComparingTo("0.00");
        assertThat(saldo.get("ATRASO_ACIMA_90")).isEqualByComparingTo("25.00");
        assertThat(f.get("saldoTotal").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(f.get("saldoVencido").decimalValue()).isEqualByComparingTo("75.00");
        assertThat(faixas(gerente, "?origem=FIADO").get("saldoTotal").decimalValue()).isEqualByComparingTo("0.00");
        // parcela em atraso fica marcada
        long atrasadas = 0;
        for (JsonNode p : conta.get("parcelas")) {
            if (p.get("emAtraso").asBoolean()) {
                atrasadas++;
            }
        }
        assertThat(atrasadas).isEqualTo(3);
        assertThat(lista(gerente, "?origem=CARTAO").get(0).get("parcelasEmAtraso").asInt()).isEqualTo(3);

        // projeção: a parcela de hoje+5 é previsto; uma baixa de hoje é realizado; contas a pagar entram nas saídas
        String parcelaAtrasada = conta.get("parcelas").get(1).get("id").asText();
        receberTransferencia(gerente, conta, parcelaAtrasada, "ag-1", "10.00").andExpect(status().isCreated());
        mvc.perform(post("/api/v1/lojas/{l}/financeiro/contas-pagar/despesas", loja1).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"chaveOperacao\":\"dp-1\",\"descricao\":\"Aluguel\",\"parcelas\":["
                        + "{\"vencimento\":\"" + hoje.plusDays(3) + "\",\"valor\":30.00}]}")).andExpect(status().isCreated());
        JsonNode p = projecao(gerente, hoje, hoje.plusDays(10));
        JsonNode t = p.get("totais");
        assertThat(t.get("entradaRealizada").decimalValue()).isEqualByComparingTo("10.00");
        assertThat(t.get("entradaPrevista").decimalValue()).isEqualByComparingTo("25.00");
        assertThat(t.get("saidaPrevista").decimalValue()).isEqualByComparingTo("30.00");
        assertThat(t.get("saldoProjetado").decimalValue()).isEqualByComparingTo("5.00"); // 10 + 25 - 30
        assertThat(t.get("recebiveisVencidosAntesDoPeriodo").decimalValue()).isEqualByComparingTo("65.00"); // 15 + 25 + 25
        assertThat(p.get("dias").size()).isGreaterThanOrEqualTo(3);
    }

    // ---------- permissões, loja e auditoria ----------

    @Test
    void permissoesELojaSaoValidadasNaApiEAcoesSaoAuditadas() throws Exception {
        JsonNode venda = vender("v-p", "10", credito("100.00", "NSU-P"));
        String pagamento = venda.get("pagamentos").get(0).get("id").asText();
        // operador de caixa recebe, mas não gera título de cartão, nem estorna, nem registra divergência
        postar(caixa, "/contas-receber/pagamentos", titulo(pagamento, "pp-1", false, null, "Adq", parcela(hoje, "100.00", "1.00")))
                .andExpect(status().isForbidden());
        JsonNode conta = corpo(postar(gerente, "/contas-receber/pagamentos", titulo(pagamento, "pp-1", false, null, "Adq",
                parcela(hoje, "100.00", "1.00"))).andExpect(status().isCreated()));
        String parcela = conta.get("parcelas").get(0).get("id").asText();
        JsonNode baixa = corpo(receber(caixa, conta, parcela, "pp-2", "10.00", "TRANSFERENCIA", null, null)
                .andExpect(status().isCreated()));
        estornar(caixa, conta, baixa.get("baixa").get("id").asText(), "pp-3", "Sem permissão", null).andExpect(status().isForbidden());
        divergencia(caixa, conta, parcela, "pp-4", "1.00", "Sem permissão").andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/financeiro/projecao-caixa", loja1).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isForbidden());
        mvc.perform(get(urlConta(conta)).header("Authorization", "Bearer " + caixa)).andExpect(status().isOk());

        // gerente de outra loja: rota de outra loja é negada; na própria loja o título não existe
        mvc.perform(get(urlConta(conta)).header("Authorization", "Bearer " + gerente2)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/financeiro/contas-receber/{id}", loja2, conta.get("id").asText())
                .header("Authorization", "Bearer " + gerente2)).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/lojas/{l}/financeiro/contas-receber/{c}/parcelas/{p}/baixas", loja2, conta.get("id").asText(), parcela)
                .header("Authorization", "Bearer " + gerente2).contentType(MediaType.APPLICATION_JSON)
                .content("{\"chaveOperacao\":\"o1\",\"valor\":1,\"meio\":\"TRANSFERENCIA\"}")).andExpect(status().isNotFound());
        assertThat(recebidoNoBanco(conta)).isEqualByComparingTo("10.00");

        assertThat(auditorias("CONTA_RECEBER_GERADA")).isEqualTo(1);
        assertThat(auditorias("CONTA_RECEBER_BAIXA")).isEqualTo(1);
        JsonNode est = corpo(estornar(gerente, conta, baixa.get("baixa").get("id").asText(), "pp-5", "Conferência", null)
                .andExpect(status().isCreated()));
        assertThat(est.get("baixa").get("tipo").asText()).isEqualTo("ESTORNO");
        assertThat(auditorias("CONTA_RECEBER_ESTORNO")).isEqualTo(1);
        UUID cliente = novoCliente();
        JsonNode v2 = vender("v-p2", "1", "{\"meio\":\"DINHEIRO\",\"valor\":10.00}");
        postar(caixa, "/contas-receber/fiado", fiado(v2, cliente, "pp-6", "10.00", null)).andExpect(status().isCreated());
        assertThat(auditorias("FIADO_GERADO")).isEqualTo(1);
    }

    // ---------- apoio ----------

    int auditorias(String acao) {
        return jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = ?", Integer.class, loja1, acao);
    }

    String transacao(String referencia) throws Exception {
        JsonNode lista = corpo(mvc.perform(get("/api/v1/lojas/{l}/conciliacao/transacoes", loja1)
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        for (JsonNode n : lista) {
            if (referencia.equals(n.get("referenciaExterna").asText())) {
                return n.get("id").asText();
            }
        }
        throw new AssertionError("transação não encontrada: " + referencia);
    }

    @Test
    void projecaoUsaTaxaEDataDeCreditoDoExtratoConciliado() throws Exception {
        // título de parcela única: a agenda estima vencer em 30 dias sem taxa
        JsonNode unica = contaDeCartao("pj-1", "2", "NSU-PJ1", parcela(hoje.plusDays(30), "20.00", "0.00"));
        // título de duas parcelas: o extrato só tem uma data de crédito, então a agenda continua valendo
        contaDeCartao("pj-2", "3", "NSU-PJ2", parcela(hoje.plusDays(30), "15.00", "0.30"), parcela(hoje.plusDays(60), "15.00", "0.30"));
        // título sem extrato: agenda
        contaDeCartao("pj-3", "1", "NSU-PJ3", parcela(hoje.plusDays(10), "10.00", "0.40"));

        JsonNode antes = projecao(gerente, hoje, hoje.plusDays(70));
        assertThat(dia(antes, hoje.plusDays(30)).get("entradaPrevista").decimalValue()).isEqualByComparingTo("34.70");
        assertThat(antes.get("totais").get("taxaPrevista").decimalValue()).isEqualByComparingTo("1.00");
        assertThat(antes.get("totais").get("taxaRealizada").decimalValue()).isEqualByComparingTo("0.00");

        String csv = CABECALHO + "VENDA;CARTAO_CREDITO;NSU-PJ1;" + hoje + ";" + hoje.plusDays(3) + ";20,00;0,80;19,20\n"
                + "VENDA;CARTAO_CREDITO;NSU-PJ2;" + hoje + ";" + hoje.plusDays(5) + ";30,00;0,90;29,10\n";
        mvc.perform(post("/api/v1/lojas/{l}/conciliacao/arquivos", loja1).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("adquirente", "Adquirente X", "nomeArquivo", "pj.csv", "csv", csv))))
                .andExpect(status().isCreated());

        // parcela única conciliada passa a valer o líquido, a taxa e a data de crédito do extrato
        JsonNode depois = projecao(gerente, hoje, hoje.plusDays(70));
        assertThat(dia(depois, hoje.plusDays(3)).get("entradaPrevista").decimalValue()).isEqualByComparingTo("19.20");
        assertThat(dia(depois, hoje.plusDays(3)).get("taxaPrevista").decimalValue()).isEqualByComparingTo("0.80");
        assertThat(dia(depois, hoje.plusDays(30)).get("entradaPrevista").decimalValue()).isEqualByComparingTo("14.70");
        assertThat(depois.get("dias").toString()).doesNotContain(hoje.plusDays(5).toString());
        // a agenda de duas parcelas e a do título sem extrato ficam como estavam; o previsto não perde nem duplica
        assertThat(dia(depois, hoje.plusDays(10)).get("entradaPrevista").decimalValue()).isEqualByComparingTo("9.60");
        assertThat(dia(depois, hoje.plusDays(60)).get("entradaPrevista").decimalValue()).isEqualByComparingTo("14.70");
        assertThat(depois.get("totais").get("entradaPrevista").decimalValue()).isEqualByComparingTo("58.20");
        assertThat(depois.get("totais").get("taxaPrevista").decimalValue()).isEqualByComparingTo("1.80");

        // o recebimento conciliado vira realizado com a taxa proporcional; o previsto daquela parcela some
        String parcela = unica.get("parcelas").get(0).get("id").asText();
        receberConciliado(gerente, unica, parcela, "pj-r1", "19.20", transacao("NSU-PJ1")).andExpect(status().isCreated());
        JsonNode pago = projecao(gerente, hoje, hoje.plusDays(70));
        assertThat(dia(pago, hoje).get("entradaRealizada").decimalValue()).isEqualByComparingTo("19.20");
        assertThat(dia(pago, hoje).get("taxaRealizada").decimalValue()).isEqualByComparingTo("0.80");
        assertThat(pago.get("dias").toString()).doesNotContain("\"data\":\"" + hoje.plusDays(3) + "\"");
        assertThat(pago.get("totais").get("taxaRealizada").decimalValue()).isEqualByComparingTo("0.80");
        assertThat(pago.get("totais").get("taxaPrevista").decimalValue()).isEqualByComparingTo("1.00");
    }

    JsonNode dia(JsonNode projecao, LocalDate data) {
        for (JsonNode d : projecao.get("dias")) {
            if (d.get("data").asText().equals(data.toString())) {
                return d;
            }
        }
        throw new AssertionError("sem o dia " + data + " na projeção");
    }

    JsonNode contaDeCartao(String chave, String qtd, String nsu, String... parcelas) throws Exception {
        BigDecimal total = new BigDecimal(qtd).multiply(new BigDecimal("10.00"));
        JsonNode venda = vender("v-" + chave, qtd, credito(total.toPlainString(), nsu));
        return corpo(postar(gerente, "/contas-receber/pagamentos", titulo(venda.get("pagamentos").get(0).get("id").asText(),
                chave, false, null, "Adquirente X", parcelas)).andExpect(status().isCreated()));
    }

    String credito(String valor, String nsu) {
        return "{\"meio\":\"CARTAO_CREDITO\",\"valor\":" + valor + ",\"referenciaExterna\":\"" + nsu + "\"}";
    }

    String pix(String valor, String ref) {
        return "{\"meio\":\"PIX\",\"valor\":" + valor + ",\"referenciaExterna\":\"" + ref + "\"}";
    }

    String parcela(LocalDate vencimento, String bruto, String taxa) {
        return "{\"vencimento\":\"" + vencimento + "\",\"valorBruto\":" + bruto + ",\"taxa\":" + taxa + "}";
    }

    String titulo(String pagamentoId, String chave, boolean liquidado, String dataLiquidacao, String intermediario,
                  String... parcelas) {
        return "{\"pagamentoId\":\"" + pagamentoId + "\",\"chaveOperacao\":\"" + chave + "\",\"intermediario\":\"" + intermediario
                + "\",\"liquidado\":" + liquidado + (dataLiquidacao == null ? "" : ",\"dataLiquidacao\":\"" + dataLiquidacao + "\"")
                + ",\"parcelas\":[" + String.join(",", parcelas) + "]}";
    }

    /** Cliente cadastrado da loja 1 (CLI-01): o fiado exige cadastro válido. */
    UUID novoCliente() {
        UUID id = UUID.randomUUID();
        UUID usuario = jdbc.queryForObject("select usuario_id from vinculo_loja where loja_id = ? limit 1", UUID.class, loja1);
        String doc = String.format("%014d", Math.abs(id.getMostSignificantBits() % 100000000000000L));
        jdbc.update("insert into cliente (id, loja_id, nome, nome_normalizado, documento, criado_por) values (?,?,?,?,?,?)",
                id, loja1, "Cliente " + id, "cliente " + id, doc, usuario);
        return id;
    }

    String fiado(JsonNode venda, UUID cliente, String chave, String valor, Integer prazo) {
        return "{\"vendaId\":\"" + venda.get("id").asText() + "\",\"clienteId\":\"" + cliente + "\",\"chaveOperacao\":\"" + chave
                + "\",\"valor\":" + valor + (prazo == null ? "" : ",\"prazoDias\":" + prazo) + "}";
    }

    String urlConta(JsonNode conta) {
        return "/api/v1/lojas/" + loja1 + "/financeiro/contas-receber/" + conta.get("id").asText();
    }

    ResultActions postar(String token, String caminho, String corpo) throws Exception {
        return postar(token, caminho, corpo, loja1);
    }

    ResultActions postar(String token, String caminho, String corpo, UUID loja) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/financeiro" + caminho, loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    ResultActions receberTransferencia(String token, JsonNode conta, String parcelaId, String chave, String valor) throws Exception {
        return receber(token, conta, parcelaId, chave, valor, "TRANSFERENCIA", null, null);
    }

    ResultActions receber(String token, JsonNode conta, String parcelaId, String chave, String valor, String meio,
                          String referencia, String turnoId) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"valor\":" + valor + ",\"meio\":\"" + meio + "\""
                + (referencia == null ? "" : ",\"referenciaExterna\":\"" + referencia + "\"")
                + (turnoId == null ? "" : ",\"turnoId\":\"" + turnoId + "\"") + "}";
        return mvc.perform(post(urlConta(conta) + "/parcelas/" + parcelaId + "/baixas").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    ResultActions receberConciliado(String token, JsonNode conta, String parcelaId, String chave, String valor, String transacaoId)
            throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"valor\":" + valor + ",\"meio\":\"TRANSFERENCIA\","
                + "\"conciliacaoTransacaoId\":\"" + transacaoId + "\"}";
        return mvc.perform(post(urlConta(conta) + "/parcelas/" + parcelaId + "/baixas").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    ResultActions estornar(String token, JsonNode conta, String baixaId, String chave, String motivo, String turnoId) throws Exception {
        return mvc.perform(post(urlConta(conta) + "/baixas/" + baixaId + "/estornos").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"chaveOperacao\":\"" + chave + "\",\"motivo\":\"" + motivo + "\""
                        + (turnoId == null ? "" : ",\"turnoId\":\"" + turnoId + "\"") + "}"));
    }

    ResultActions divergencia(String token, JsonNode conta, String parcelaId, String chave, String recebido, String motivo)
            throws Exception {
        return mvc.perform(post(urlConta(conta) + "/parcelas/" + parcelaId + "/divergencias").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"chaveOperacao\":\"" + chave + "\",\"valorRecebido\":" + recebido
                        + ",\"motivo\":\"" + motivo + "\"}"));
    }

    JsonNode obter(String token, JsonNode conta) throws Exception {
        return corpo(mvc.perform(get(urlConta(conta)).header("Authorization", "Bearer " + token)).andExpect(status().isOk()));
    }

    JsonNode comprovante(String token, JsonNode conta, String baixaId) throws Exception {
        return corpo(mvc.perform(get(urlConta(conta) + "/baixas/" + baixaId + "/comprovante").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()));
    }

    JsonNode lista(String token, String query) throws Exception {
        return corpo(mvc.perform(get("/api/v1/lojas/{l}/financeiro/contas-receber" + query, loja1)
                .header("Authorization", "Bearer " + token)).andExpect(status().isOk()));
    }

    JsonNode faixas(String token, String query) throws Exception {
        return corpo(mvc.perform(get("/api/v1/lojas/{l}/financeiro/contas-receber/faixas-atraso" + query, loja1)
                .header("Authorization", "Bearer " + token)).andExpect(status().isOk()));
    }

    JsonNode fiadoDoCliente(String token, UUID cliente) throws Exception {
        return corpo(mvc.perform(get("/api/v1/lojas/{l}/financeiro/fiado/clientes/{c}", loja1, cliente)
                .header("Authorization", "Bearer " + token)).andExpect(status().isOk()));
    }

    JsonNode projecao(String token, LocalDate de, LocalDate ate) throws Exception {
        return corpo(mvc.perform(get("/api/v1/lojas/{l}/financeiro/projecao-caixa?de={d}&ate={a}", loja1, de, ate)
                .header("Authorization", "Bearer " + token)).andExpect(status().isOk()));
    }

    ResultActions fechar(String token, String turnoId, String chave, String contado) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/caixa/turnos/{t}/fechar", loja1, turnoId).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"chaveOperacao\":\"" + chave + "\",\"valorContado\":" + contado
                        + ",\"justificativa\":\"Conferência do turno\"}"));
    }

    JsonNode vender(String chave, String qtd, String pagamento) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"turnoId\":\"" + turno1 + "\",\"itens\":[{\"produtoId\":\"" + produto
                + "\",\"quantidade\":" + qtd + "}],\"pagamentos\":[" + pagamento + "]}";
        return corpo(mvc.perform(post("/api/v1/lojas/{l}/vendas", loja1).header("Authorization", "Bearer " + caixa)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isCreated()));
    }

    String abrirTurno(String token, String terminal, String fundo) throws Exception {
        String corpo = "{\"chaveOperacao\":\"t-" + UUID.randomUUID() + "\",\"terminal\":\"" + terminal + "\",\"fundoInicial\":" + fundo + "}";
        return corpo(mvc.perform(post("/api/v1/lojas/{l}/caixa/turnos", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isCreated())).get("id").asText();
    }

    BigDecimal recebidoNoBanco(JsonNode conta) {
        return jdbc.queryForObject("select coalesce(sum(valor_recebido), 0) from conta_receber_parcela where conta_id = ?",
                BigDecimal.class, UUID.fromString(conta.get("id").asText()));
    }

    int contagemBaixas(JsonNode conta) {
        return jdbc.queryForObject("select count(*) from conta_receber_baixa where conta_id = ?", Integer.class,
                UUID.fromString(conta.get("id").asText()));
    }

    int contagem(String tabela) {
        return jdbc.queryForObject("select count(*) from " + tabela + " where loja_id = ?", Integer.class, loja1);
    }

    BigDecimal saldoEstoque() {
        return jdbc.queryForObject("select coalesce((select quantidade from estoque_saldo where produto_id = ?), 0)",
                BigDecimal.class, produto);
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
