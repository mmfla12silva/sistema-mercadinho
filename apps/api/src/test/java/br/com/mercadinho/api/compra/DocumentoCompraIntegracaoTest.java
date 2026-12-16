package br.com.mercadinho.api.compra;

import br.com.mercadinho.api.FusoDeTeste;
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

/** COM-02. Dados sintéticos; PostgreSQL isolado com as migrações Flyway reais. */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class DocumentoCompraIntegracaoTest {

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
    String estoquista;
    String gerente;
    String caixa;
    String gerente2;
    UUID arroz;
    UUID queijo;
    UUID fornecedor;

    @BeforeEach
    void cenario() throws Exception {
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
        estoquista = entrar(criarUsuario(loja1, PerfisPadrao.ESTOQUISTA), loja1);
        gerente = entrar(criarUsuario(loja1, PerfisPadrao.GERENTE), loja1);
        caixa = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        gerente2 = entrar(criarUsuario(loja2, PerfisPadrao.GERENTE), loja2);
        arroz = novoProduto(loja1, "UN");
        queijo = novoProduto(loja1, "KG");
        fornecedor = novoFornecedor("Distribuidora Beta " + UUID.randomUUID());
    }

    // ---------- critério: documento repetido não duplica entrada nem obrigação ----------

    @Test
    void documentoRepetidoNaoDuplicaEntradaNemObrigacao() throws Exception {
        String corpo = documento("000123", "1", null, "145.00", null, item(arroz, "10", "4.5"), item(queijo, "2.5", "40"));
        JsonNode doc = corpo(postar(estoquista, "/compras/documentos", corpo).andExpect(status().isCreated()));
        assertThat(doc.get("numero").asText()).isEqualTo("123"); // zeros à esquerda não criam outro documento
        assertThat(doc.get("status").asText()).isEqualTo("REGISTRADO");
        assertThat(doc.get("valorItens").decimalValue()).isEqualByComparingTo("145.00");

        // o mesmo documento, reenviado (inclusive com número escrito de outro jeito), devolve o original
        JsonNode igual = corpo(postar(estoquista, "/compras/documentos", corpo).andExpect(status().isOk()));
        assertThat(igual.get("id").asText()).isEqualTo(doc.get("id").asText());
        JsonNode zeros = corpo(postar(estoquista, "/compras/documentos",
                documento("123", "1", null, "145.00", null, item(queijo, "2.5", "40"), item(arroz, "10", "4.5")))
                .andExpect(status().isOk()));
        assertThat(zeros.get("id").asText()).isEqualTo(doc.get("id").asText());
        // mesmo número com outro conteúdo é conflito, não um segundo documento
        postar(estoquista, "/compras/documentos", documento("123", "1", null, "150.00", null, item(arroz, "10", "5")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("DOCUMENTO_DUPLICADO"));
        assertThat(jdbc.queryForObject("select count(*) from documento_compra where loja_id = ?", Integer.class, loja1)).isEqualTo(1);

        // conferir lança a entrada uma única vez
        String conferencia = conferencia(null, linhaConf(itemDoc(doc, arroz), "10", null), linhaConf(itemDoc(doc, queijo), "2.5", null));
        JsonNode conferido = corpo(postar(estoquista, "/compras/documentos/" + doc.get("id").asText() + "/conferencia",
                conferencia).andExpect(status().isCreated()));
        assertThat(conferido.get("status").asText()).isEqualTo("CONFERIDO");
        assertThat(conferido.get("divergencias")).isEmpty();
        assertThat(saldo(arroz)).isEqualByComparingTo("10");
        assertThat(saldo(queijo)).isEqualByComparingTo("2.5");
        corpo(postar(estoquista, "/compras/documentos/" + doc.get("id").asText() + "/conferencia", conferencia)
                .andExpect(status().isOk()));
        assertThat(saldo(arroz)).isEqualByComparingTo("10");
        assertThat(jdbc.queryForObject("select count(*) from recebimento where loja_id = ?", Integer.class, loja1)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from estoque_movimento where loja_id = ? and tipo = 'ENTRADA_RECEBIMENTO'",
                Integer.class, loja1)).isEqualTo(2);
        postar(estoquista, "/compras/documentos/" + doc.get("id").asText() + "/conferencia",
                conferencia(null, linhaConf(itemDoc(doc, arroz), "9", "faltou"), linhaConf(itemDoc(doc, queijo), "2.5", null)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("DOCUMENTO_JA_CONFERIDO"));

        // a obrigação nasce uma única vez
        LocalDate hoje = FusoDeTeste.hoje();
        String url = "/compras/documentos/" + doc.get("id").asText() + "/obrigacao";
        postar(estoquista, url, obrigacao(parcela(hoje.plusDays(30), "145.00"))).andExpect(status().isForbidden());
        postar(gerente, url, obrigacao(parcela(hoje.plusDays(30), "100.00"))).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.codigo").value("PARCELAS_DIVERGEM_DO_DOCUMENTO"));
        String dividido = obrigacao(parcela(hoje.plusDays(30), "70.00"), parcela(hoje.plusDays(60), "75.00"));
        JsonNode conta = corpo(postar(gerente, url, dividido).andExpect(status().isCreated()));
        assertThat(conta.get("valorTotal").decimalValue()).isEqualByComparingTo("145.00");
        assertThat(conta.get("parcelas")).hasSize(2);
        JsonNode contaRepetida = corpo(postar(gerente, url, dividido).andExpect(status().isOk()));
        assertThat(contaRepetida.get("id").asText()).isEqualTo(conta.get("id").asText());
        postar(gerente, url, obrigacao(parcela(hoje.plusDays(30), "145.00"))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("OBRIGACAO_JA_GERADA"));
        assertThat(jdbc.queryForObject("select count(*) from conta_pagar where loja_id = ?", Integer.class, loja1)).isEqualTo(1);
        JsonNode lido = corpo(ler("/compras/documentos/" + doc.get("id").asText(), gerente));
        assertThat(lido.get("contaPagarId").asText()).isEqualTo(conta.get("id").asText());
    }

    @Test
    void registroSimultaneoDoMesmoDocumentoCriaUmSo() throws Exception {
        String corpo = documento("777", "A", "35" + "1".repeat(42), "45.00", null, item(arroz, "10", "4.5"));
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Future<Integer>> f = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                f.add(pool.submit(() -> postar(estoquista, "/compras/documentos", corpo).andReturn().getResponse().getStatus()));
            }
            int criados = 0;
            for (Future<Integer> r : f) {
                int s = r.get();
                assertThat(s).isIn(200, 201);
                criados += s == 201 ? 1 : 0;
            }
            assertThat(criados).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("select count(*) from documento_compra where loja_id = ?", Integer.class, loja1)).isEqualTo(1);
        // a mesma chave de acesso com outro número é o mesmo documento fiscal: recusado
        postar(estoquista, "/compras/documentos", documento("778", "A", "35" + "1".repeat(42), "45.00", null, item(arroz, "10", "4.5")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("DOCUMENTO_DUPLICADO"));
    }

    // ---------- critério: divergência entre pedido, documento e entrega permanece rastreável ----------

    @Test
    void divergenciasEntrePedidoDocumentoEEntregaFicamRastreaveis() throws Exception {
        JsonNode pedido = pedidoAprovado(pedidoItem(arroz, "100", "4.5"));
        String pedidoId = pedido.get("id").asText();
        // documento: custo acima do pedido, mais um item que o pedido não tem, e frete no total
        JsonNode doc = corpo(postar(estoquista, "/compras/documentos", documento("900", "", null, "480.00", pedidoId,
                item(arroz, "100", "4.8"), item(queijo, "1", "10")))
                .andExpect(status().isCreated()));
        assertThat(doc.get("pedidoCompraId").asText()).isEqualTo(pedidoId);
        String urlConf = "/compras/documentos/" + doc.get("id").asText() + "/conferencia";
        UUID dArroz = itemDoc(doc, arroz);
        UUID dQueijo = itemDoc(doc, queijo);

        // sem justificativa nada é lançado
        postar(estoquista, urlConf, conferencia(null, linhaConf(dArroz, "90", null), linhaConf(dQueijo, "1", null)))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.codigo").value("JUSTIFICATIVA_OBRIGATORIA"));
        postar(estoquista, urlConf, conferencia(null, linhaConf(dArroz, "90", "Faltaram 10 caixas no caminhão"),
                linhaConf(dQueijo, "1", "Brinde do fornecedor")))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.codigo").value("JUSTIFICATIVA_OBRIGATORIA"));
        assertThat(saldo(arroz)).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("select count(*) from recebimento where loja_id = ?", Integer.class, loja1)).isZero();
        // conferência incompleta (item do documento ausente)
        postar(estoquista, urlConf, conferencia(null, linhaConf(dArroz, "90", "x x x")))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.codigo").value("CONFERENCIA_INCOMPLETA"));

        JsonNode conferido = corpo(postar(estoquista, urlConf, conferencia("Frete de 5,00 incluído no total",
                linhaConf(dArroz, "90", "Faltaram 10 caixas no caminhão"), linhaConf(dQueijo, "1", "Brinde do fornecedor")))
                .andExpect(status().isCreated()));
        List<String> tipos = new ArrayList<>();
        conferido.get("divergencias").forEach(d -> tipos.add(d.get("tipo").asText()));
        assertThat(tipos).containsExactlyInAnyOrder("CUSTO_DOCUMENTO_PEDIDO", "QUANTIDADE_ENTREGA_DOCUMENTO",
                "ITEM_FORA_DO_PEDIDO", "TOTAL_DOCUMENTO");
        for (JsonNode d : conferido.get("divergencias")) {
            assertThat(d.get("justificativa").asText()).isNotBlank();
            assertThat(d.get("operadorId").asText()).isNotBlank();
        }
        // a divergência de quantidade guarda o esperado (documento) e o encontrado (entrega)
        JsonNode qtd = null;
        for (JsonNode d : conferido.get("divergencias")) {
            if (d.get("tipo").asText().equals("QUANTIDADE_ENTREGA_DOCUMENTO")) {
                qtd = d;
            }
        }
        assertThat(qtd.get("esperado").decimalValue()).isEqualByComparingTo("100");
        assertThat(qtd.get("encontrado").decimalValue()).isEqualByComparingTo("90");

        // entrada, pedido e estoque conciliam: 90 de 100 recebidos, pedido segue parcial
        assertThat(saldo(arroz)).isEqualByComparingTo("90");
        assertThat(saldo(queijo)).isEqualByComparingTo("1");
        JsonNode p = corpo(ler("/compras/pedidos/" + pedidoId, gerente));
        assertThat(p.get("status").asText()).isEqualTo("PARCIAL");
        assertThat(p.get("recebimentos")).hasSize(1);
        assertThat(p.get("recebimentos").get(0).get("documentoRef").asText()).isEqualTo("900");
        assertThat(jdbc.queryForObject("select divergencia from recebimento_item where produto_id = ? and loja_id = ?",
                String.class, arroz, loja1)).isEqualTo("CUSTO");

        // consulta por divergência
        JsonNode lista = corpo(ler("/compras/documentos?comDivergencia=true", gerente));
        assertThat(lista).hasSize(1);
        assertThat(lista.get(0).get("divergencias").asInt()).isEqualTo(4);
        assertThat(corpo(ler("/compras/documentos?comDivergencia=false", gerente))).isEmpty();
    }

    @Test
    void documentoDeOutroFornecedorOuLojaNaoVinculaAoPedido() throws Exception {
        JsonNode pedido = pedidoAprovado(pedidoItem(arroz, "10", "4.5"));
        UUID outro = novoFornecedor("Outro Fornecedor " + UUID.randomUUID());
        postar(estoquista, "/compras/documentos", documentoDe(outro, "1", "", null, "45.00", pedido.get("id").asText(),
                item(arroz, "10", "4.5"))).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.codigo").value("PEDIDO_DE_OUTRO_FORNECEDOR"));
        JsonNode doc = corpo(postar(estoquista, "/compras/documentos", documento("5", "", null, "45.00", null, item(arroz, "10", "4.5")))
                .andExpect(status().isCreated()));
        String id = doc.get("id").asText();
        // outra loja não enxerga nem confere o documento; o caixa não tem acesso
        mvc.perform(get("/api/v1/lojas/{l}/compras/documentos/{id}", loja1, id).header("Authorization", "Bearer " + gerente2))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/compras/documentos/{id}", loja2, id).header("Authorization", "Bearer " + gerente2))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/lojas/{l}/compras/documentos/{id}", loja1, id).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isForbidden());
    }

    // ---------- critério: devolução referencia a origem e ajusta estoque e financeiro uma vez ----------

    @Test
    void devolucaoAjustaEstoqueECreditoUmaSoVez() throws Exception {
        JsonNode doc = documentoConferido("31", "10", "5.00", "L1", FusoDeTeste.hoje().plusDays(90));
        UUID dArroz = itemDoc(doc, arroz);
        String docId = doc.get("id").asText();
        assertThat(saldo(arroz)).isEqualByComparingTo("10");

        String corpo = devolucao("d1", docId, "DEFEITO", linhaDev(dArroz, "4"));
        JsonNode dev = corpo(postar(estoquista, "/compras/devolucoes", corpo).andExpect(status().isCreated()));
        assertThat(dev.get("documentoId").asText()).isEqualTo(docId);
        assertThat(dev.get("valorTotal").decimalValue()).isEqualByComparingTo("20.00");
        assertThat(dev.get("creditoId").asText()).isNotBlank();
        assertThat(saldo(arroz)).isEqualByComparingTo("6");
        assertThat(jdbc.queryForObject("select quantidade from estoque_lote where produto_id = ?", BigDecimal.class, arroz))
                .isEqualByComparingTo("6"); // saiu do lote da entrega original

        // reenvio: o mesmo resultado, sem novo ajuste
        JsonNode repetida = corpo(postar(estoquista, "/compras/devolucoes", corpo).andExpect(status().isOk()));
        assertThat(repetida.get("id").asText()).isEqualTo(dev.get("id").asText());
        assertThat(saldo(arroz)).isEqualByComparingTo("6");
        assertThat(jdbc.queryForObject("select count(*) from fornecedor_credito where loja_id = ?", Integer.class, loja1)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from estoque_movimento where tipo = 'DEVOLUCAO_FORNECEDOR' and loja_id = ?",
                Integer.class, loja1)).isEqualTo(1);
        postar(estoquista, "/compras/devolucoes", devolucao("d1", docId, "DEFEITO", linhaDev(dArroz, "3")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("CHAVE_OPERACAO_REUTILIZADA"));

        // razão por lote e documento refletem a devolução
        assertThat(jdbc.queryForObject("select sum(ml.quantidade) from estoque_movimento_lote ml join estoque_movimento m on m.id = ml.movimento_id "
                + "where m.tipo = 'DEVOLUCAO_FORNECEDOR' and m.loja_id = ?", BigDecimal.class, loja1)).isEqualByComparingTo("-4");
        JsonNode lido = corpo(ler("/compras/documentos/" + docId, gerente));
        assertThat(lido.get("itens").get(0).get("quantidadeDevolvida").decimalValue()).isEqualByComparingTo("4");

        // acima do entregue ainda não devolvido
        postar(estoquista, "/compras/devolucoes", devolucao("d2", docId, "AVARIA", linhaDev(dArroz, "7")))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.codigo").value("QUANTIDADE_ACIMA_DO_RECEBIDO"));
        corpo(postar(estoquista, "/compras/devolucoes", devolucao("d3", docId, "AVARIA", linhaDev(dArroz, "6"))).andExpect(status().isCreated()));
        postar(estoquista, "/compras/devolucoes", devolucao("d4", docId, "AVARIA", linhaDev(dArroz, "0.001")))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.codigo").value("QUANTIDADE_ACIMA_DO_RECEBIDO"));
        assertThat(saldo(arroz)).isEqualByComparingTo("0");

        // crédito com o fornecedor: dois lançamentos (20,00 + 30,00)
        JsonNode creditos = corpo(ler("/fornecedores/" + fornecedor + "/creditos", gerente));
        assertThat(creditos.get("saldo").decimalValue()).isEqualByComparingTo("50.00");
        assertThat(creditos.get("lancamentos")).hasSize(2);
        assertThat(corpo(ler("/compras/devolucoes?documentoId=" + docId, gerente))).hasSize(2);
        // lançamentos são imutáveis
        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.dao.DataAccessException.class,
                () -> jdbc.update("update fornecedor_credito set valor = 1 where loja_id = ?", loja1));
    }

    // ---------- #125: obrigação de documento sem pedido é compra e as conferências fecham ----------

    @Test
    void obrigacaoDeDocumentoSemPedidoEComprAEComoTalFechaAsConferencias() throws Exception {
        LocalDate hoje = FusoDeTeste.hoje();
        JsonNode doc = documentoConferido("41", "10", "5.00", null, null);
        JsonNode conta = corpo(postar(gerente, "/compras/documentos/" + doc.get("id").asText() + "/obrigacao",
                obrigacao(parcela(hoje.plusDays(20), "50.00"))).andExpect(status().isCreated()));
        String contaId = conta.get("id").asText();
        assertThat(conta.get("origem").asText()).isEqualTo("COMPRA");
        assertThat(jdbc.queryForObject("select origem from conta_pagar where id = ?", String.class, UUID.fromString(contaId)))
                .isEqualTo("COMPRA");
        assertThat(corpo(ler("/financeiro/contas-pagar?origem=COMPRA", gerente).andExpect(status().isOk())).toString()).contains(contaId);
        assertThat(corpo(ler("/financeiro/contas-pagar?origem=DESPESA", gerente).andExpect(status().isOk())).toString()).doesNotContain(contaId);

        String apuracao = "/financeiro/apuracao?de=" + hoje.minusDays(1) + "&ate=" + hoje;
        JsonNode ap = corpo(ler(apuracao, gerente).andExpect(status().isOk()));
        assertThat(conferenciaDe(ap, "COMPRAS_OBRIGACOES").get("diferenca").decimalValue()).isEqualByComparingTo("0.00");
        JsonNode docs = conferenciaDe(ap, "DOCUMENTOS_OBRIGACOES");
        assertThat(docs.get("esperado").decimalValue()).isEqualByComparingTo("50.00");
        assertThat(docs.get("apurado").decimalValue()).isEqualByComparingTo("50.00");
        assertThat(docs.get("diferenca").decimalValue()).isEqualByComparingTo("0.00");
        // compra não é despesa: não pede classificação de categoria
        for (JsonNode pendencia : ap.get("pendencias")) {
            assertThat(pendencia.get("codigo").asText()).isNotEqualTo("DESPESAS_NAO_CLASSIFICADAS");
        }

        // documento conferido sem obrigação gerada aparece como diferença da conferência de documentos
        documentoConferido("42", "4", "5.00", null, null);
        JsonNode depois = conferenciaDe(corpo(ler(apuracao, gerente).andExpect(status().isOk())), "DOCUMENTOS_OBRIGACOES");
        assertThat(depois.get("esperado").decimalValue()).isEqualByComparingTo("70.00");
        assertThat(depois.get("apurado").decimalValue()).isEqualByComparingTo("50.00");
        assertThat(depois.get("diferenca").decimalValue()).isEqualByComparingTo("20.00");
    }

    JsonNode conferenciaDe(JsonNode apuracao, String codigo) {
        for (JsonNode c : apuracao.get("conferencias")) {
            if (c.get("codigo").asText().equals(codigo)) {
                return c;
            }
        }
        throw new AssertionError("conferência ausente: " + codigo);
    }

    @Test
    void devolucaoLigaCreditoAObrigacaoDoDocumento() throws Exception {
        JsonNode doc = documentoConferido("32", "10", "5.00", null, null);
        String docId = doc.get("id").asText();
        JsonNode conta = corpo(postar(gerente, "/compras/documentos/" + docId + "/obrigacao",
                obrigacao(parcela(FusoDeTeste.hoje().plusDays(20), "50.00"))).andExpect(status().isCreated()));
        JsonNode dev = corpo(postar(estoquista, "/compras/devolucoes", devolucao("c1", docId, "EXCESSO", linhaDev(itemDoc(doc, arroz), "2")))
                .andExpect(status().isCreated()));
        assertThat(dev.get("contaPagarId").asText()).isEqualTo(conta.get("id").asText());
        // a obrigação não é alterada: o crédito é lançado à parte e compensado no pagamento
        JsonNode depois = corpo(ler("/financeiro/contas-pagar/" + conta.get("id").asText(), gerente));
        assertThat(depois.get("valorTotal").decimalValue()).isEqualByComparingTo("50.00");
        assertThat(depois.get("saldo").decimalValue()).isEqualByComparingTo("50.00");
    }

    @Test
    void devolucaoNaoPassaDoSaldoEExigeDocumentoConferido() throws Exception {
        JsonNode registrado = corpo(postar(estoquista, "/compras/documentos", documento("40", "", null, "50.00", null,
                item(arroz, "10", "5"))).andExpect(status().isCreated()));
        postar(estoquista, "/compras/devolucoes", devolucao("n1", registrado.get("id").asText(), "DEFEITO",
                linhaDev(itemDoc(registrado, arroz), "1"))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("DOCUMENTO_NAO_CONFERIDO"));
        postar(gerente, "/compras/documentos/" + registrado.get("id").asText() + "/obrigacao",
                obrigacao(parcela(FusoDeTeste.hoje().plusDays(5), "50.00"))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("DOCUMENTO_NAO_CONFERIDO"));

        JsonNode doc = documentoConferido("41", "10", "5.00", null, null);
        // metade da mercadoria já saiu do estoque: devolver mais que o saldo é recusado, sem efeito algum
        jdbc.update("update estoque_saldo set quantidade = 3 where produto_id = ?", arroz);
        postar(estoquista, "/compras/devolucoes", devolucao("n2", doc.get("id").asText(), "DEFEITO", linhaDev(itemDoc(doc, arroz), "5")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("SALDO_INSUFICIENTE"));
        assertThat(saldo(arroz)).isEqualByComparingTo("3");
        assertThat(jdbc.queryForObject("select count(*) from devolucao_fornecedor where loja_id = ?", Integer.class, loja1)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from fornecedor_credito where loja_id = ?", Integer.class, loja1)).isZero();
        // a chave não foi consumida pela recusa
        corpo(postar(estoquista, "/compras/devolucoes", devolucao("n2", doc.get("id").asText(), "DEFEITO", linhaDev(itemDoc(doc, arroz), "3")))
                .andExpect(status().isCreated()));
        assertThat(saldo(arroz)).isEqualByComparingTo("0");
        // o caixa não devolve
        postar(caixa, "/compras/devolucoes", devolucao("n3", doc.get("id").asText(), "DEFEITO", linhaDev(itemDoc(doc, arroz), "1")))
                .andExpect(status().isForbidden());
    }

    @Test
    void devolucoesSimultaneasNuncaPassamDoEntregue() throws Exception {
        JsonNode doc = documentoConferido("50", "10", "5.00", null, null);
        UUID dArroz = itemDoc(doc, arroz);
        String docId = doc.get("id").asText();
        ExecutorService pool = Executors.newFixedThreadPool(6);
        int criadas = 0;
        try {
            List<Future<Integer>> f = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                String chave = "p" + i;
                f.add(pool.submit(() -> postar(estoquista, "/compras/devolucoes", devolucao(chave, docId, "EXCESSO", linhaDev(dArroz, "4")))
                        .andReturn().getResponse().getStatus()));
            }
            for (Future<Integer> r : f) {
                int s = r.get();
                assertThat(s).isIn(201, 422);
                criadas += s == 201 ? 1 : 0;
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(criadas).isEqualTo(2); // 4 + 4 de 10 entregues; a terceira não cabe
        assertThat(saldo(arroz)).isEqualByComparingTo("2");
        assertThat(jdbc.queryForObject("select quantidade_devolvida from documento_compra_item where documento_id = ?::uuid",
                BigDecimal.class, docId)).isEqualByComparingTo("8");
        assertThat(jdbc.queryForObject("select count(*) from fornecedor_credito where loja_id = ?", Integer.class, loja1)).isEqualTo(2);
    }

    // ---------- apoio ----------

    JsonNode documentoConferido(String numero, String qtd, String custo, String lote, LocalDate validade) throws Exception {
        BigDecimal total = new BigDecimal(qtd).multiply(new BigDecimal(custo)).setScale(2);
        JsonNode doc = corpo(postar(estoquista, "/compras/documentos", documento(numero, "", null, total.toPlainString(), null,
                item(arroz, qtd, custo))).andExpect(status().isCreated()));
        String linha = "{\"documentoItemId\":\"" + itemDoc(doc, arroz) + "\",\"quantidadeEntregue\":" + qtd
                + (lote == null ? "" : ",\"lote\":\"" + lote + "\"") + (validade == null ? "" : ",\"validade\":\"" + validade + "\"") + "}";
        return corpo(postar(estoquista, "/compras/documentos/" + doc.get("id").asText() + "/conferencia", conferencia(null, linha))
                .andExpect(status().isCreated()));
    }

    String item(UUID produto, String qtd, String custo) {
        return "{\"produtoId\":\"" + produto + "\",\"quantidade\":" + qtd + ",\"custoUnitario\":" + custo + "}";
    }

    String pedidoItem(UUID produto, String qtd, String custo) {
        return item(produto, qtd, custo);
    }

    String documento(String numero, String serie, String chave, String total, String pedidoId, String... itens) {
        return documentoDe(fornecedor, numero, serie, chave, total, pedidoId, itens);
    }

    String documentoDe(UUID forn, String numero, String serie, String chave, String total, String pedidoId, String... itens) {
        return "{\"fornecedorId\":\"" + forn + "\",\"numero\":\"" + numero + "\",\"serie\":\"" + serie + "\""
                + (chave == null ? "" : ",\"chaveAcesso\":\"" + chave + "\"") + ",\"emissao\":\"" + FusoDeTeste.hoje().minusDays(1)
                + "\",\"valorTotal\":" + total + (pedidoId == null ? "" : ",\"pedidoId\":\"" + pedidoId + "\"")
                + ",\"itens\":[" + String.join(",", itens) + "]}";
    }

    String linhaConf(UUID documentoItem, String entregue, String justificativa) {
        return "{\"documentoItemId\":\"" + documentoItem + "\",\"quantidadeEntregue\":" + entregue
                + (justificativa == null ? "" : ",\"justificativa\":\"" + justificativa + "\"") + "}";
    }

    String conferencia(String justificativaTotal, String... linhas) {
        return "{" + (justificativaTotal == null ? "" : "\"justificativaTotal\":\"" + justificativaTotal + "\",")
                + "\"itens\":[" + String.join(",", linhas) + "]}";
    }

    String parcela(LocalDate vencimento, String valor) {
        return "{\"vencimento\":\"" + vencimento + "\",\"valor\":" + valor + "}";
    }

    String obrigacao(String... parcelas) {
        return "{\"parcelas\":[" + String.join(",", parcelas) + "]}";
    }

    String linhaDev(UUID documentoItem, String qtd) {
        return "{\"documentoItemId\":\"" + documentoItem + "\",\"quantidade\":" + qtd + "}";
    }

    String devolucao(String chave, String documentoId, String motivo, String... linhas) {
        return "{\"chaveOperacao\":\"" + chave + "\",\"documentoId\":\"" + documentoId + "\",\"motivo\":\"" + motivo
                + "\",\"itens\":[" + String.join(",", linhas) + "]}";
    }

    UUID itemDoc(JsonNode doc, UUID produto) {
        for (JsonNode i : doc.get("itens")) {
            if (i.get("produtoId").asText().equals(produto.toString())) {
                return UUID.fromString(i.get("id").asText());
            }
        }
        throw new AssertionError("item não encontrado");
    }

    JsonNode pedidoAprovado(String... itens) throws Exception {
        String corpo = "{\"fornecedorId\":\"" + fornecedor + "\",\"itens\":[" + String.join(",", itens) + "]}";
        JsonNode p = corpo(mvc.perform(post("/api/v1/lojas/{l}/compras/pedidos", loja1).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isCreated()));
        return corpo(mvc.perform(post("/api/v1/lojas/{l}/compras/pedidos/{id}/aprovar", loja1, p.get("id").asText())
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
    }

    ResultActions postar(String token, String caminho, String corpo) throws Exception {
        return mvc.perform(post("/api/v1/lojas/" + loja1 + caminho).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }


    ResultActions ler(String caminho, String token) throws Exception {
        return mvc.perform(get("/api/v1/lojas/" + loja1 + caminho).header("Authorization", "Bearer " + token));
    }

    BigDecimal saldo(UUID produto) {
        return jdbc.query("select quantidade from estoque_saldo where produto_id = ?",
                rs -> rs.next() ? rs.getBigDecimal(1) : BigDecimal.ZERO, produto);
    }

    UUID novoFornecedor(String nome) throws Exception {
        JsonNode f = corpo(mvc.perform(post("/api/v1/lojas/{l}/fornecedores", loja1).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"nome\":\"" + nome + "\",\"documento\":\"12345678000190\"}"))
                .andExpect(status().isCreated()));
        return UUID.fromString(f.get("id").asText());
    }

    UUID novoProduto(UUID loja, String unidade) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into produto (id, loja_id, sku, descricao, unidade, preco_atual) values (?,?,?,?,?,?)",
                id, loja, "SKU-" + id, "Produto " + id, unidade, new BigDecimal("9.90"));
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
