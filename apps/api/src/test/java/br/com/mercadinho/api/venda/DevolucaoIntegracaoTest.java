package br.com.mercadinho.api.venda;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import br.com.mercadinho.api.acesso.PerfisPadrao;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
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

/** Dados sintéticos; PostgreSQL isolado com as migrações Flyway reais. */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class DevolucaoIntegracaoTest {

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
    String caixa;
    String gerente;
    String outraLoja;
    String turnoCaixa;
    String turnoGerente;
    UUID arroz;   // UN, R$ 10,00, saldo 20
    UUID queijo;  // KG, R$ 40,00, saldo 5

    @BeforeEach
    void cenario() throws Exception {
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
        caixa = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        gerente = entrar(criarUsuario(loja1, PerfisPadrao.GERENTE), loja1);
        outraLoja = entrar(criarUsuario(loja2, PerfisPadrao.GERENTE), loja2);
        arroz = novoProduto(loja1, "UN", "10.00", "20");
        queijo = novoProduto(loja1, "KG", "40.00", "5");
        turnoCaixa = abrirTurno(caixa, loja1, "PDV-1", "100.00");
        turnoGerente = abrirTurno(gerente, loja1, "PDV-2", "100.00");
    }

    // ---------- elegibilidade ----------

    @Test
    void devolucaoAcimaDaQuantidadeElegivelEhRecusadaSemEfeitoEEventoAutorizadoAjustaTudoEFicaAuditavel() throws Exception {
        // 4 arroz (40,00) pagos com R$ 50,00 em dinheiro (troco 10,00): dinheiro líquido 40,00
        JsonNode venda = venderArroz("v-1", "4", "[" + pagamento("DINHEIRO", "50.00", null) + "]");
        String vendaId = venda.get("id").asText();
        String item = venda.get("itens").get(0).get("id").asText();
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("16");

        devolver(gerente, vendaId, "d-1", turnoGerente, "Cliente desistiu", "[" + itemDev(item, "5", "REVENDA") + "]",
                "[" + pagamento("DINHEIRO", "50.00", null) + "]")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("DEVOLUCAO_ACIMA_DO_ELEGIVEL"));
        assertThat(contagem("venda_devolucao")).isZero();
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("16");
        assertThat(saldoCaixa(turnoGerente)).isEqualByComparingTo("100.00");

        // evento autorizado: 3 de 4 voltam ao saldo, R$ 30,00 saem do numerário do turno do gerente
        devolver(gerente, vendaId, "d-2", turnoGerente, "Cliente desistiu", "[" + itemDev(item, "3", "REVENDA") + "]",
                "[" + pagamento("DINHEIRO", "30.00", null) + "]")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.tipo").value("DEVOLUCAO"))
                .andExpect(jsonPath("$.numero").value(1))
                .andExpect(jsonPath("$.valorTotal").value(30.00))
                .andExpect(jsonPath("$.itens[0].quantidade").value(3))
                .andExpect(jsonPath("$.itens[0].destino").value("REVENDA"));
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("19");
        assertThat(saldoCaixa(turnoGerente)).isEqualByComparingTo("70.00");
        assertThat(jdbc.queryForObject("select count(*) from estoque_movimento where tipo = 'DEVOLUCAO_CLIENTE' and quantidade = 3 and loja_id = ?",
                Integer.class, loja1)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'VENDA_DEVOLVIDA'", Integer.class, loja1))
                .isEqualTo(1);

        // o que sobra é só 1: pedir 2 continua recusado, pedir 1 fecha a venda
        devolver(gerente, vendaId, "d-3", turnoGerente, "Outro motivo", "[" + itemDev(item, "2", "REVENDA") + "]",
                "[" + pagamento("DINHEIRO", "20.00", null) + "]")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("DEVOLUCAO_ACIMA_DO_ELEGIVEL"));
        mvc.perform(get("/api/v1/lojas/{l}/vendas/{v}/elegibilidade-devolucao", loja1, vendaId).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.situacao").value("DEVOLVIDA_PARCIAL"))
                .andExpect(jsonPath("$.itens[0].quantidadeElegivel").value(1))
                .andExpect(jsonPath("$.meios[0].meio").value("DINHEIRO"))
                .andExpect(jsonPath("$.meios[0].elegivel").value(10.00));
        devolver(gerente, vendaId, "d-4", turnoGerente, "Resto", "[" + itemDev(item, "1", "REVENDA") + "]",
                "[" + pagamento("DINHEIRO", "10.00", null) + "]").andExpect(status().isCreated()).andExpect(jsonPath("$.numero").value(2));
        mvc.perform(get("/api/v1/lojas/{l}/vendas/{v}/elegibilidade-devolucao", loja1, vendaId).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.situacao").value("DEVOLVIDA"));
        mvc.perform(get("/api/v1/lojas/{l}/vendas/{v}/devolucoes", loja1, vendaId).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
        // a venda original segue intacta para reimpressão
        mvc.perform(get("/api/v1/lojas/{l}/vendas/{v}", loja1, vendaId).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.total").value(40.00)).andExpect(jsonPath("$.status").value("CONCLUIDA"));
    }

    @Test
    void itemDescartadoNaoVoltaAoSaldoMasFicaRegistrado() throws Exception {
        JsonNode venda = venderArroz("v-desc", "2", "[" + pagamento("DINHEIRO", "20.00", null) + "]");
        String item = venda.get("itens").get(0).get("id").asText();
        devolver(gerente, venda.get("id").asText(), "d-desc", turnoGerente, "Embalagem avariada",
                "[" + itemDev(item, "1", "DESCARTE") + "]", "[" + pagamento("DINHEIRO", "10.00", null) + "]")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.itens[0].destino").value("DESCARTE"));
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("18");
        assertThat(jdbc.queryForObject("select count(*) from estoque_movimento where tipo = 'DEVOLUCAO_CLIENTE' and loja_id = ?",
                Integer.class, loja1)).isZero();
    }

    @Test
    void valorDevolvidoEhProporcionalAoItemComDescontoESomaExatamenteOTotal() throws Exception {
        // 3 arroz a 10,00 com R$ 0,01 de desconto = 29,99 (o gerente aprova o desconto)
        JsonNode v = corpo(vender(gerente, "v-prop", turnoGerente, "[" + itemVenda(arroz, "3", "0.01") + "]",
                "[" + pagamento("DINHEIRO", "30.00", null) + "]").andExpect(status().isCreated()));
        String vendaId = v.get("id").asText();
        String item = v.get("itens").get(0).get("id").asText();
        // 29,99 / 3 = 9,9966...: 10,00 + 9,99 + 10,00 (a última unidade leva o resto do arredondamento)
        String[] esperados = {"10.00", "9.99", "10.00"};
        BigDecimal soma = BigDecimal.ZERO;
        for (int i = 0; i < 3; i++) {
            JsonNode d = corpo(devolver(gerente, vendaId, "d-prop-" + i, turnoGerente, "Cliente desistiu",
                    "[" + itemDev(item, "1", "REVENDA") + "]", "[" + pagamento("DINHEIRO", esperados[i], null) + "]")
                    .andExpect(status().isCreated()));
            assertThat(d.get("valorTotal").decimalValue()).isEqualByComparingTo(esperados[i]);
            soma = soma.add(d.get("valorTotal").decimalValue());
        }
        assertThat(soma).isEqualByComparingTo("29.99");
    }

    // ---------- restituição ----------

    @Test
    void restituicaoDevePagarOValorDevolvidoENaoPassarDoPagoEmCadaMeio() throws Exception {
        // 2 arroz (20,00) + 0,5 kg de queijo (20,00): Pix 20,00 + dinheiro 20,00
        JsonNode v = corpo(vender(caixa, "v-misto", turnoCaixa, "[" + itemVenda(arroz, "2", null) + "," + itemVenda(queijo, "0.5", null) + "]",
                "[" + pagamento("PIX", "20.00", "TX-1") + "," + pagamento("DINHEIRO", "20.00", null) + "]").andExpect(status().isCreated()));
        String vendaId = v.get("id").asText();
        String itemQueijo = idItem(v, queijo);
        String itemArroz = idItem(v, arroz);

        // devolver o queijo (20,00) mas restituir só 10,00: divergente
        devolver(gerente, vendaId, "d-m1", turnoGerente, "Queijo vencido", "[" + itemDev(itemQueijo, "0.5", "DESCARTE") + "]",
                "[" + pagamento("DINHEIRO", "10.00", null) + "]")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("RESTITUICAO_DIVERGENTE"));
        // estorno de Pix sem referência
        devolver(gerente, vendaId, "d-m2", turnoGerente, "Queijo vencido", "[" + itemDev(itemQueijo, "0.5", "DESCARTE") + "]",
                "[" + pagamento("PIX", "20.00", null) + "]")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("REFERENCIA_INVALIDA"));
        // 30,00 em dinheiro, mas só 20,00 foram pagos em dinheiro
        devolver(gerente, vendaId, "d-m3", turnoGerente, "Tudo", "[" + itemDev(itemQueijo, "0.5", "REVENDA") + "," + itemDev(itemArroz, "1", "REVENDA") + "]",
                "[" + pagamento("DINHEIRO", "30.00", null) + "]")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("RESTITUICAO_ACIMA_DO_PAGO"));
        assertThat(contagem("venda_devolucao")).isZero();

        // queijo estornado no Pix; o mesmo estorno não pode ser usado em outra devolução
        devolver(gerente, vendaId, "d-m4", turnoGerente, "Queijo vencido", "[" + itemDev(itemQueijo, "0.5", "DESCARTE") + "]",
                "[" + pagamento("PIX", "20.00", "ESTORNO-1") + "]").andExpect(status().isCreated());
        assertThat(saldoCaixa(turnoGerente)).isEqualByComparingTo("100.00"); // Pix não mexe no numerário
        devolver(gerente, vendaId, "d-m5", turnoGerente, "Arroz", "[" + itemDev(itemArroz, "1", "REVENDA") + "]",
                "[" + pagamento("PIX", "10.00", "ESTORNO-1") + "]")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("REFERENCIA_RESTITUICAO_JA_REGISTRADA"));
        // o Pix já foi todo restituído: o arroz volta em dinheiro
        devolver(gerente, vendaId, "d-m6", turnoGerente, "Arroz", "[" + itemDev(itemArroz, "1", "REVENDA") + "]",
                "[" + pagamento("PIX", "10.00", "ESTORNO-2") + "]")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("RESTITUICAO_ACIMA_DO_PAGO"));
        devolver(gerente, vendaId, "d-m7", turnoGerente, "Arroz", "[" + itemDev(itemArroz, "1", "REVENDA") + "]",
                "[" + pagamento("DINHEIRO", "10.00", null) + "]").andExpect(status().isCreated());
        assertThat(saldoCaixa(turnoGerente)).isEqualByComparingTo("90.00");
    }

    @Test
    void restituicaoEmDinheiroNaoDeixaOSaldoDoTurnoNegativoEDesfazTudo() throws Exception {
        JsonNode venda = venderArroz("v-saldo", "2", "[" + pagamento("DINHEIRO", "20.00", null) + "]");
        // um segundo gerente com turno de fundo R$ 5,00 não consegue restituir R$ 20,00 em dinheiro
        String gerente2 = entrar(criarUsuario(loja1, PerfisPadrao.GERENTE), loja1);
        String turno2 = abrirTurno(gerente2, loja1, "PDV-4", "5.00");
        String item = venda.get("itens").get(0).get("id").asText();
        devolver(gerente2, venda.get("id").asText(), "d-pobre", turno2, "Cliente desistiu", "[" + itemDev(item, "2", "REVENDA") + "]",
                "[" + pagamento("DINHEIRO", "20.00", null) + "]")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("SALDO_CAIXA_INSUFICIENTE"));
        assertThat(contagem("venda_devolucao")).isZero();
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("18");
        assertThat(saldoCaixa(turno2)).isEqualByComparingTo("5.00");
    }

    // ---------- cancelamento ----------

    @Test
    void cancelamentoDevolveTudoEBloqueiaNovaDevolucao() throws Exception {
        JsonNode venda = corpo(vender(caixa, "v-canc", turnoCaixa, "[" + itemVenda(arroz, "2", null) + "," + itemVenda(queijo, "0.5", null) + "]",
                "[" + pagamento("CARTAO_DEBITO", "40.00", "NSU-7") + "]").andExpect(status().isCreated()));
        String vendaId = venda.get("id").asText();
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("18");
        assertThat(saldoEstoque(queijo)).isEqualByComparingTo("4.5");

        cancelar(caixa, vendaId, "c-0", turnoCaixa, "Erro de digitação", "[" + pagamento("CARTAO_DEBITO", "40.00", "EST-1") + "]")
                .andExpect(status().isForbidden()); // operador não aprova estorno
        cancelar(gerente, vendaId, "c-1", turnoGerente, "Erro de digitação", "[" + pagamento("CARTAO_DEBITO", "40.00", "EST-1") + "]")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.tipo").value("CANCELAMENTO"))
                .andExpect(jsonPath("$.valorTotal").value(40.00)).andExpect(jsonPath("$.itens.length()").value(2));
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("20");
        assertThat(saldoEstoque(queijo)).isEqualByComparingTo("5");
        mvc.perform(get("/api/v1/lojas/{l}/vendas/{v}/elegibilidade-devolucao", loja1, vendaId).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.situacao").value("CANCELADA"));
        cancelar(gerente, vendaId, "c-2", turnoGerente, "Outra vez", "[" + pagamento("CARTAO_DEBITO", "40.00", "EST-2") + "]")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("VENDA_JA_TEM_DEVOLUCAO"));
        devolver(gerente, vendaId, "c-3", turnoGerente, "Outra vez", "[" + itemDev(idItem(venda, arroz), "1", "REVENDA") + "]",
                "[" + pagamento("CARTAO_DEBITO", "10.00", "EST-3") + "]")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("DEVOLUCAO_ACIMA_DO_ELEGIVEL"));
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("20");
    }

    @Test
    void cancelamentoDepoisDeDevolucaoParcialEhRecusado() throws Exception {
        JsonNode venda = venderArroz("v-cp", "2", "[" + pagamento("DINHEIRO", "20.00", null) + "]");
        String vendaId = venda.get("id").asText();
        devolverNoCaixaDoGerente(vendaId, "d-cp", venda.get("itens").get(0).get("id").asText(), "1", null).andExpect(status().isCreated());
        cancelar(gerente, vendaId, "c-cp", turnoGerente, "Tudo", "[" + pagamento("DINHEIRO", "10.00", null) + "]")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("VENDA_JA_TEM_DEVOLUCAO"));
    }

    // ---------- reenvio e concorrência ----------

    @Test
    void reenvioNaoDuplicaEfeitosNemDepoisDoFechamentoDoTurno() throws Exception {
        JsonNode venda = venderArroz("v-re", "2", "[" + pagamento("DINHEIRO", "20.00", null) + "]");
        String vendaId = venda.get("id").asText();
        String item = venda.get("itens").get(0).get("id").asText();
        String itens = "[" + itemDev(item, "1", "REVENDA") + "]";
        String rest = "[" + pagamento("DINHEIRO", "10.00", null) + "]";
        String id = corpo(devolver(gerente, vendaId, "d-re", turnoGerente, "Cliente desistiu", itens, rest).andExpect(status().isCreated())).get("id").asText();
        devolver(gerente, vendaId, "d-re", turnoGerente, "Cliente desistiu", itens, rest)
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id));
        assertThat(contagem("venda_devolucao")).isEqualTo(1);
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("19");
        assertThat(saldoCaixa(turnoGerente)).isEqualByComparingTo("90.00");
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'VENDA_DEVOLVIDA'", Integer.class, loja1)).isEqualTo(1);

        // outro conteúdo com a mesma chave
        devolver(gerente, vendaId, "d-re", turnoGerente, "Cliente desistiu", "[" + itemDev(item, "2", "REVENDA") + "]",
                "[" + pagamento("DINHEIRO", "20.00", null) + "]")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("CHAVE_OPERACAO_REUTILIZADA"));

        // com o turno fechado, o reenvio ainda devolve o original
        jdbc.update("update turno_caixa set status = 'FECHADO', fechado_em = now() where id = ?::uuid", turnoGerente);
        devolver(gerente, vendaId, "d-re", turnoGerente, "Cliente desistiu", itens, rest).andExpect(status().isOk());
        assertThat(contagem("venda_devolucao")).isEqualTo(1);
    }

    @Test
    void devolucoesSimultaneasDoMesmoItemNaoPassamDoElegivel() throws Exception {
        JsonNode venda = venderArroz("v-par", "1", "[" + pagamento("DINHEIRO", "10.00", null) + "]");
        String vendaId = venda.get("id").asText();
        String item = venda.get("itens").get(0).get("id").asText();
        List<Integer> codigos = emParalelo(5, i -> devolver(gerente, vendaId, "d-par-" + i, turnoGerente, "Cliente desistiu",
                "[" + itemDev(item, "1", "REVENDA") + "]", "[" + pagamento("DINHEIRO", "10.00", null) + "]")
                .andReturn().getResponse().getStatus());
        assertThat(codigos).containsOnlyOnce(201).filteredOn(c -> c != 201).containsOnly(409);
        assertThat(contagem("venda_devolucao")).isEqualTo(1);
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("20");
        assertThat(saldoCaixa(turnoGerente)).isEqualByComparingTo("90.00");
    }

    @Test
    void reenviosSimultaneosDaMesmaDevolucaoGravamUmaSo() throws Exception {
        JsonNode venda = venderArroz("v-par2", "2", "[" + pagamento("DINHEIRO", "20.00", null) + "]");
        String vendaId = venda.get("id").asText();
        String item = venda.get("itens").get(0).get("id").asText();
        List<Integer> codigos = emParalelo(5, i -> devolver(gerente, vendaId, "d-mesma", turnoGerente, "Cliente desistiu",
                "[" + itemDev(item, "1", "REVENDA") + "]", "[" + pagamento("DINHEIRO", "10.00", null) + "]")
                .andReturn().getResponse().getStatus());
        assertThat(codigos).containsOnlyOnce(201).filteredOn(c -> c != 201).containsOnly(200);
        assertThat(contagem("venda_devolucao")).isEqualTo(1);
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("19");
    }

    // ---------- permissão, loja e banco ----------

    @Test
    void permissaoLojaETurnoSaoValidadosNaApi() throws Exception {
        JsonNode venda = venderArroz("v-perm", "2", "[" + pagamento("DINHEIRO", "20.00", null) + "]");
        String vendaId = venda.get("id").asText();
        String item = venda.get("itens").get(0).get("id").asText();
        String itens = "[" + itemDev(item, "1", "REVENDA") + "]";
        String rest = "[" + pagamento("DINHEIRO", "10.00", null) + "]";

        devolver(caixa, vendaId, "p-1", turnoCaixa, "Sem permissão", itens, rest).andExpect(status().isForbidden());
        devolver(gerente, vendaId, "p-2", turnoCaixa, "Turno de outro operador", itens, rest)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.codigo").value("TURNO_DE_OUTRO_OPERADOR"));
        // gerente de outra loja não enxerga a venda nem a devolve
        mvc.perform(post("/api/v1/lojas/{l}/vendas/{v}/devolucoes", loja1, vendaId).header("Authorization", "Bearer " + outraLoja)
                .contentType(MediaType.APPLICATION_JSON).content(corpoDevolucao("p-3", turnoGerente, "Outra loja", itens, rest)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/lojas/{l}/vendas/{v}/devolucoes", loja2, vendaId).header("Authorization", "Bearer " + outraLoja)
                .contentType(MediaType.APPLICATION_JSON).content(corpoDevolucao("p-4", turnoGerente, "Outra loja", itens, rest)))
                .andExpect(status().isNotFound());
        devolver(gerente, vendaId, "p-5", turnoGerente, "x", itens, rest).andExpect(status().isBadRequest());
        devolver(gerente, vendaId, "p-6", turnoGerente, "Item de outra venda", "[" + itemDev(UUID.randomUUID().toString(), "1", "REVENDA") + "]", rest)
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/lojas/{l}/vendas/{v}/devolucoes", loja1, vendaId).header("Authorization", "Bearer " + outraLoja))
                .andExpect(status().isForbidden());
        assertThat(contagem("venda_devolucao")).isZero();
    }

    @Test
    void bancoProtegeDevolucoesERestituicoes() throws Exception {
        JsonNode venda = venderArroz("v-imut", "2", "[" + pagamento("DINHEIRO", "20.00", null) + "]");
        devolverNoCaixaDoGerente(venda.get("id").asText(), "d-imut", venda.get("itens").get(0).get("id").asText(), "1", null)
                .andExpect(status().isCreated());
        for (String sql : List.of("update venda_devolucao set valor_total = 1", "delete from venda_devolucao",
                "update venda_devolucao_item set quantidade = 9", "delete from venda_devolucao_restituicao")) {
            try {
                jdbc.update(sql);
                throw new AssertionError("deveria ser imutável: " + sql);
            } catch (org.springframework.dao.DataAccessException esperado) {
                assertThat(esperado.getMostSpecificCause().getMessage()).contains("imutável");
            }
        }
    }

    // ---------- apoio ----------

    JsonNode venderArroz(String chave, String qtd, String pagamentos) throws Exception {
        return corpo(vender(caixa, chave, turnoCaixa, "[" + itemVenda(arroz, qtd, null) + "]", pagamentos).andExpect(status().isCreated()));
    }

    ResultActions devolverNoCaixaDoGerente(String vendaId, String chave, String item, String qtd, String destino) throws Exception {
        BigDecimal valor = jdbc.queryForObject("select round(total / quantidade * ?::numeric, 2) from venda_item where id = ?::uuid",
                BigDecimal.class, qtd, item);
        return devolver(gerente, vendaId, chave, turnoGerente, "Cliente desistiu", "[" + itemDev(item, qtd, destino == null ? "REVENDA" : destino) + "]",
                "[" + pagamento("DINHEIRO", valor.toPlainString(), null) + "]");
    }

    String idItem(JsonNode venda, UUID produto) {
        for (JsonNode i : venda.get("itens")) {
            if (i.get("produtoId").asText().equals(produto.toString())) {
                return i.get("id").asText();
            }
        }
        throw new AssertionError("produto fora da venda");
    }

    String itemVenda(UUID produto, String qtd, String desconto) {
        return "{\"produtoId\":\"" + produto + "\",\"quantidade\":" + qtd + (desconto == null ? "" : ",\"desconto\":" + desconto) + "}";
    }

    String itemDev(String vendaItemId, String qtd, String destino) {
        return "{\"vendaItemId\":\"" + vendaItemId + "\",\"quantidade\":" + qtd + ",\"destino\":\"" + destino + "\"}";
    }

    String pagamento(String meio, String valor, String referencia) {
        return "{\"meio\":\"" + meio + "\",\"valor\":" + valor
                + (referencia == null ? "" : ",\"referenciaExterna\":\"" + referencia + "\"") + "}";
    }

    String corpoDevolucao(String chave, String turnoId, String motivo, String itens, String restituicoes) {
        return "{\"chaveOperacao\":\"" + chave + "\",\"turnoId\":\"" + turnoId + "\",\"motivo\":\"" + motivo + "\",\"itens\":" + itens
                + ",\"restituicoes\":" + restituicoes + "}";
    }

    ResultActions vender(String token, String chave, String turnoId, String itens, String pagamentos) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"turnoId\":\"" + turnoId + "\",\"itens\":" + itens
                + ",\"pagamentos\":" + pagamentos + "}";
        return mvc.perform(post("/api/v1/lojas/{l}/vendas", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    ResultActions devolver(String token, String vendaId, String chave, String turnoId, String motivo, String itens,
                           String restituicoes) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/vendas/{v}/devolucoes", loja1, vendaId).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpoDevolucao(chave, turnoId, motivo, itens, restituicoes)));
    }

    ResultActions cancelar(String token, String vendaId, String chave, String turnoId, String motivo, String restituicoes) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"turnoId\":\"" + turnoId + "\",\"motivo\":\"" + motivo
                + "\",\"restituicoes\":" + restituicoes + "}";
        return mvc.perform(post("/api/v1/lojas/{l}/vendas/{v}/cancelamento", loja1, vendaId).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    interface Tarefa {
        int executar(int i) throws Exception;
    }

    List<Integer> emParalelo(int n, Tarefa tarefa) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch largada = new CountDownLatch(1);
        List<Future<Integer>> futuros = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            int indice = i;
            Callable<Integer> c = () -> {
                largada.await();
                return tarefa.executar(indice);
            };
            futuros.add(pool.submit(c));
        }
        largada.countDown();
        List<Integer> codigos = new ArrayList<>();
        for (Future<Integer> f : futuros) {
            codigos.add(f.get());
        }
        pool.shutdown();
        return codigos;
    }

    String abrirTurno(String token, UUID loja, String terminal, String fundo) throws Exception {
        String corpo = "{\"chaveOperacao\":\"t-" + UUID.randomUUID() + "\",\"terminal\":\"" + terminal + "\",\"fundoInicial\":" + fundo + "}";
        return corpo(mvc.perform(post("/api/v1/lojas/{l}/caixa/turnos", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isCreated())).get("id").asText();
    }

    BigDecimal saldoCaixa(String turno) {
        return jdbc.queryForObject("""
                select coalesce(sum(case when tipo in ('SANGRIA', 'DEVOLUCAO') then -valor else valor end), 0)
                from caixa_movimento where turno_id = ?::uuid and status = 'CONFIRMADO'
                """, BigDecimal.class, turno);
    }

    int contagem(String tabela) {
        return jdbc.queryForObject("select count(*) from " + tabela + " where loja_id = ?", Integer.class, loja1);
    }

    BigDecimal saldoEstoque(UUID produto) {
        return jdbc.queryForObject("select coalesce((select quantidade from estoque_saldo where produto_id = ?), 0)", BigDecimal.class, produto);
    }

    UUID novoProduto(UUID loja, String unidade, String preco, String saldo) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into produto (id, loja_id, sku, descricao, unidade, preco_atual) values (?,?,?,?,?,?)",
                id, loja, "SKU-" + id, "Produto " + id, unidade, new BigDecimal(preco));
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
