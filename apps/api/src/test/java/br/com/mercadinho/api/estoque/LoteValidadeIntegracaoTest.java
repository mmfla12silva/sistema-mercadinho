package br.com.mercadinho.api.estoque;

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
import java.time.LocalDate;
import java.time.ZoneId;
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

/** EST-03: lote e validade, saída pelo primeiro vencimento, perdas e reposição. Dados sintéticos, PostgreSQL isolado. */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class LoteValidadeIntegracaoTest {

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
    String gerente;
    String estoquista;
    String caixa;
    String outraLoja;
    String turno;
    UUID arroz;   // UN, R$ 10,00
    UUID queijo;  // KG, R$ 40,00
    LocalDate hoje;

    @BeforeEach
    void cenario() throws Exception {
        hoje = LocalDate.now(FUSO);
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
        gerente = entrar(criarUsuario(loja1, PerfisPadrao.GERENTE), loja1);
        estoquista = entrar(criarUsuario(loja1, PerfisPadrao.ESTOQUISTA), loja1);
        caixa = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        outraLoja = entrar(criarUsuario(loja2, PerfisPadrao.GERENTE), loja2);
        arroz = novoProduto(loja1, "UN", "10.00");
        queijo = novoProduto(loja1, "KG", "40.00");
        turno = abrirTurno(caixa, loja1, "PDV-1");
    }

    // ---------- entrada: lotes rastreáveis ----------

    @Test
    void entradaCriaLotesRastreaveisEmOrdemDePrimeiroVencimento() throws Exception {
        receber("r-1", item(arroz, "10", "L-LONGO", hoje.plusDays(30)), item(arroz, "5", "L-CURTO", hoje.plusDays(5)),
                item(queijo, "2.5", null, null)).andExpect(status().isCreated());

        JsonNode lotes = corpo(mvc.perform(get("/api/v1/lojas/{l}/estoque/lotes", loja1).param("produtoId", arroz.toString())
                .header("Authorization", "Bearer " + estoquista)).andExpect(status().isOk()));
        assertThat(lotes).hasSize(2);
        assertThat(lotes.get(0).get("lote").asText()).isEqualTo("L-CURTO");
        assertThat(lotes.get(0).get("situacao").asText()).isEqualTo("A_VENCER");
        assertThat(lotes.get(0).get("diasParaVencer").asInt()).isEqualTo(5);
        assertThat(lotes.get(1).get("lote").asText()).isEqualTo("L-LONGO");
        assertThat(lotes.get(1).get("situacao").asText()).isEqualTo("VALIDO");
        // item sem lote nem validade não vira lote: continua só no saldo do produto
        assertThat(jdbc.queryForObject("select count(*) from estoque_lote where produto_id = ?", Integer.class, queijo)).isZero();
        assertThat(saldoEstoque(queijo)).isEqualByComparingTo("2.5");

        UUID curto = UUID.fromString(lotes.get(0).get("id").asText());
        JsonNode razao = corpo(mvc.perform(get("/api/v1/lojas/{l}/estoque/lotes/{id}/movimentos", loja1, curto)
                .header("Authorization", "Bearer " + estoquista)).andExpect(status().isOk()));
        assertThat(razao).hasSize(1);
        assertThat(razao.get(0).get("tipo").asText()).isEqualTo("ENTRADA_RECEBIMENTO");
        assertThat(razao.get(0).get("quantidade").decimalValue()).isEqualByComparingTo("5");
        conferirRazaoDosLotes();
    }

    @Test
    void produtoQueControlaValidadeNaoEhRecebidoSemAData() throws Exception {
        definirPoliticaProduto(gerente, arroz, "0", true).andExpect(status().isOk())
                .andExpect(jsonPath("$.controlaValidade").value(true));
        receber("sv-1", item(arroz, "3", "L-1", null)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("VALIDADE_OBRIGATORIA"));
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("0");
        receber("sv-1", item(arroz, "3", "L-1", hoje.plusDays(10))).andExpect(status().isCreated());
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("3");
        // operador de caixa não define a política; produto de outra loja não é encontrado
        definirPoliticaProduto(caixa, arroz, "5", false).andExpect(status().isForbidden());
        definirPoliticaProduto(outraLoja, arroz, "5", false).andExpect(status().isNotFound());
        definirPoliticaProduto(gerente, arroz, "1.5", false).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("ESTOQUE_MINIMO_INVALIDO"));
    }

    // ---------- saída pelo primeiro vencimento, venda e devolução ----------

    @Test
    void vendaSaiPeloPrimeiroVencimentoEDevolucaoVoltaAosLotesDeOrigem() throws Exception {
        receber("r-2", item(arroz, "10", "L-LONGO", hoje.plusDays(30)), item(arroz, "5", "L-CURTO", hoje.plusDays(5)))
                .andExpect(status().isCreated());
        UUID curto = lote("L-CURTO");
        UUID longo = lote("L-LONGO");

        JsonNode plano = corpo(mvc.perform(get("/api/v1/lojas/{l}/estoque/produtos/{p}/saida-sugerida", loja1, arroz)
                .param("quantidade", "7").header("Authorization", "Bearer " + caixa)).andExpect(status().isOk()));
        assertThat(plano.get("completa").asBoolean()).isTrue();
        assertThat(plano.get("retiradas").get(0).get("lote").asText()).isEqualTo("L-CURTO");
        assertThat(plano.get("retiradas").get(0).get("quantidade").decimalValue()).isEqualByComparingTo("5");
        assertThat(plano.get("retiradas").get(1).get("quantidade").decimalValue()).isEqualByComparingTo("2");

        JsonNode venda = corpo(vender("v-1", "[" + itemVenda(arroz, "7") + "]", "70.00").andExpect(status().isCreated()));
        assertThat(saldoDoLote(curto)).isEqualByComparingTo("0");
        assertThat(saldoDoLote(longo)).isEqualByComparingTo("8");
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("8");
        assertThat(jdbc.queryForObject("select sum(ml.quantidade) from estoque_movimento_lote ml join estoque_movimento m "
                + "on m.id = ml.movimento_id where m.tipo = 'VENDA' and m.produto_id = ?", BigDecimal.class, arroz))
                .isEqualByComparingTo("-7");

        // devolve 6 dos 7: volta ao lote de menor validade o que ele cedeu, depois ao seguinte
        String vendaId = venda.get("id").asText();
        String itemId = venda.get("itens").get(0).get("id").asText();
        devolver(vendaId, "d-1", itemId, "6", "60.00").andExpect(status().isCreated());
        assertThat(saldoDoLote(curto)).isEqualByComparingTo("5");
        assertThat(saldoDoLote(longo)).isEqualByComparingTo("9");
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("14");
        devolver(vendaId, "d-2", itemId, "1", "10.00").andExpect(status().isCreated());
        assertThat(saldoDoLote(curto)).isEqualByComparingTo("5");
        assertThat(saldoDoLote(longo)).isEqualByComparingTo("10");
        conferirRazaoDosLotes();
    }

    @Test
    void itemVencidoEBloqueadoNaVendaConformePoliticaDaLoja() throws Exception {
        receber("r-3", item(arroz, "4", "L-VELHO", hoje.minusDays(3))).andExpect(status().isCreated());
        UUID velho = lote("L-VELHO");

        // política padrão: bloqueia; nada muda
        vender("b-1", "[" + itemVenda(arroz, "1") + "]", "10.00").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("ITEM_VENCIDO"));
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("4");
        assertThat(saldoDoLote(velho)).isEqualByComparingTo("4");
        assertThat(jdbc.queryForObject("select count(*) from venda where loja_id = ?", Integer.class, loja1)).isZero();

        // com lote válido, a venda usa só o lote bom
        receber("r-4", item(arroz, "10", "L-NOVO", hoje.plusDays(20))).andExpect(status().isCreated());
        vender("b-2", "[" + itemVenda(arroz, "3") + "]", "30.00").andExpect(status().isCreated());
        assertThat(saldoDoLote(velho)).isEqualByComparingTo("4");
        assertThat(saldoDoLote(lote("L-NOVO"))).isEqualByComparingTo("7");
        // pedir mais do que o lote válido comporta continua bloqueado (não completa com o vencido)
        vender("b-3", "[" + itemVenda(arroz, "9") + "]", "90.00").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("ITEM_VENCIDO"));
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("11");

        // só quem configura a loja altera a política; desligado, o lote vencido sai primeiro
        definirPoliticaValidade(caixa, false, 7).andExpect(status().isForbidden());
        definirPoliticaValidade(gerente, false, 7).andExpect(status().isOk())
                .andExpect(jsonPath("$.bloquearVencido").value(false));
        vender("b-4", "[" + itemVenda(arroz, "5") + "]", "50.00").andExpect(status().isCreated());
        assertThat(saldoDoLote(velho)).isEqualByComparingTo("0");
        assertThat(saldoDoLote(lote("L-NOVO"))).isEqualByComparingTo("6");
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'POLITICA_VALIDADE_ALTERADA'",
                Integer.class, loja1)).isEqualTo(1);
        conferirRazaoDosLotes();
    }

    @Test
    void estoqueSemLoteCompletaAVendaEProdutoSemLoteSegueComoAntes() throws Exception {
        // 3 do saldo sem lote (carga anterior) + 4 em lote vencido: a venda de 3 sai do estoque sem lote
        jdbc.update("insert into estoque_saldo (produto_id, loja_id, quantidade) values (?,?,3)", arroz, loja1);
        receber("r-5", item(arroz, "4", "L-VELHO", hoje.minusDays(1))).andExpect(status().isCreated());
        vender("s-1", "[" + itemVenda(arroz, "3") + "]", "30.00").andExpect(status().isCreated());
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("4");
        assertThat(saldoDoLote(lote("L-VELHO"))).isEqualByComparingTo("4");
        vender("s-2", "[" + itemVenda(arroz, "1") + "]", "10.00").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("ITEM_VENCIDO"));
        // queijo nunca teve lote: venda normal, sem razão por lote
        receber("r-6", item(queijo, "2", null, null)).andExpect(status().isCreated());
        vender("s-3", "[" + itemVenda(queijo, "1") + "]", "40.00").andExpect(status().isCreated());
        assertThat(saldoEstoque(queijo)).isEqualByComparingTo("1");
    }

    // ---------- perdas ----------

    @Test
    void perdaDeLoteVencidoBaixaSaldoLoteERazaoComReenvioSeguro() throws Exception {
        receber("r-7", item(arroz, "4", "L-VELHO", hoje.minusDays(2)), item(arroz, "6", "L-OK", hoje.plusDays(40)))
                .andExpect(status().isCreated());
        UUID velho = lote("L-VELHO");

        JsonNode p = corpo(perda(estoquista, "p-1", arroz, velho, "4", "VENCIMENTO", null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.motivo").value("VENCIMENTO")));
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("6");
        assertThat(saldoDoLote(velho)).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("select quantidade from estoque_movimento where id = ?::uuid", BigDecimal.class,
                p.get("movimentoId").asText())).isEqualByComparingTo("-4");
        assertThat(jdbc.queryForObject("select tipo from estoque_movimento where id = ?::uuid", String.class,
                p.get("movimentoId").asText())).isEqualTo("PERDA");
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'PERDA_REGISTRADA'",
                Integer.class, loja1)).isEqualTo(1);

        // reenvio: 200 com a original, sem nova baixa; mesma chave com outro conteúdo é conflito
        JsonNode repetida = corpo(perda(estoquista, "p-1", arroz, velho, "4", "VENCIMENTO", null).andExpect(status().isOk()));
        assertThat(repetida.get("id").asText()).isEqualTo(p.get("id").asText());
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("6");
        perda(estoquista, "p-1", arroz, velho, "3", "VENCIMENTO", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CHAVE_OPERACAO_REUTILIZADA"));

        mvc.perform(get("/api/v1/lojas/{l}/estoque/perdas", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        conferirRazaoDosLotes();
    }

    @Test
    void perdaRecusaExcessoMotivoInvalidoELoteNaoVencido() throws Exception {
        receber("r-8", item(arroz, "5", "L-OK", hoje.plusDays(40))).andExpect(status().isCreated());
        UUID ok = lote("L-OK");
        perda(estoquista, "x-1", arroz, null, "6", "AVARIA", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("SALDO_INSUFICIENTE"));
        perda(estoquista, "x-2", arroz, ok, "2", "VENCIMENTO", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("LOTE_NAO_VENCIDO"));
        perda(estoquista, "x-3", arroz, null, "1", "OUTRO", null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("OBSERVACAO_OBRIGATORIA"));
        perda(estoquista, "x-4", arroz, null, "1", "ROUBO", null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("MOTIVO_INVALIDO"));
        perda(estoquista, "x-5", arroz, null, "0.5", "AVARIA", null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("QUANTIDADE_INVALIDA"));
        perda(estoquista, "x-6", arroz, UUID.randomUUID(), "1", "AVARIA", null).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.codigo").value("LOTE_NAO_ENCONTRADO"));
        perda(caixa, "x-7", arroz, null, "1", "AVARIA", null).andExpect(status().isForbidden());
        perda(outraLoja, "x-8", arroz, null, "1", "AVARIA", null).andExpect(status().isForbidden());
        // sem lote informado, a perda sai pelo primeiro vencimento
        perda(estoquista, "x-9", arroz, null, "2", "AVARIA", null).andExpect(status().isCreated());
        assertThat(saldoDoLote(ok)).isEqualByComparingTo("3");
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("3");
        assertThat(jdbc.queryForObject("select count(*) from estoque_perda where loja_id = ?", Integer.class, loja1)).isEqualTo(1);
    }

    @Test
    void perdasSimultaneasNuncaPassamDoSaldoDoLote() throws Exception {
        receber("r-9", item(arroz, "5", "L-OK", hoje.plusDays(40))).andExpect(status().isCreated());
        UUID ok = lote("L-OK");
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Integer>> futuros = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                int n = i;
                futuros.add(pool.submit(() -> perda(estoquista, "conc-" + n, arroz, ok, "1", "AVARIA", null)
                        .andReturn().getResponse().getStatus()));
            }
            int criadas = 0;
            int recusadas = 0;
            for (Future<Integer> f : futuros) {
                int s = f.get();
                if (s == 201) {
                    criadas++;
                } else if (s == 409) {
                    recusadas++;
                }
            }
            assertThat(criadas).isEqualTo(5);
            assertThat(recusadas).isEqualTo(3);
        } finally {
            pool.shutdown();
        }
        assertThat(saldoDoLote(ok)).isEqualByComparingTo("0");
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("0");
        conferirRazaoDosLotes();
    }

    @Test
    void ajusteNegativoAprovadoTambemSaiPeloPrimeiroVencimento() throws Exception {
        receber("r-10", item(arroz, "10", "L-LONGO", hoje.plusDays(30)), item(arroz, "3", "L-CURTO", hoje.plusDays(4)))
                .andExpect(status().isCreated());
        JsonNode ajuste = corpo(mvc.perform(post("/api/v1/lojas/{l}/estoque/ajustes", loja1)
                        .header("Authorization", "Bearer " + estoquista).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"chaveOperacao\":\"aj-1\",\"tipo\":\"PERDA\",\"produtoId\":\"" + arroz
                                + "\",\"quantidade\":5,\"motivo\":\"Quebra na gôndola\"}")).andExpect(status().isCreated()));
        mvc.perform(post("/api/v1/lojas/{l}/estoque/ajustes/{id}/aprovar", loja1, ajuste.get("id").asText())
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk());
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("8");
        assertThat(saldoDoLote(lote("L-CURTO"))).isEqualByComparingTo("0");
        assertThat(saldoDoLote(lote("L-LONGO"))).isEqualByComparingTo("8");
        conferirRazaoDosLotes();
    }

    // ---------- alertas, reposição e simulação ----------

    @Test
    void alertasMostramVencidosAVencerEAbaixoDoMinimoComSugestao() throws Exception {
        receber("r-11", item(arroz, "4", "L-VELHO", hoje.minusDays(2)), item(arroz, "6", "L-BREVE", hoje.plusDays(3)),
                item(arroz, "20", "L-LONGE", hoje.plusDays(90))).andExpect(status().isCreated());
        receber("r-12", item(queijo, "1", null, null)).andExpect(status().isCreated());
        definirPoliticaProduto(gerente, queijo, "5", false).andExpect(status().isOk());
        // pedido aprovado com 2 kg a caminho reduz a compra sugerida (sem mexer no saldo)
        pedidoAprovado(queijo, "2");

        JsonNode a = corpo(mvc.perform(get("/api/v1/lojas/{l}/estoque/alertas", loja1)
                .header("Authorization", "Bearer " + estoquista)).andExpect(status().isOk()));
        assertThat(a.get("diasAlerta").asInt()).isEqualTo(7);
        assertThat(a.get("vencidos")).hasSize(1);
        assertThat(a.get("vencidos").get(0).get("lote").asText()).isEqualTo("L-VELHO");
        assertThat(a.get("vencidos").get(0).get("situacao").asText()).isEqualTo("VENCIDO");
        assertThat(a.get("aVencer")).hasSize(1);
        assertThat(a.get("aVencer").get(0).get("lote").asText()).isEqualTo("L-BREVE");
        assertThat(a.get("abaixoDoMinimo")).hasSize(1);
        JsonNode q = a.get("abaixoDoMinimo").get(0);
        assertThat(q.get("produtoId").asText()).isEqualTo(queijo.toString());
        assertThat(q.get("falta").decimalValue()).isEqualByComparingTo("4");
        assertThat(q.get("aReceber").decimalValue()).isEqualByComparingTo("2");
        assertThat(q.get("sugestaoCompra").decimalValue()).isEqualByComparingTo("2");

        // alerta de 100 dias inclui o lote distante; o operador de caixa não consulta alertas
        JsonNode larga = corpo(mvc.perform(get("/api/v1/lojas/{l}/estoque/alertas", loja1).param("dias", "100")
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        assertThat(larga.get("aVencer")).hasSize(2);
        mvc.perform(get("/api/v1/lojas/{l}/estoque/alertas", loja1).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/estoque/alertas", loja1).param("dias", "999")
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isBadRequest());
        // produto abaixo do mínimo some do alerta quando o saldo volta ao mínimo
        receber("r-13", item(queijo, "4", null, null)).andExpect(status().isCreated());
        assertThat(corpo(mvc.perform(get("/api/v1/lojas/{l}/estoque/alertas", loja1)
                .header("Authorization", "Bearer " + gerente))).get("abaixoDoMinimo")).isEmpty();
    }

    @Test
    void simulacaoIdentificaVencimentosEFaltaSemGravarNada() throws Exception {
        receber("r-14", item(arroz, "40", "L-CURTO", hoje.plusDays(5)), item(arroz, "10", "L-MEIO", hoje.plusDays(20)))
                .andExpect(status().isCreated());
        // 30 vendidos agora: ritmo de 1 por dia na janela de 30 dias; sobram 10 no lote curto e 10 no meio
        vender("sim-1", "[" + itemVenda(arroz, "30") + "]", "300.00").andExpect(status().isCreated());
        int movimentosAntes = contagem("estoque_movimento");
        int lotesAntes = contagem("estoque_lote");

        JsonNode s = corpo(mvc.perform(get("/api/v1/lojas/{l}/estoque/simulacao", loja1)
                .param("horizonteDias", "30").param("janelaConsumoDias", "30")
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        assertThat(s.get("bloqueiaVencido").asBoolean()).isTrue();
        assertThat(s.get("resumo").get("produtosComVencimento").asInt()).isEqualTo(1);
        assertThat(s.get("resumo").get("produtosComFalta").asInt()).isEqualTo(1);
        JsonNode p = s.get("produtos").get(0);
        assertThat(p.get("produtoId").asText()).isEqualTo(arroz.toString());
        assertThat(p.get("consumoDiario").decimalValue()).isEqualByComparingTo("1");
        assertThat(p.get("saldo").decimalValue()).isEqualByComparingTo("20");
        assertThat(p.get("saldoProjetado").decimalValue()).isEqualByComparingTo("-10");
        assertThat(p.get("faltaPrevista").asBoolean()).isTrue();
        assertThat(p.get("dataPrevistaDeFalta").asText()).isEqualTo(hoje.plusDays(20).toString());
        assertThat(p.get("sugestaoCompra").decimalValue()).isEqualByComparingTo("10");
        // lote curto vence em 5 dias: no ritmo de 1 por dia vendem-se 5 dos 10; 5 viram perda prevista
        assertThat(p.get("lotesEmRisco")).hasSize(1);
        JsonNode risco = p.get("lotesEmRisco").get(0);
        assertThat(risco.get("lote").asText()).isEqualTo("L-CURTO");
        assertThat(risco.get("vendaPrevista").decimalValue()).isEqualByComparingTo("5");
        assertThat(risco.get("quantidadeEmRisco").decimalValue()).isEqualByComparingTo("5");
        assertThat(p.get("quantidadeEmRisco").decimalValue()).isEqualByComparingTo("5");

        // a simulação é só consulta
        assertThat(contagem("estoque_movimento")).isEqualTo(movimentosAntes);
        assertThat(contagem("estoque_lote")).isEqualTo(lotesAntes);
        mvc.perform(get("/api/v1/lojas/{l}/estoque/simulacao", loja1).param("horizonteDias", "0")
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/lojas/{l}/estoque/simulacao", loja1).header("Authorization", "Bearer " + outraLoja))
                .andExpect(status().isForbidden());
    }

    @Test
    void lotesERazaoSaoDaLojaESaoImutaveis() throws Exception {
        receber("r-15", item(arroz, "4", "L-1", hoje.plusDays(9))).andExpect(status().isCreated());
        UUID id = lote("L-1");
        mvc.perform(get("/api/v1/lojas/{l}/estoque/lotes/{id}", loja1, id).header("Authorization", "Bearer " + outraLoja))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/estoque/lotes/{id}", loja2, id).header("Authorization", "Bearer " + outraLoja))
                .andExpect(status().isNotFound());
        perda(estoquista, "i-1", arroz, id, "1", "AVARIA", null).andExpect(status().isCreated());
        assertThatThrownBy(() -> jdbc.update("update estoque_movimento_lote set quantidade = 9")).hasMessageContaining("imutável");
        assertThatThrownBy(() -> jdbc.update("delete from estoque_movimento_lote")).hasMessageContaining("imutável");
        assertThatThrownBy(() -> jdbc.update("update estoque_perda set quantidade = 9")).hasMessageContaining("imutável");
        assertThatThrownBy(() -> jdbc.update("update estoque_lote set quantidade = -1")).hasMessageContaining("quantidade");
    }

    // ---------- apoio ----------

    /** Invariante: o saldo de cada lote é a soma do seu razão, e nunca fica negativo nem passa do que entrou. */
    void conferirRazaoDosLotes() {
        List<String> divergentes = jdbc.queryForList("""
                select l.id::text from estoque_lote l
                where l.quantidade <> coalesce((select sum(quantidade) from estoque_movimento_lote where lote_id = l.id), 0)
                   or l.quantidade < 0 or l.quantidade > l.quantidade_inicial
                """, String.class);
        assertThat(divergentes).isEmpty();
    }

    String item(UUID produto, String qtd, String lote, LocalDate validade) {
        return "{\"produtoId\":\"" + produto + "\",\"quantidade\":" + qtd + ",\"custoUnitario\":4.5"
                + (lote == null ? "" : ",\"lote\":\"" + lote + "\"")
                + (validade == null ? "" : ",\"validade\":\"" + validade + "\"") + "}";
    }

    ResultActions receber(String chave, String... itens) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"documentoRef\":\"NF 1\",\"itens\":[" + String.join(",", itens) + "]}";
        return mvc.perform(post("/api/v1/lojas/{l}/estoque/recebimentos", loja1).header("Authorization", "Bearer " + estoquista)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    ResultActions perda(String token, String chave, UUID produto, UUID lote, String qtd, String motivo, String obs) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"produtoId\":\"" + produto + "\""
                + (lote == null ? "" : ",\"loteId\":\"" + lote + "\"") + ",\"quantidade\":" + qtd + ",\"motivo\":\"" + motivo + "\""
                + (obs == null ? "" : ",\"observacao\":\"" + obs + "\"") + "}";
        return mvc.perform(post("/api/v1/lojas/{l}/estoque/perdas", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    ResultActions definirPoliticaProduto(String token, UUID produto, String minimo, boolean controla) throws Exception {
        UUID loja = token.equals(outraLoja) ? loja2 : loja1;
        return mvc.perform(put("/api/v1/lojas/{l}/estoque/produtos/{p}/politica", loja, produto)
                .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"estoqueMinimo\":" + minimo + ",\"controlaValidade\":" + controla + "}"));
    }

    ResultActions definirPoliticaValidade(String token, boolean bloquear, int dias) throws Exception {
        return mvc.perform(put("/api/v1/lojas/{l}/estoque/politica-validade", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"bloquearVencido\":" + bloquear + ",\"diasAlerta\":" + dias + "}"));
    }

    String itemVenda(UUID produto, String qtd) {
        return "{\"produtoId\":\"" + produto + "\",\"quantidade\":" + qtd + "}";
    }

    ResultActions vender(String chave, String itens, String dinheiro) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"turnoId\":\"" + turno + "\",\"itens\":" + itens
                + ",\"pagamentos\":[{\"meio\":\"DINHEIRO\",\"valor\":" + dinheiro + "}]}";
        return mvc.perform(post("/api/v1/lojas/{l}/vendas", loja1).header("Authorization", "Bearer " + caixa)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    ResultActions devolver(String vendaId, String chave, String vendaItemId, String qtd, String valor) throws Exception {
        String turnoGerente = abrirTurnoUnico();
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"turnoId\":\"" + turnoGerente + "\",\"motivo\":\"Cliente desistiu\""
                + ",\"itens\":[{\"vendaItemId\":\"" + vendaItemId + "\",\"quantidade\":" + qtd + ",\"destino\":\"REVENDA\"}]"
                + ",\"restituicoes\":[{\"meio\":\"DINHEIRO\",\"valor\":" + valor + "}]}";
        return mvc.perform(post("/api/v1/lojas/{l}/vendas/{v}/devolucoes", loja1, vendaId)
                .header("Authorization", "Bearer " + gerente).contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    String turnoGerente;

    String abrirTurnoUnico() throws Exception {
        if (turnoGerente == null) {
            turnoGerente = abrirTurno(gerente, loja1, "PDV-G");
        }
        return turnoGerente;
    }

    /** Pedido de compra aprovado com a quantidade a receber, direto no banco (o fluxo de compras tem testes próprios). */
    void pedidoAprovado(UUID produto, String qtd) {
        UUID pedido = UUID.randomUUID();
        UUID fornecedor = UUID.randomUUID();
        UUID usuario = jdbc.queryForObject("select u.id from usuario u join vinculo_loja v on v.usuario_id = u.id "
                + "where v.loja_id = ? limit 1", UUID.class, loja1);
        jdbc.update("insert into fornecedor (id, loja_id, nome) values (?,?,?)", fornecedor, loja1, "Fornecedor " + fornecedor);
        jdbc.update("insert into pedido_compra (id, loja_id, numero, fornecedor_id, status, criado_por, aprovado_por, aprovado_em) "
                + "values (?,?,1,?,'APROVADO',?,?,now())", pedido, loja1, fornecedor, usuario, usuario);
        jdbc.update("insert into pedido_compra_item (id, loja_id, pedido_id, produto_id, unidade, quantidade, custo_unitario) "
                + "values (?,?,?,?,'KG',?,10)", UUID.randomUUID(), loja1, pedido, produto, new BigDecimal(qtd));
    }

    UUID lote(String nome) {
        return jdbc.queryForObject("select id from estoque_lote where loja_id = ? and lote = ?", UUID.class, loja1, nome);
    }

    BigDecimal saldoDoLote(UUID lote) {
        return jdbc.queryForObject("select quantidade from estoque_lote where id = ?", BigDecimal.class, lote);
    }

    BigDecimal saldoEstoque(UUID produto) {
        return jdbc.queryForObject("select coalesce((select quantidade from estoque_saldo where produto_id = ?), 0)", BigDecimal.class, produto);
    }

    int contagem(String tabela) {
        return jdbc.queryForObject("select count(*) from " + tabela + " where loja_id = ?", Integer.class, loja1);
    }

    UUID novoProduto(UUID loja, String unidade, String preco) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into produto (id, loja_id, sku, descricao, unidade, preco_atual) values (?,?,?,?,?,?)",
                id, loja, "SKU-" + id, "Produto " + id, unidade, new BigDecimal(preco));
        return id;
    }

    String abrirTurno(String token, UUID loja, String terminal) throws Exception {
        String corpo = "{\"chaveOperacao\":\"t-" + UUID.randomUUID() + "\",\"terminal\":\"" + terminal + "\",\"fundoInicial\":100}";
        return corpo(mvc.perform(post("/api/v1/lojas/{l}/caixa/turnos", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isCreated())).get("id").asText();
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
