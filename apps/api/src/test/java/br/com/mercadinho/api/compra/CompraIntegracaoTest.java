package br.com.mercadinho.api.compra;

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

/** COM-01. Dados sintéticos; PostgreSQL isolado com as migrações Flyway reais. */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class CompraIntegracaoTest {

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
    UUID arroz; // UN
    UUID queijo; // KG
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
        fornecedor = novoFornecedor(gerente, loja1, "Distribuidora Alfa " + UUID.randomUUID());
    }

    // ---------- critério: duas entregas parciais conciliam o pedido ----------

    @Test
    void duasEntregasParciaisConciliamUmPedido() throws Exception {
        JsonNode pedido = pedidoAprovado(item(arroz, "100", "4.5"), item(queijo, "10", "38"));
        UUID pArroz = itemDe(pedido, arroz);
        UUID pQueijo = itemDe(pedido, queijo);
        assertThat(pedido.get("status").asText()).isEqualTo("APROVADO");
        assertThat(pedido.get("valorTotal").decimalValue()).isEqualByComparingTo("830.00");

        corpo(entregar(estoquista, pedido, "e1", linha(pArroz, "60", "4.5", null), linha(pQueijo, "4", "38", null))
                .andExpect(status().isCreated()));
        JsonNode meio = corpo(mvc.perform(get(url(pedido)).header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        assertThat(meio.get("status").asText()).isEqualTo("PARCIAL");
        assertThat(pendente(meio, arroz)).isEqualByComparingTo("40");
        assertThat(pendente(meio, queijo)).isEqualByComparingTo("6");

        corpo(entregar(estoquista, pedido, "e2", linha(pArroz, "40", "4.5", null), linha(pQueijo, "6", "38", null))
                .andExpect(status().isCreated()));
        JsonNode fim = corpo(mvc.perform(get(url(pedido)).header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        assertThat(fim.get("status").asText()).isEqualTo("RECEBIDO");
        assertThat(pendente(fim, arroz)).isEqualByComparingTo("0");
        assertThat(fim.get("recebimentos")).hasSize(2);
        assertThat(saldo(arroz)).isEqualByComparingTo("100");
        assertThat(saldo(queijo)).isEqualByComparingTo("10");
        // cada entrega virou movimento de entrada rastreável
        assertThat(jdbc.queryForObject("select count(*) from estoque_movimento where tipo = 'ENTRADA_RECEBIMENTO' and loja_id = ?",
                Integer.class, loja1)).isEqualTo(4);

        // pedido recebido por inteiro não aceita nova entrega
        entregar(estoquista, pedido, "e3", linha(pArroz, "1", "4.5", null)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("PEDIDO_NAO_RECEBIVEL"));
    }

    // ---------- critério: divergência exige justificativa ----------

    @Test
    void divergenciaDeQuantidadeOuCustoExigeJustificativa() throws Exception {
        JsonNode pedido = pedidoAprovado(item(arroz, "10", "4.5"));
        UUID pArroz = itemDe(pedido, arroz);

        entregar(estoquista, pedido, "d1", linha(pArroz, "12", "4.5", null)).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.codigo").value("JUSTIFICATIVA_OBRIGATORIA"));
        entregar(estoquista, pedido, "d2", linha(pArroz, "10", "4.9", "  ")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.codigo").value("JUSTIFICATIVA_OBRIGATORIA"));
        // a recusa não deixa recebimento, saldo nem consumo da chave
        assertThat(saldo(arroz)).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("select count(*) from recebimento where loja_id = ?", Integer.class, loja1)).isZero();

        JsonNode r = corpo(entregar(estoquista, pedido, "d1", linha(pArroz, "12", "4.9", "Fornecedor enviou 2 a mais; custo reajustado")) 
                .andExpect(status().isCreated()));
        assertThat(r.get("pedidoCompraId").asText()).isEqualTo(pedido.get("id").asText());
        assertThat(r.get("itens").get(0).get("divergencia").asText()).isEqualTo("QUANTIDADE,CUSTO");
        assertThat(r.get("itens").get(0).get("justificativa").asText()).contains("reajustado");
        assertThat(saldo(arroz)).isEqualByComparingTo("12");

        JsonNode depois = corpo(mvc.perform(get(url(pedido)).header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        assertThat(depois.get("status").asText()).isEqualTo("RECEBIDO");
        assertThat(depois.get("itens").get(0).get("quantidadePendente").decimalValue()).isEqualByComparingTo("0");
    }

    @Test
    void entregaMenorQueOPedidoNaoEDivergenciaEManteSaldoPendente() throws Exception {
        JsonNode pedido = pedidoAprovado(item(queijo, "10", "38"));
        corpo(entregar(estoquista, pedido, "m1", linha(itemDe(pedido, queijo), "2.5", "38", null)).andExpect(status().isCreated()));
        JsonNode p = corpo(mvc.perform(get(url(pedido)).header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        assertThat(pendente(p, queijo)).isEqualByComparingTo("7.5");
        assertThat(p.get("status").asText()).isEqualTo("PARCIAL");
    }

    // ---------- critério: reenvio não duplica entrada ----------

    @Test
    void reenvioNaoDuplicaEntrada() throws Exception {
        JsonNode pedido = pedidoAprovado(item(arroz, "50", "4"));
        UUID pArroz = itemDe(pedido, arroz);
        JsonNode primeiro = corpo(entregar(estoquista, pedido, "r1", linha(pArroz, "20", "4", null)).andExpect(status().isCreated()));
        JsonNode segundo = corpo(entregar(estoquista, pedido, "r1", linha(pArroz, "20", "4", null)).andExpect(status().isOk()));
        assertThat(segundo.get("id").asText()).isEqualTo(primeiro.get("id").asText());
        assertThat(saldo(arroz)).isEqualByComparingTo("20");
        JsonNode p = corpo(mvc.perform(get(url(pedido)).header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        assertThat(pendente(p, arroz)).isEqualByComparingTo("30");
        assertThat(jdbc.queryForObject("select count(*) from estoque_movimento where origem_tipo = 'RECEBIMENTO_ITEM' and loja_id = ?",
                Integer.class, loja1)).isEqualTo(1);

        // mesma chave com outro conteúdo é conflito
        entregar(estoquista, pedido, "r1", linha(pArroz, "21", "4", null)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CHAVE_OPERACAO_REUTILIZADA"));
    }

    @Test
    void reenviosSimultaneosGeramUmaUnicaEntrada() throws Exception {
        JsonNode pedido = pedidoAprovado(item(arroz, "50", "4"));
        UUID pArroz = itemDe(pedido, arroz);
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Future<Integer>> envios = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                envios.add(pool.submit(() -> entregar(estoquista, pedido, "sim-1", linha(pArroz, "10", "4", null))
                        .andReturn().getResponse().getStatus()));
            }
            int criados = 0;
            for (Future<Integer> f : envios) {
                int s = f.get();
                assertThat(s).isIn(200, 201);
                if (s == 201) {
                    criados++;
                }
            }
            assertThat(criados).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(saldo(arroz)).isEqualByComparingTo("10");
    }

    @Test
    void entregasDistintasSimultaneasNaoUltrapassamOSaldoSemJustificativa() throws Exception {
        JsonNode pedido = pedidoAprovado(item(arroz, "10", "4"));
        UUID pArroz = itemDe(pedido, arroz);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<Integer>> envios = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                String chave = "par-" + i;
                envios.add(pool.submit(() -> entregar(estoquista, pedido, chave, linha(pArroz, "6", "4", null))
                        .andReturn().getResponse().getStatus()));
            }
            int criados = 0;
            for (Future<Integer> f : envios) {
                if (f.get() == 201) {
                    criados++;
                }
            }
            // a 1ª (6) cabe; a 2ª excede o pendente (4) e fica sem justificativa; as demais também
            assertThat(criados).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(saldo(arroz)).isEqualByComparingTo("6");
    }

    // ---------- critério: cancelar o saldo pendente preserva o histórico ----------

    @Test
    void cancelarSaldoPendentePreservaHistorico() throws Exception {
        JsonNode pedido = pedidoAprovado(item(arroz, "100", "4.5"));
        UUID pArroz = itemDe(pedido, arroz);
        JsonNode rec = corpo(entregar(estoquista, pedido, "c1", linha(pArroz, "30", "4.5", null)).andExpect(status().isCreated()));

        JsonNode cancelado = corpo(mvc.perform(post(url(pedido) + "/cancelar").header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"motivo\":\"Fornecedor sem estoque do restante\"}"))
                .andExpect(status().isOk()));
        assertThat(cancelado.get("status").asText()).isEqualTo("SALDO_CANCELADO");
        assertThat(cancelado.get("cancelamentoMotivo").asText()).contains("sem estoque");
        assertThat(cancelado.get("itens").get(0).get("quantidadeRecebida").decimalValue()).isEqualByComparingTo("30");
        assertThat(cancelado.get("itens").get(0).get("quantidadeCancelada").decimalValue()).isEqualByComparingTo("70");
        assertThat(cancelado.get("itens").get(0).get("quantidadePendente").decimalValue()).isEqualByComparingTo("0");
        assertThat(cancelado.get("recebimentos")).hasSize(1);

        // histórico e estoque intactos
        assertThat(saldo(arroz)).isEqualByComparingTo("30");
        mvc.perform(get("/api/v1/lojas/{l}/estoque/recebimentos/{id}", loja1, rec.get("id").asText())
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select count(*) from estoque_movimento where loja_id = ?", Integer.class, loja1)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from auditoria where acao = 'PEDIDO_COMPRA_CANCELADO' and loja_id = ?",
                Integer.class, loja1)).isEqualTo(1);

        // não recebe mais, não cancela duas vezes, e o reenvio da entrega antiga continua devolvendo o original
        entregar(estoquista, pedido, "c2", linha(pArroz, "1", "4.5", null)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("PEDIDO_NAO_RECEBIVEL"));
        mvc.perform(post(url(pedido) + "/cancelar").header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"motivo\":\"de novo\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("PEDIDO_NAO_CANCELAVEL"));
        entregar(estoquista, pedido, "c1", linha(pArroz, "30", "4.5", null)).andExpect(status().isOk());
        assertThat(saldo(arroz)).isEqualByComparingTo("30");
    }

    @Test
    void pedidoSemEntregaCanceladoPorInteiroExigeMotivo() throws Exception {
        JsonNode pedido = pedidoAprovado(item(arroz, "10", "4"));
        mvc.perform(post(url(pedido) + "/cancelar").header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"motivo\":\"  \"}")).andExpect(status().isBadRequest());
        JsonNode c = corpo(mvc.perform(post(url(pedido) + "/cancelar").header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"motivo\":\"Pedido duplicado\"}")).andExpect(status().isOk()));
        assertThat(c.get("status").asText()).isEqualTo("CANCELADO");
    }

    // ---------- aprovação, validações e acesso ----------

    @Test
    void pedidoSoRecebeDepoisDeAprovadoEAprovacaoExigePermissao() throws Exception {
        JsonNode rascunho = criarPedido(estoquista, loja1, fornecedor, item(arroz, "10", "4"));
        assertThat(rascunho.get("status").asText()).isEqualTo("RASCUNHO");
        assertThat(rascunho.get("numero").asInt()).isPositive();
        UUID pArroz = itemDe(rascunho, arroz);
        entregar(estoquista, rascunho, "x1", linha(pArroz, "1", "4", null)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("PEDIDO_NAO_RECEBIVEL"));
        // estoquista cria, mas não aprova; operador de caixa nem consulta
        mvc.perform(post(url(rascunho) + "/aprovar").header("Authorization", "Bearer " + estoquista)).andExpect(status().isForbidden());
        mvc.perform(get(url(rascunho)).header("Authorization", "Bearer " + caixa)).andExpect(status().isForbidden());
        // rascunho pode ser editado; depois de aprovado, não
        mvc.perform(put(url(rascunho)).header("Authorization", "Bearer " + estoquista).contentType(MediaType.APPLICATION_JSON)
                .content(corpoPedido(fornecedor, item(arroz, "20", "4"), item(queijo, "5", "30"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.itens.length()").value(2));
        JsonNode ok = corpo(mvc.perform(post(url(rascunho) + "/aprovar").header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk()));
        assertThat(ok.get("status").asText()).isEqualTo("APROVADO");
        assertThat(ok.get("aprovadoEm").isNull()).isFalse();
        mvc.perform(put(url(rascunho)).header("Authorization", "Bearer " + estoquista).contentType(MediaType.APPLICATION_JSON)
                .content(corpoPedido(fornecedor, item(arroz, "99", "4")))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("PEDIDO_NAO_EDITAVEL"));
        mvc.perform(post(url(rascunho) + "/aprovar").header("Authorization", "Bearer " + gerente)).andExpect(status().isConflict());
    }

    @Test
    void recusaPedidoInvalido() throws Exception {
        criarPedidoStatus(gerente, loja1, corpoPedido(fornecedor, item(arroz, "10.5", "4")), 400, "QUANTIDADE_INVALIDA");
        criarPedidoStatus(gerente, loja1, corpoPedido(fornecedor, item(arroz, "0", "4")), 400, "QUANTIDADE_INVALIDA");
        criarPedidoStatus(gerente, loja1, corpoPedido(fornecedor, item(arroz, "1", "-1")), 400, "CUSTO_INVALIDO");
        criarPedidoStatus(gerente, loja1, corpoPedido(fornecedor, item(arroz, "1", "4"), item(arroz, "2", "4")), 400, "ITEM_DUPLICADO");
        criarPedidoStatus(gerente, loja1, corpoPedido(UUID.randomUUID(), item(arroz, "1", "4")), 404, "FORNECEDOR_NAO_ENCONTRADO");
        criarPedidoStatus(gerente, loja1, corpoPedido(fornecedor, item(UUID.randomUUID(), "1", "4")), 404, "PRODUTO_NAO_ENCONTRADO");
        criarPedidoStatus(gerente, loja1, "{\"fornecedorId\":\"" + fornecedor + "\",\"itens\":[]}", 400, null);
        assertThat(jdbc.queryForObject("select count(*) from pedido_compra where loja_id = ?", Integer.class, loja1)).isZero();
    }

    @Test
    void itemDeOutroPedidoOuLojaECaixaSemPermissaoSaoRecusados() throws Exception {
        JsonNode a = pedidoAprovado(item(arroz, "10", "4"));
        JsonNode b = pedidoAprovado(item(queijo, "10", "4"));
        entregar(estoquista, a, "o1", linha(itemDe(b, queijo), "1", "4", null)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("ITEM_PEDIDO_INVALIDO"));
        // gerente da loja 2 não vê nem opera o pedido da loja 1
        mvc.perform(get(url(a)).header("Authorization", "Bearer " + gerente2)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/compras/pedidos/{id}", loja2, a.get("id").asText())
                .header("Authorization", "Bearer " + gerente2)).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/lojas/{l}/compras/pedidos/{id}/aprovar", loja2, a.get("id").asText())
                .header("Authorization", "Bearer " + gerente2)).andExpect(status().isNotFound());
        entregar(caixa, a, "o2", linha(itemDe(a, arroz), "1", "4", null)).andExpect(status().isForbidden());
    }

    @Test
    void numeroDoPedidoEUnicoESequencialPorLojaEListagemFiltra() throws Exception {
        JsonNode p1 = criarPedido(gerente, loja1, fornecedor, item(arroz, "1", "4"));
        JsonNode p2 = criarPedido(gerente, loja1, fornecedor, item(arroz, "1", "4"));
        assertThat(p2.get("numero").asInt()).isEqualTo(p1.get("numero").asInt() + 1);
        mvc.perform(post(url(p2) + "/aprovar").header("Authorization", "Bearer " + gerente)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/lojas/{l}/compras/pedidos?status=APROVADO", loja1).header("Authorization", "Bearer " + estoquista))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].numero").value(p2.get("numero").asInt()));
        mvc.perform(get("/api/v1/lojas/{l}/compras/pedidos?status=XYZ", loja1).header("Authorization", "Bearer " + estoquista))
                .andExpect(status().isBadRequest());
    }

    // ---------- fornecedores ----------

    @Test
    void fornecedorEEditadoInativadoEInativoNaoRecebePedidos() throws Exception {
        JsonNode f = corpo(mvc.perform(post("/api/v1/lojas/{l}/fornecedores", loja1).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"nome\":\"Beta Ltda\",\"documento\":\"11222333000181\",\"contato\":\"Ana\",\"telefone\":\"11 5555-0000\",\"email\":\"ana@beta.test\"}"))
                .andExpect(status().isCreated()));
        UUID id = UUID.fromString(f.get("id").asText());
        assertThat(f.get("contato").asText()).isEqualTo("Ana");
        mvc.perform(put("/api/v1/lojas/{l}/fornecedores/{id}", loja1, id).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"nome\":\"Beta Comercial\",\"email\":\"errado\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("EMAIL_INVALIDO"));
        mvc.perform(put("/api/v1/lojas/{l}/fornecedores/{id}", loja1, id).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"nome\":\"Beta Comercial\",\"telefone\":\"11 5555-1111\",\"ativo\":false}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.nome").value("Beta Comercial"))
                .andExpect(jsonPath("$.ativo").value(false));
        criarPedidoStatus(gerente, loja1, corpoPedido(id, item(arroz, "1", "4")), 409, "FORNECEDOR_INATIVO");
        // outra loja não altera nem enxerga
        mvc.perform(put("/api/v1/lojas/{l}/fornecedores/{id}", loja2, id).header("Authorization", "Bearer " + gerente2)
                .contentType(MediaType.APPLICATION_JSON).content("{\"nome\":\"X\"}")).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/lojas/{l}/fornecedores/{id}", loja1, id).header("Authorization", "Bearer " + gerente2))
                .andExpect(status().isForbidden());
        // nome já usado por outro fornecedor
        mvc.perform(post("/api/v1/lojas/{l}/fornecedores", loja1).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"nome\":\"Outro\"}")).andExpect(status().isCreated());
        mvc.perform(put("/api/v1/lojas/{l}/fornecedores/{id}", loja1, id).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"nome\":\"outro\"}")).andExpect(status().isConflict());
    }

    // ---------- apoio ----------

    String item(UUID produto, String qtd, String custo) {
        return "{\"produtoId\":\"" + produto + "\",\"quantidade\":" + qtd + ",\"custoUnitario\":" + custo + "}";
    }

    String linha(UUID pedidoItem, String qtd, String custo, String justificativa) {
        return "{\"pedidoItemId\":\"" + pedidoItem + "\",\"quantidade\":" + qtd + ",\"custoUnitario\":" + custo
                + (justificativa == null ? "" : ",\"justificativa\":\"" + justificativa + "\"") + "}";
    }

    String corpoPedido(UUID forn, String... itens) {
        return "{\"fornecedorId\":\"" + forn + "\",\"observacao\":\"teste\",\"itens\":[" + String.join(",", itens) + "]}";
    }

    String url(JsonNode pedido) {
        return "/api/v1/lojas/" + loja1 + "/compras/pedidos/" + pedido.get("id").asText();
    }

    JsonNode criarPedido(String token, UUID loja, UUID forn, String... itens) throws Exception {
        return corpo(mvc.perform(post("/api/v1/lojas/{l}/compras/pedidos", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpoPedido(forn, itens))).andExpect(status().isCreated()));
    }

    void criarPedidoStatus(String token, UUID loja, String corpo, int esperado, String codigo) throws Exception {
        ResultActions r = mvc.perform(post("/api/v1/lojas/{l}/compras/pedidos", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().is(esperado));
        if (codigo != null) {
            r.andExpect(jsonPath("$.codigo").value(codigo));
        }
    }

    JsonNode pedidoAprovado(String... itens) throws Exception {
        JsonNode p = criarPedido(gerente, loja1, fornecedor, itens);
        return corpo(mvc.perform(post(url(p) + "/aprovar").header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
    }

    ResultActions entregar(String token, JsonNode pedido, String chave, String... linhas) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"documentoRef\":\"NF 123\",\"itens\":[" + String.join(",", linhas) + "]}";
        return mvc.perform(post(url(pedido) + "/recebimentos").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    UUID itemDe(JsonNode pedido, UUID produto) {
        for (JsonNode i : pedido.get("itens")) {
            if (i.get("produtoId").asText().equals(produto.toString())) {
                return UUID.fromString(i.get("id").asText());
            }
        }
        throw new AssertionError("item não encontrado");
    }

    BigDecimal pendente(JsonNode pedido, UUID produto) {
        for (JsonNode i : pedido.get("itens")) {
            if (i.get("produtoId").asText().equals(produto.toString())) {
                return i.get("quantidadePendente").decimalValue();
            }
        }
        throw new AssertionError("item não encontrado");
    }

    BigDecimal saldo(UUID produto) {
        return jdbc.query("select quantidade from estoque_saldo where produto_id = ?",
                rs -> rs.next() ? rs.getBigDecimal(1) : BigDecimal.ZERO, produto);
    }

    UUID novoFornecedor(String token, UUID loja, String nome) throws Exception {
        JsonNode f = corpo(mvc.perform(post("/api/v1/lojas/{l}/fornecedores", loja).header("Authorization", "Bearer " + token)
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
