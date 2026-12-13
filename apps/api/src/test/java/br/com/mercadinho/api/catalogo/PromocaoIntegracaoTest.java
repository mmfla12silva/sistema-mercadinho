package br.com.mercadinho.api.catalogo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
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

/**
 * CAT-03: promoções por loja, vigência, prioridade e acúmulo; desconto promocional e desconto manual autorizado;
 * preço aplicado e sua origem preservados na venda e na devolução. Dados sintéticos; PostgreSQL isolado.
 */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class PromocaoIntegracaoTest {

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
    String gerenteEmail;
    String gerenteLoja2;
    String turnoCaixa;
    String turnoGerente;
    UUID arroz;   // UN, R$ 10,00
    UUID queijo;  // KG, R$ 40,00
    UUID produtoLoja2;

    @BeforeEach
    void cenario() throws Exception {
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
        caixa = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        gerenteEmail = criarUsuario(loja1, PerfisPadrao.GERENTE);
        gerente = entrar(gerenteEmail, loja1);
        gerenteLoja2 = entrar(criarUsuario(loja2, PerfisPadrao.GERENTE), loja2);
        arroz = novoProduto(loja1, "UN", "10.00", "100");
        queijo = novoProduto(loja1, "KG", "40.00", "50");
        produtoLoja2 = novoProduto(loja2, "UN", "10.00", "10");
        turnoCaixa = abrirTurno(caixa, loja1, "PDV-1", "100.00");
        turnoGerente = abrirTurno(gerente, loja1, "PDV-2", "100.00");
    }

    // ---------- cadastro e acesso ----------

    @Test
    void gerenteCadastraPromocaoVigenteQueAparecePdvEFiltrosESoDaPropriaLoja() throws Exception {
        JsonNode p = corpo(criar(gerente, "Arroz 10% off", "PERCENTUAL", "10.00", "1", 1, false, agora(), agora().plusDays(1), arroz)
                .andExpect(status().isCreated()).andExpect(jsonPath("$.situacao").value("VIGENTE"))
                .andExpect(jsonPath("$.produtoIds[0]").value(arroz.toString())));
        UUID id = UUID.fromString(p.get("id").asText());
        criar(gerente, "Queijo futuro", "PRECO_FIXO", "35.00", "1", 5, true, agora().plusDays(1), agora().plusDays(2), queijo)
                .andExpect(status().isCreated()).andExpect(jsonPath("$.situacao").value("AGENDADA"));

        mvc.perform(get("/api/v1/lojas/{l}/promocoes/pdv", loja1).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
        mvc.perform(get("/api/v1/lojas/{l}/promocoes", loja1).param("situacao", "VIGENTE").header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].id").value(id.toString()));
        mvc.perform(get("/api/v1/lojas/{l}/promocoes", loja1).param("produtoId", queijo.toString()).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].nome").value("Queijo futuro"));
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'PROMOCAO_CRIADA'", Integer.class, loja1))
                .isEqualTo(2);

        // outra loja não enxerga nem acessa
        mvc.perform(get("/api/v1/lojas/{l}/promocoes", loja2).header("Authorization", "Bearer " + gerenteLoja2))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/v1/lojas/{l}/promocoes/{id}", loja2, id).header("Authorization", "Bearer " + gerenteLoja2))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.codigo").value("PROMOCAO_NAO_ENCONTRADA"));
        mvc.perform(get("/api/v1/lojas/{l}/promocoes", loja1).header("Authorization", "Bearer " + gerenteLoja2))
                .andExpect(status().isForbidden());
        // produto de outra loja não entra na promoção
        criar(gerenteLoja2, "Produto alheio", "PERCENTUAL", "10.00", "1", 1, false, agora(), agora().plusDays(1), arroz)
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.codigo").value("PRODUTO_NAO_ENCONTRADO"));
    }

    @Test
    void operadorLeMasNaoCadastraEDadosInvalidosSaoRecusados() throws Exception {
        criar(caixa, "Sem permissão", "PERCENTUAL", "10.00", "1", 1, false, agora(), agora().plusDays(1), arroz)
                .andExpect(status().isForbidden());
        criar(gerente, "Cem por cento", "PERCENTUAL", "100.00", "1", 1, false, agora(), agora().plusDays(1), arroz)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("VALOR_INVALIDO"));
        criar(gerente, "Quantidade zero", "PERCENTUAL", "10.00", "0", 1, false, agora(), agora().plusDays(1), arroz)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("QUANTIDADE_MINIMA_INVALIDA"));
        criar(gerente, "Prioridade", "PERCENTUAL", "10.00", "1", 0, false, agora(), agora().plusDays(1), arroz)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("PRIORIDADE_INVALIDA"));
        criar(gerente, "Fim antes do início", "PERCENTUAL", "10.00", "1", 1, false, agora().plusDays(2), agora().plusDays(1), arroz)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("VIGENCIA_INVALIDA"));
        criar(gerente, "Retroativa", "PERCENTUAL", "10.00", "1", 1, false, agora().minusHours(2), agora().plusDays(1), arroz)
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.codigo").value("PROMOCAO_INICIO_NO_PASSADO"));
        criar(gerente, "Já expirada", "PERCENTUAL", "10.00", "1", 1, false, agora().minusDays(2), agora().minusDays(1), arroz)
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.codigo").value("PROMOCAO_FIM_NO_PASSADO"));
        assertThat(contagem("promocao")).isZero();
    }

    @Test
    void encerrarCancelarEEditarRespeitamASituacaoESeSerializam() throws Exception {
        UUID agendada = UUID.fromString(corpo(criar(gerente, "Agendada", "PERCENTUAL", "10.00", "1", 1, false, agora().plusDays(1),
                agora().plusDays(2), arroz).andExpect(status().isCreated())).get("id").asText());
        // antes de iniciar pode editar
        mvc.perform(put("/api/v1/lojas/{l}/promocoes/{id}", loja1, agendada).header("Authorization", "Bearer " + gerente)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(corpoPromocao("Agendada editada", "PERCENTUAL", "12.00", "1", 1, false, agora().plusDays(1), agora().plusDays(3), arroz)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.nome").value("Agendada editada")).andExpect(jsonPath("$.valor").value(12.00));
        // cancelar a agendada exige motivo e permissão
        encerrar(gerente, agendada, "").andExpect(status().isBadRequest());
        encerrar(caixa, agendada, "Sem permissão").andExpect(status().isForbidden());
        encerrar(gerente, agendada, "Erro de digitação").andExpect(status().isOk()).andExpect(jsonPath("$.situacao").value("CANCELADA"))
                .andExpect(jsonPath("$.motivoEncerramento").value("Erro de digitação"));
        encerrar(gerente, agendada, "De novo").andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("PROMOCAO_JA_ENCERRADA"));

        // vigente: não edita, só encerra; encerramentos simultâneos acontecem uma vez
        UUID vigente = promoSql(loja1, "Vigente", "PERCENTUAL", "10.00", "1", 1, false, agora().minusHours(1), agora().plusHours(1), arroz);
        mvc.perform(put("/api/v1/lojas/{l}/promocoes/{id}", loja1, vigente).header("Authorization", "Bearer " + gerente)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(corpoPromocao("Mudou", "PERCENTUAL", "50.00", "1", 1, false, agora().plusDays(1), agora().plusDays(3), arroz)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("PROMOCAO_JA_INICIADA"));
        List<Integer> codigos = emParalelo(4, i -> encerrar(gerente, vigente, "Fim antecipado " + i).andReturn().getResponse().getStatus());
        assertThat(codigos.stream().filter(c -> c == 200)).hasSize(1);
        assertThat(codigos.stream().filter(c -> c == 409)).hasSize(3);
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'PROMOCAO_ENCERRADA'", Integer.class, loja1))
                .isEqualTo(2);
    }

    // ---------- início e expiração na venda ----------

    @Test
    void vendaAplicaSoAPromocaoVigenteECopiaPrecoDeTabelaDescontoEOrigemNoItem() throws Exception {
        promoSql(loja1, "Expirada 30%", "PERCENTUAL", "30.00", "1", 1, false, agora().minusDays(3), agora().minusDays(1), arroz);
        promoSql(loja1, "Futura 20%", "PERCENTUAL", "20.00", "1", 1, false, agora().plusDays(1), agora().plusDays(2), arroz);
        UUID vigente = promoSql(loja1, "Vigente 30%", "PERCENTUAL", "30.00", "1", 5, false, agora().minusHours(1), agora().plusHours(1), arroz);

        // o operador vende sem aprovação: o desconto promocional foi autorizado ao cadastrar a promoção
        JsonNode v = corpo(vender(caixa, "p-1", turnoCaixa, "[" + item(arroz, "3", null, "10.00", null) + "]",
                "[" + pagamento("DINHEIRO", "21.00", null) + "]").andExpect(status().isCreated())
                .andExpect(jsonPath("$.subtotal").value(30.00)).andExpect(jsonPath("$.descontoTotal").value(9.00))
                .andExpect(jsonPath("$.descontoPromocional").value(9.00)).andExpect(jsonPath("$.total").value(21.00))
                .andExpect(jsonPath("$.descontoAprovadorId").doesNotExist()));
        JsonNode it = v.get("itens").get(0);
        assertThat(it.get("precoUnitario").decimalValue()).isEqualByComparingTo("10.00");
        assertThat(it.get("desconto").decimalValue()).isEqualByComparingTo("9.00");
        assertThat(it.get("descontoPromocional").decimalValue()).isEqualByComparingTo("9.00");
        assertThat(it.get("total").decimalValue()).isEqualByComparingTo("21.00");
        assertThat(it.get("promocoes")).hasSize(1);
        JsonNode origem = it.get("promocoes").get(0);
        assertThat(origem.get("promocaoId").asText()).isEqualTo(vigente.toString());
        assertThat(origem.get("nome").asText()).isEqualTo("Vigente 30%");
        assertThat(origem.get("tipo").asText()).isEqualTo("PERCENTUAL");
        assertThat(origem.get("valorRegra").decimalValue()).isEqualByComparingTo("30.00");
        assertThat(origem.get("prioridade").asInt()).isEqualTo(5);
        assertThat(origem.get("desconto").decimalValue()).isEqualByComparingTo("9.00");
        assertThat(contagem("venda_item_promocao")).isEqualTo(1);

        // um produto sem promoção vigente segue pelo preço de tabela, sem regra gravada
        JsonNode sem = corpo(vender(caixa, "p-2", turnoCaixa, "[" + item(queijo, "1", null, "40.00", "0.00") + "]",
                "[" + pagamento("DINHEIRO", "40.00", null) + "]").andExpect(status().isCreated())
                .andExpect(jsonPath("$.descontoPromocional").value(0)));
        assertThat(sem.get("itens").get(0).get("promocoes")).isEmpty();
        assertThat(contagem("venda_item_promocao")).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'VENDA_CONCLUIDA' and detalhe like '%descontoPromocional=9.00%'",
                Integer.class, loja1)).isEqualTo(1);
    }

    @Test
    void quantidadeMinimaCondicionaAPromocaoNaLinha() throws Exception {
        promoSql(loja1, "Leve 3 por 8,00", "PRECO_FIXO", "8.00", "3", 1, false, agora().minusHours(1), agora().plusHours(1), arroz);
        vender(caixa, "q-1", turnoCaixa, "[" + item(arroz, "2", null, null, null) + "]", "[" + pagamento("DINHEIRO", "20.00", null) + "]")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.descontoPromocional").value(0)).andExpect(jsonPath("$.total").value(20.00));
        vender(caixa, "q-2", turnoCaixa, "[" + item(arroz, "3", null, null, null) + "]", "[" + pagamento("DINHEIRO", "24.00", null) + "]")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.descontoPromocional").value(6.00)).andExpect(jsonPath("$.total").value(24.00));
    }

    // ---------- regras concorrentes ----------

    @Test
    void prioridadeDecideEntreRegrasQueNaoAcumulamEEmpateVaiParaOMaiorDesconto() throws Exception {
        promoSql(loja1, "Prio 2 - 20%", "PERCENTUAL", "20.00", "1", 2, false, agora().minusHours(1), agora().plusHours(1), arroz);
        promoSql(loja1, "Prio 1 - 10%", "PERCENTUAL", "10.00", "1", 1, false, agora().minusHours(1), agora().plusHours(1), arroz);
        JsonNode v = corpo(vender(caixa, "c-1", turnoCaixa, "[" + item(arroz, "1", null, null, null) + "]",
                "[" + pagamento("DINHEIRO", "9.00", null) + "]").andExpect(status().isCreated()).andExpect(jsonPath("$.total").value(9.00)));
        assertThat(v.get("itens").get(0).get("promocoes")).hasSize(1);
        assertThat(v.get("itens").get(0).get("promocoes").get(0).get("nome").asText()).isEqualTo("Prio 1 - 10%");

        // empate de prioridade: vence o maior desconto
        promoSql(loja1, "Prio 1 - 15%", "PERCENTUAL", "15.00", "1", 1, false, agora().minusHours(1), agora().plusHours(1), arroz);
        JsonNode v2 = corpo(vender(caixa, "c-2", turnoCaixa, "[" + item(arroz, "1", null, null, null) + "]",
                "[" + pagamento("DINHEIRO", "8.50", null) + "]").andExpect(status().isCreated()).andExpect(jsonPath("$.total").value(8.50)));
        assertThat(v2.get("itens").get(0).get("promocoes").get(0).get("nome").asText()).isEqualTo("Prio 1 - 15%");
    }

    @Test
    void regrasAcumulaveisSomamNaOrdemDePrioridadeEAsDemaisFicamDeFora() throws Exception {
        promoSql(loja1, "X 10% acumula", "PERCENTUAL", "10.00", "1", 1, true, agora().minusHours(1), agora().plusHours(1), queijo);
        promoSql(loja1, "Y 5% acumula", "PERCENTUAL", "5.00", "1", 2, true, agora().minusHours(1), agora().plusHours(1), queijo);
        promoSql(loja1, "Z 50% isolada", "PERCENTUAL", "50.00", "1", 3, false, agora().minusHours(1), agora().plusHours(1), queijo);
        // 1 kg a 40,00: X = 4,00 (36,00), Y = 5% de 36,00 = 1,80; Z não soma por não ser acumulável
        JsonNode v = corpo(vender(caixa, "a-1", turnoCaixa, "[" + item(queijo, "1", null, null, null) + "]",
                "[" + pagamento("DINHEIRO", "34.20", null) + "]").andExpect(status().isCreated())
                .andExpect(jsonPath("$.descontoPromocional").value(5.80)).andExpect(jsonPath("$.total").value(34.20)));
        JsonNode regras = v.get("itens").get(0).get("promocoes");
        assertThat(regras).hasSize(2);
        assertThat(regras.get(0).get("ordem").asInt()).isEqualTo(1);
        assertThat(regras.get(0).get("desconto").decimalValue()).isEqualByComparingTo("4.00");
        assertThat(regras.get(1).get("ordem").asInt()).isEqualTo(2);
        assertThat(regras.get(1).get("desconto").decimalValue()).isEqualByComparingTo("1.80");
    }

    // ---------- desconto autorizado ----------

    @Test
    void descontoManualSobrePromocaoContinuaExigindoAutorizacaoESoOManualVaiParaAprovacao() throws Exception {
        promoSql(loja1, "Arroz 10%", "PERCENTUAL", "10.00", "1", 1, false, agora().minusHours(1), agora().plusHours(1), arroz);
        String itens = "[" + item(arroz, "2", "1.00", null, null) + "]"; // 20,00 - 2,00 (promo) - 1,00 (manual) = 17,00
        String pg = "[" + pagamento("DINHEIRO", "17.00", null) + "]";
        vender(caixa, "d-1", turnoCaixa, itens, pg).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("DESCONTO_NAO_AUTORIZADO"));
        assertThat(contagem("venda")).isZero();
        assertThat(contagem("venda_item_promocao")).isZero();

        // desconto manual além do que sobra após a promoção é inválido
        vender(gerente, "d-2", turnoGerente, "[" + item(arroz, "1", "9.50", null, null) + "]", "[" + pagamento("DINHEIRO", "10.00", null) + "]")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("DESCONTO_INVALIDO"));

        // o gerente presente aprova o manual: a venda guarda os dois descontos separados e quem aprovou
        JsonNode v = corpo(vender(caixa, "d-3", turnoCaixa, itens, pg, "{\"email\":\"" + gerenteEmail + "\",\"senha\":\"" + SENHA + "\"}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.descontoTotal").value(3.00))
                .andExpect(jsonPath("$.descontoPromocional").value(2.00)).andExpect(jsonPath("$.total").value(17.00))
                .andExpect(jsonPath("$.descontoAprovadorId").value(idDe(gerenteEmail).toString())));
        JsonNode it = v.get("itens").get(0);
        assertThat(it.get("desconto").decimalValue()).isEqualByComparingTo("3.00");
        assertThat(it.get("descontoPromocional").decimalValue()).isEqualByComparingTo("2.00");
        assertThat(jdbc.queryForObject("select detalhe from auditoria where loja_id = ? and acao = 'DESCONTO_APROVADO'", String.class, loja1))
                .contains("desconto=1.00");
    }

    // ---------- preço aplicado preservado ----------

    @Test
    void vendaEDevolucaoMantemOPrecoAplicadoEASuaOrigemMesmoDepoisDeMudarPrecoEEncerrarAPromocao() throws Exception {
        UUID promo = promoSql(loja1, "Arroz 10%", "PERCENTUAL", "10.00", "1", 1, false, agora().minusHours(1), agora().plusHours(1), arroz);
        JsonNode venda = corpo(vender(gerente, "r-1", turnoGerente, "[" + item(arroz, "3", null, null, null) + "]",
                "[" + pagamento("DINHEIRO", "27.00", null) + "]").andExpect(status().isCreated()).andExpect(jsonPath("$.total").value(27.00)));
        String vendaId = venda.get("id").asText();
        String itemId = venda.get("itens").get(0).get("id").asText();

        // o catálogo muda de preço e a promoção é encerrada: a venda original não muda
        mvc.perform(put("/api/v1/lojas/{l}/produtos/{p}/preco", loja1, arroz).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"preco\":12.00,\"motivo\":\"Reajuste\"}")).andExpect(status().isOk());
        encerrar(gerente, promo, "Fim da campanha").andExpect(status().isOk());
        mvc.perform(get("/api/v1/lojas/{l}/vendas/{v}", loja1, vendaId).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(27.00)).andExpect(jsonPath("$.descontoPromocional").value(3.00))
                .andExpect(jsonPath("$.itens[0].precoUnitario").value(10.00))
                .andExpect(jsonPath("$.itens[0].promocoes[0].nome").value("Arroz 10%"))
                .andExpect(jsonPath("$.itens[0].promocoes[0].promocaoId").value(promo.toString()));

        // elegibilidade mostra preço e origem; devolver 1 unidade devolve 9,00 (27,00 / 3), não o preço de tabela atual
        mvc.perform(get("/api/v1/lojas/{l}/vendas/{v}/elegibilidade-devolucao", loja1, vendaId).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk()).andExpect(jsonPath("$.itens[0].precoUnitario").value(10.00))
                .andExpect(jsonPath("$.itens[0].descontoPromocional").value(3.00))
                .andExpect(jsonPath("$.itens[0].promocoes[0].nome").value("Arroz 10%"))
                .andExpect(jsonPath("$.itens[0].valorElegivel").value(27.00));
        devolver(gerente, vendaId, "r-d1", itemId, "1", "9.00").andExpect(status().isCreated())
                .andExpect(jsonPath("$.valorTotal").value(9.00)).andExpect(jsonPath("$.itens[0].valor").value(9.00))
                .andExpect(jsonPath("$.itens[0].precoUnitario").value(10.00)).andExpect(jsonPath("$.itens[0].descontoPromocional").value(3.00))
                .andExpect(jsonPath("$.itens[0].promocoes[0].nome").value("Arroz 10%"))
                .andExpect(jsonPath("$.itens[0].promocoes[0].valorRegra").value(10.00));
        devolver(gerente, vendaId, "r-d2", itemId, "2", "18.00").andExpect(status().isCreated()).andExpect(jsonPath("$.valorTotal").value(18.00));
        assertThat(jdbc.queryForObject("select sum(valor) from venda_devolucao_item where venda_item_id = ?::uuid", BigDecimal.class, itemId))
                .isEqualByComparingTo("27.00");
        // nada mais a devolver
        devolver(gerente, vendaId, "r-d3", itemId, "1", "9.00").andExpect(status().is4xxClientError());
    }

    @Test
    void regraAplicadaEAVendaSaoImutaveisNoBanco() throws Exception {
        promoSql(loja1, "Arroz 10%", "PERCENTUAL", "10.00", "1", 1, false, agora().minusHours(1), agora().plusHours(1), arroz);
        vender(caixa, "i-1", turnoCaixa, "[" + item(arroz, "1", null, null, null) + "]", "[" + pagamento("DINHEIRO", "9.00", null) + "]")
                .andExpect(status().isCreated());
        assertThatThrownBy(() -> jdbc.update("update venda_item_promocao set desconto = 0.01 where loja_id = ?", loja1))
                .hasMessageContaining("imutável");
        assertThatThrownBy(() -> jdbc.update("delete from venda_item_promocao where loja_id = ?", loja1)).hasMessageContaining("imutável");
        assertThatThrownBy(() -> jdbc.update("update venda_item set desconto_promocional = 99 where loja_id = ?", loja1))
                .isInstanceOf(Exception.class);
    }

    // ---------- desatualização do PDV ----------

    @Test
    void promocaoDesatualizadaNoPdvEhRecusadaSemGravarNadaEReenvioDeVendaCertaNaoDuplica() throws Exception {
        promoSql(loja1, "Arroz 10%", "PERCENTUAL", "10.00", "1", 1, false, agora().minusHours(1), agora().plusHours(1), arroz);
        // terminal com lista antiga, sem a promoção: esperava desconto 0
        vender(caixa, "e-1", turnoCaixa, "[" + item(arroz, "1", null, "10.00", "0.00") + "]", "[" + pagamento("DINHEIRO", "10.00", null) + "]")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("PROMOCAO_ALTERADA"));
        assertThat(contagem("venda")).isZero();
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("100");

        // terminal atualizado: confere e grava; o reenvio com a mesma chave devolve a mesma venda
        JsonNode v = corpo(vender(caixa, "e-2", turnoCaixa, "[" + item(arroz, "1", null, "10.00", "1.00") + "]",
                "[" + pagamento("DINHEIRO", "9.00", null) + "]").andExpect(status().isCreated()));
        vender(caixa, "e-2", turnoCaixa, "[" + item(arroz, "1", null, "10.00", "1.00") + "]", "[" + pagamento("DINHEIRO", "9.00", null) + "]")
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(v.get("id").asText()));
        assertThat(contagem("venda")).isEqualTo(1);
        assertThat(contagem("venda_item_promocao")).isEqualTo(1);
        // a mesma chave com outra expectativa de promoção é outro conteúdo
        vender(caixa, "e-2", turnoCaixa, "[" + item(arroz, "1", null, "10.00", "2.00") + "]", "[" + pagamento("DINHEIRO", "9.00", null) + "]")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("CHAVE_OPERACAO_REUTILIZADA"));
    }

    @Test
    void promocaoEncerradaDepoisDoQueOPdvMostrouGeraConflitoEmVezDeCobrarDiferente() throws Exception {
        UUID promo = promoSql(loja1, "Arroz 10%", "PERCENTUAL", "10.00", "1", 1, false, agora().minusHours(1), agora().plusHours(1), arroz);
        encerrar(gerente, promo, "Erro de preço").andExpect(status().isOk());
        // o PDV ainda mostrava o desconto de 1,00
        vender(caixa, "e-3", turnoCaixa, "[" + item(arroz, "1", null, "10.00", "1.00") + "]", "[" + pagamento("DINHEIRO", "9.00", null) + "]")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("PROMOCAO_ALTERADA"));
        assertThat(contagem("venda")).isZero();
    }

    // ---------- contingência (#30) ----------

    @Test
    void vendaDeContingenciaUsaAsPromocoesDoInstanteEmQueFoiConcluidaEConfereOQueOTerminalAplicou() throws Exception {
        mvc.perform(put("/api/v1/lojas/{l}/contingencia/politica", loja1).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"versao\":0,\"vendaAvulsa\":true,\"cartaoPix\":false,\"terminais\":[\"PDV-1\"]}")).andExpect(status().isOk());
        // vigente de há 1 h, encerrada há 2 minutos: valia quando o terminal fechou a venda sem rede
        promoSql(loja1, "Arroz 10%", "PERCENTUAL", "10.00", "1", 1, false, agora().minusHours(1), agora().plusHours(1), arroz);
        jdbc.update("update promocao set encerrada_em = now() - interval '2 minutes', encerrada_por = criada_por where loja_id = ?", loja1);
        OffsetDateTime quando = agora().minusMinutes(5);

        // online agora: sem promoção
        vender(caixa, "k-0", turnoCaixa, "[" + item(arroz, "1", null, null, "0.00") + "]", "[" + pagamento("DINHEIRO", "10.00", null) + "]")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.descontoPromocional").value(0));
        // contingência de 5 minutos atrás: a promoção valia; o terminal aplicou 1,00 e a API confere
        JsonNode v = corpo(venderContingencia(caixa, "k-1", turnoCaixa, "[" + item(arroz, "1", null, "10.00", "1.00") + "]",
                "[" + pagamento("DINHEIRO", "9.00", null) + "]", quando).andExpect(status().isCreated())
                .andExpect(jsonPath("$.origem").value("CONTINGENCIA")).andExpect(jsonPath("$.descontoPromocional").value(1.00)));
        assertThat(v.get("itens").get(0).get("promocoes")).hasSize(1);
        // terminal com lista antiga (sem a promoção): conflito, a venda não é gravada com outro preço
        venderContingencia(caixa, "k-2", turnoCaixa, "[" + item(arroz, "1", null, "10.00", "0.00") + "]",
                "[" + pagamento("DINHEIRO", "10.00", null) + "]", quando)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("PROMOCAO_ALTERADA"));
        assertThat(contagem("venda")).isEqualTo(2);
    }

    // ---------- apoio ----------

    OffsetDateTime agora() {
        return OffsetDateTime.now();
    }

    String item(UUID produto, String qtd, String desconto, String precoEsperado, String promocaoEsperada) {
        return "{\"produtoId\":\"" + produto + "\",\"quantidade\":" + qtd
                + (desconto == null ? "" : ",\"desconto\":" + desconto)
                + (precoEsperado == null ? "" : ",\"precoEsperado\":" + precoEsperado)
                + (promocaoEsperada == null ? "" : ",\"descontoPromocionalEsperado\":" + promocaoEsperada) + "}";
    }

    String pagamento(String meio, String valor, String referencia) {
        return "{\"meio\":\"" + meio + "\",\"valor\":" + valor
                + (referencia == null ? "" : ",\"referenciaExterna\":\"" + referencia + "\"") + "}";
    }

    ResultActions vender(String token, String chave, String turnoId, String itens, String pagamentos) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/vendas", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpoVenda(chave, turnoId, itens, pagamentos, null)));
    }

    ResultActions vender(String token, String chave, String turnoId, String itens, String pagamentos, String aprovacao) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/vendas", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(corpoVenda(chave, turnoId, itens, pagamentos, ",\"aprovacaoDesconto\":" + aprovacao)));
    }

    ResultActions venderContingencia(String token, String chave, String turnoId, String itens, String pagamentos,
                                     OffsetDateTime quando) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/vendas", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(corpoVenda(chave, turnoId, itens, pagamentos, ",\"contingencia\":{\"realizadaEm\":\"" + quando + "\"}")));
    }

    String corpoVenda(String chave, String turnoId, String itens, String pagamentos, String extra) {
        return "{\"chaveOperacao\":\"" + chave + "\",\"turnoId\":\"" + turnoId + "\",\"itens\":" + itens
                + ",\"pagamentos\":" + pagamentos + (extra == null ? "" : extra) + "}";
    }

    ResultActions devolver(String token, String vendaId, String chave, String itemId, String qtd, String valor) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"turnoId\":\"" + turnoGerente + "\",\"motivo\":\"Cliente desistiu\","
                + "\"itens\":[{\"vendaItemId\":\"" + itemId + "\",\"quantidade\":" + qtd + ",\"destino\":\"REVENDA\"}],"
                + "\"restituicoes\":[" + pagamento("DINHEIRO", valor, null) + "]}";
        return mvc.perform(post("/api/v1/lojas/{l}/vendas/{v}/devolucoes", loja1, vendaId).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    String corpoPromocao(String nome, String tipo, String valor, String qtdMin, int prioridade, boolean acumulavel,
                         OffsetDateTime inicio, OffsetDateTime fim, UUID... produtos) {
        List<String> ids = new ArrayList<>();
        for (UUID p : produtos) {
            ids.add("\"" + p + "\"");
        }
        return "{\"nome\":\"" + nome + "\",\"tipo\":\"" + tipo + "\",\"valor\":" + valor + ",\"quantidadeMinima\":" + qtdMin
                + ",\"prioridade\":" + prioridade + ",\"acumulavel\":" + acumulavel + ",\"inicio\":\"" + inicio + "\",\"fim\":\"" + fim
                + "\",\"produtoIds\":[" + String.join(",", ids) + "]}";
    }

    ResultActions criar(String token, String nome, String tipo, String valor, String qtdMin, int prioridade, boolean acumulavel,
                        OffsetDateTime inicio, OffsetDateTime fim, UUID... produtos) throws Exception {
        UUID loja = token.equals(gerenteLoja2) ? loja2 : loja1;
        return mvc.perform(post("/api/v1/lojas/{l}/promocoes", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(corpoPromocao(nome, tipo, valor, qtdMin, prioridade, acumulavel, inicio, fim, produtos)));
    }

    ResultActions encerrar(String token, UUID id, String motivo) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/promocoes/{id}/encerramento", loja1, id).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"motivo\":\"" + motivo + "\"}"));
    }

    /** Insere direto no banco para criar promoções em qualquer ponto da linha do tempo (a API não aceita retroativas). */
    UUID promoSql(UUID loja, String nome, String tipo, String valor, String qtdMin, int prioridade, boolean acumulavel,
                  OffsetDateTime inicio, OffsetDateTime fim, UUID... produtos) {
        UUID id = UUID.randomUUID();
        int ordem = jdbc.queryForObject("select count(*) from promocao where loja_id = ?", Integer.class, loja) + 1;
        jdbc.update("""
                insert into promocao (id, loja_id, nome, tipo, valor, quantidade_minima, prioridade, acumulavel, inicio, fim, criada_por, criada_em)
                values (?,?,?,?,?,?,?,?,?,?,?, now() - (? * interval '1 second'))
                """, id, loja, nome, tipo, new BigDecimal(valor), new BigDecimal(qtdMin), prioridade, acumulavel, inicio, fim,
                idDe(gerenteEmail), 1000 - ordem);
        for (UUID p : produtos) {
            jdbc.update("insert into promocao_produto (promocao_id, loja_id, produto_id) values (?,?,?)", id, loja, p);
        }
        return id;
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
            futuros.add(pool.submit(() -> {
                largada.await();
                return tarefa.executar(indice);
            }));
        }
        largada.countDown();
        List<Integer> codigos = new ArrayList<>();
        for (Future<Integer> f : futuros) {
            codigos.add(f.get());
        }
        pool.shutdown();
        return codigos;
    }

    UUID idDe(String email) {
        return jdbc.queryForObject("select id from usuario where email = ?", UUID.class, email);
    }

    String abrirTurno(String token, UUID loja, String terminal, String fundo) throws Exception {
        String corpo = "{\"chaveOperacao\":\"t-" + UUID.randomUUID() + "\",\"terminal\":\"" + terminal + "\",\"fundoInicial\":" + fundo + "}";
        return corpo(mvc.perform(post("/api/v1/lojas/{l}/caixa/turnos", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isCreated())).get("id").asText();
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
        jdbc.update("insert into produto_preco (id, loja_id, produto_id, preco) values (?,?,?,?)", UUID.randomUUID(), loja, id, new BigDecimal(preco));
        if (saldo != null) {
            jdbc.update("insert into estoque_saldo (produto_id, loja_id, quantidade) values (?,?,?)", id, loja, new BigDecimal(saldo));
        }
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
