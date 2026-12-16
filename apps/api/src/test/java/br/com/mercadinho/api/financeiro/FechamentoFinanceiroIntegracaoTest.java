package br.com.mercadinho.api.financeiro;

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

/** FIN-04. Dados sintéticos; PostgreSQL isolado com as migrações Flyway reais. */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class FechamentoFinanceiroIntegracaoTest {

    static final String SENHA = "senha-de-teste-123";
    static final List<String> TABELAS_COM_DATA = List.of("venda", "venda_devolucao", "caixa_movimento", "turno_caixa",
            "estoque_movimento", "recebimento", "conta_receber", "conta_receber_baixa", "conta_pagar", "conta_pagar_baixa");

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired PerfisPadrao perfisPadrao;
    @Autowired ObjectMapper json;
    @Autowired ApuracaoFinanceiraService apuracoes;

    UUID loja1;
    UUID loja2;
    String admin;
    String gerente;
    String gerente2;
    String caixa;
    UUID produto;
    UUID fornecedor;
    String turnoCaixa;
    String turnoGerente;
    LocalDate hoje;

    @BeforeEach
    void cenario() throws Exception {
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
        admin = entrar(criarUsuario(loja1, PerfisPadrao.ADMINISTRADOR), loja1);
        gerente = entrar(criarUsuario(loja1, PerfisPadrao.GERENTE), loja1);
        gerente2 = entrar(criarUsuario(loja2, PerfisPadrao.GERENTE), loja2);
        caixa = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        produto = novoProduto(loja1);
        fornecedor = novoFornecedor();
        turnoCaixa = abrirTurno(caixa, "PDV-1", "100.00");
        turnoGerente = abrirTurno(gerente, "PDV-G", "50.00");
        hoje = apuracoes.hoje();
    }

    // ---------- critério: período completo reconcilia com caixa e títulos; margem usa custo histórico ----------

    @Test
    void periodoComComprasVendasDevolucoesTaxasEDespesasReconciliaEUsaCustoHistorico() throws Exception {
        definirCriterio(gerente, "CUSTO_MEDIO").andExpect(status().isOk());
        classificar(gerente, "Aluguel", "OPERACIONAL").andExpect(status().isOk());

        // compra: 10 un a R$ 4,00; vende 5; nova compra de 10 un a R$ 6,00; vende 5 no cartão; devolve 1 da primeira venda
        JsonNode pedido = pedidoAprovado();
        JsonNode obrigacao = corpo(financeiro(gerente, "/contas-pagar/compras", "{\"pedidoId\":\"" + pedido.get("id").asText()
                + "\",\"chaveOperacao\":\"obr-1\",\"parcelas\":[" + parcelaPagar(hoje.plusDays(10), "50.00") + ","
                + parcelaPagar(hoje.plusDays(20), "50.00") + "]}").andExpect(status().isCreated()));
        receberEstoque("r1", "10", "4.00");
        JsonNode venda1 = vender("v1", "5", "{\"meio\":\"DINHEIRO\",\"valor\":50.00}");
        receberEstoque("r2", "10", "6.00");
        JsonNode venda2 = vender("v2", "5", "{\"meio\":\"CARTAO_CREDITO\",\"valor\":50.00,\"referenciaExterna\":\"NSU-1\"}");
        String itemVenda1 = venda1.get("itens").get(0).get("id").asText();
        mvc.perform(post("/api/v1/lojas/{l}/vendas/{v}/devolucoes", loja1, venda1.get("id").asText())
                        .header("Authorization", "Bearer " + gerente).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"chaveOperacao\":\"dev-1\",\"turnoId\":\"" + turnoGerente + "\",\"motivo\":\"Cliente desistiu\","
                                + "\"itens\":[{\"vendaItemId\":\"" + itemVenda1 + "\",\"quantidade\":1,\"destino\":\"REVENDA\"}],"
                                + "\"restituicoes\":[{\"meio\":\"DINHEIRO\",\"valor\":10.00}]}"))
                .andExpect(status().isCreated());

        // título do cartão com taxa de R$ 2,00, recebido por transferência (líquido R$ 48,00)
        String pagamento = venda2.get("pagamentos").get(0).get("id").asText();
        JsonNode titulo = corpo(financeiro(gerente, "/contas-receber/pagamentos", "{\"pagamentoId\":\"" + pagamento
                + "\",\"chaveOperacao\":\"tit-1\",\"intermediario\":\"Adquirente X\",\"liquidado\":false,\"parcelas\":["
                + "{\"vencimento\":\"" + hoje.plusDays(30) + "\",\"valorBruto\":50.00,\"taxa\":2.00}]}")
                .andExpect(status().isCreated()));
        mvc.perform(post("/api/v1/lojas/{l}/financeiro/contas-receber/{c}/parcelas/{p}/baixas", loja1, titulo.get("id").asText(),
                        titulo.get("parcelas").get(0).get("id").asText()).header("Authorization", "Bearer " + gerente)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"chaveOperacao\":\"rec-1\",\"valor\":48.00,\"meio\":\"TRANSFERENCIA\"}"))
                .andExpect(status().isCreated());

        // despesa de R$ 30,00 e pagamento de R$ 20,00 da compra
        financeiro(gerente, "/contas-pagar/despesas", "{\"chaveOperacao\":\"desp-1\",\"descricao\":\"Aluguel da loja\","
                + "\"categoria\":\"Aluguel\",\"parcelas\":[" + parcelaPagar(hoje.plusDays(5), "30.00") + "]}")
                .andExpect(status().isCreated());
        String parcelaCompra = obrigacao.get("parcelas").get(0).get("id").asText();
        pagar(gerente, obrigacao, parcelaCompra, "pg-1", "20.00", null).andExpect(status().isCreated());

        // perda de 1 un (QUEBRA) no custo médio vigente (após a devolução, que volta pelo custo da venda original)
        mvc.perform(post("/api/v1/lojas/{l}/estoque/perdas", loja1).header("Authorization", "Bearer " + gerente)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"chaveOperacao\":\"perda-1\",\"produtoId\":\"" + produto + "\",\"quantidade\":1,\"motivo\":\"QUEBRA\"}"))
                .andExpect(status().isCreated());

        fecharTurno(caixa, turnoCaixa, "150.00");
        fecharTurno(gerente, turnoGerente, "40.00");
        recuar(7);
        LocalDate de = hoje.minusDays(10);
        LocalDate ate = hoje.minusDays(5);

        JsonNode ap = apuracao(gerente, de, ate);
        JsonNode c = ap.get("competencia");
        // média móvel: 5 un a 4,00 + 10 un a 6,00 = 5,333333; a devolução volta a 4,00 e a média cai a 5,212121
        assertThat(c.get("vendas").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(c.get("devolucoes").decimalValue()).isEqualByComparingTo("10.00");
        assertThat(c.get("receitaLiquida").decimalValue()).isEqualByComparingTo("90.00");
        assertThat(c.get("custoMercadoria").decimalValue()).isEqualByComparingTo("42.67"); // 20,00 + 26,67 - 4,00
        assertThat(c.get("lucroBruto").decimalValue()).isEqualByComparingTo("47.33");
        assertThat(c.get("margemBrutaPercentual").decimalValue()).isEqualByComparingTo("52.59");
        assertThat(c.get("taxas").decimalValue()).isEqualByComparingTo("2.00");
        assertThat(c.get("totalPerdas").decimalValue()).isEqualByComparingTo("5.21");
        assertThat(c.get("perdas").get(0).get("chave").asText()).isEqualTo("PERDA_QUEBRA");
        assertThat(c.get("totalDespesas").decimalValue()).isEqualByComparingTo("30.00");
        assertThat(c.get("despesas").get(0).get("chave").asText()).isEqualTo("OPERACIONAL");
        assertThat(c.get("contribuicao").decimalValue()).isEqualByComparingTo("40.12");
        assertThat(c.get("resultado").decimalValue()).isEqualByComparingTo("10.12");

        // caixa separado da competência: o cartão só entra quando recebido, líquido da taxa
        JsonNode cx = ap.get("caixa");
        assertThat(cx.get("vendasDinheiro").decimalValue()).isEqualByComparingTo("50.00");
        assertThat(cx.get("devolucoesDinheiro").decimalValue()).isEqualByComparingTo("10.00");
        assertThat(cx.get("recebimentos").decimalValue()).isEqualByComparingTo("48.00");
        assertThat(cx.get("pagamentos").decimalValue()).isEqualByComparingTo("20.00");
        assertThat(cx.get("saldoMovimento").decimalValue()).isEqualByComparingTo("68.00");

        // tudo reconcilia com caixa e títulos
        assertThat(ap.get("conferencias")).hasSize(11);
        ap.get("conferencias").forEach(x -> assertThat(x.get("diferenca").decimalValue())
                .as(x.get("codigo").asText()).isEqualByComparingTo("0.00"));
        assertThat(ap.get("pendencias")).isEmpty();
        assertThat(ap.get("semDivergencias").asBoolean()).isTrue();
        assertThat(ap.get("aptoParaFechar").asBoolean()).isTrue();
        assertThat(ap.get("produtos").get(0).get("lucro").decimalValue()).isEqualByComparingTo("47.33");

        // fechamento exige justificativa e permissão
        fechar(gerente, de, ate, "fch-1", "curta", false).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("JUSTIFICATIVA_OBRIGATORIA"));
        fechar(caixa, de, ate, "fch-x", "Conferido com a loja", false).andExpect(status().isForbidden());
        JsonNode fechamento = corpo(fechar(gerente, de, ate, "fch-1", "Período conferido com o responsável", false)
                .andExpect(status().isCreated()));
        assertThat(fechamento.get("status").asText()).isEqualTo("FECHADO");
        assertThat(fechamento.get("numero").asInt()).isEqualTo(1);
        assertThat(fechamento.get("resultado").decimalValue()).isEqualByComparingTo("10.12");
        assertThat(fechamento.get("criterioCusto").asText()).isEqualTo("CUSTO_MEDIO");
        assertThat(fechamento.get("apuracao").get("competencia").get("custoMercadoria").decimalValue()).isEqualByComparingTo("42.67");
        // reenvio com a mesma chave devolve o original; outra chave para o período fechado é recusada
        assertThat(corpo(fechar(gerente, de, ate, "fch-1", "Período conferido com o responsável", false).andExpect(status().isOk()))
                .get("id").asText()).isEqualTo(fechamento.get("id").asText());
        fechar(gerente, de, ate, "fch-1", "Outra justificativa qualquer", false).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CHAVE_OPERACAO_REUTILIZADA"));
        fechar(gerente, de.plusDays(1), ate.minusDays(1), "fch-2", "Período já coberto pelo anterior", false)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("PERIODO_JA_FECHADO"));
        assertThat(contagem("fechamento_financeiro")).isEqualTo(1);

        // lançamentos diretos com data no período fechado são recusados; o dia de hoje segue aberto
        pagar(gerente, obrigacao, parcelaCompra, "pg-2", "10.00", hoje.minusDays(6)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("PERIODO_FECHADO"));
        financeiro(gerente, "/contas-pagar/despesas", "{\"chaveOperacao\":\"desp-2\",\"descricao\":\"Luz do mês\",\"categoria\":\"Aluguel\","
                + "\"competencia\":\"" + hoje.minusDays(6) + "\",\"parcelas\":[" + parcelaPagar(hoje, "10.00") + "]}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("PERIODO_FECHADO"));
        pagar(gerente, obrigacao, parcelaCompra, "pg-3", "10.00", null).andExpect(status().isCreated());
        // reenvio de um lançamento que já existia continua devolvendo o original
        pagar(gerente, obrigacao, parcelaCompra, "pg-1", "20.00", null).andExpect(status().isOk());

        // ajuste auditado: exige justificativa e vai para o período em que é lançado, sem tocar a fotografia
        String urlAjustes = "/fechamentos/" + fechamento.get("id").asText() + "/ajustes";
        financeiro(gerente, urlAjustes, ajuste("aj-0", "DESPESA_OPERACIONAL", "5.00", "curta")).andExpect(status().isBadRequest());
        JsonNode aj = corpo(financeiro(gerente, urlAjustes, ajuste("aj-1", "DESPESA_OPERACIONAL", "5.00", "Conta de luz esquecida no mês"))
                .andExpect(status().isCreated()));
        assertThat(aj.get("ajuste").get("dataLancamento").asText()).isEqualTo(hoje.toString());
        financeiro(gerente, urlAjustes, ajuste("aj-1", "DESPESA_OPERACIONAL", "5.00", "Conta de luz esquecida no mês"))
                .andExpect(status().isOk());
        financeiro(gerente, urlAjustes, ajuste("aj-1", "DESPESA_OPERACIONAL", "9.00", "Conta de luz esquecida no mês"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("CHAVE_OPERACAO_REUTILIZADA"));
        assertThat(contagem("fechamento_financeiro_ajuste")).isEqualTo(1);
        JsonNode depois = corpo(mvc.perform(get("/api/v1/lojas/{l}/financeiro/fechamentos/{id}", loja1, fechamento.get("id").asText())
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        assertThat(depois.get("apuracao").get("competencia").get("resultado").decimalValue()).isEqualByComparingTo("10.12");
        assertThat(depois.get("ajustes")).hasSize(1);
        JsonNode hojeAp = apuracao(gerente, hoje, hoje);
        assertThat(hojeAp.get("competencia").get("totalDespesas").decimalValue()).isEqualByComparingTo("5.00");
        assertThat(hojeAp.get("ajustes")).hasSize(1);
        // a fotografia não muda nem por SQL
        assertThatThrownBy(() -> jdbc.update("update fechamento_financeiro set resultado = 1")).hasMessageContaining("só pode ser reaberto");
        assertThatThrownBy(() -> jdbc.update("delete from fechamento_financeiro")).hasMessageContaining("não pode ser apagado");
        assertThatThrownBy(() -> jdbc.update("update fechamento_financeiro_ajuste set valor = 1")).hasMessageContaining("imutável");

        // reabrir exige a permissão própria (só o Administrador) e justificativa
        reabrir(gerente, fechamento, "reab-1", "Corrigir o pagamento do período").andExpect(status().isForbidden());
        reabrir(admin, fechamento, "reab-1", "curta").andExpect(status().isBadRequest());
        JsonNode reaberto = corpo(reabrir(admin, fechamento, "reab-1", "Corrigir o pagamento do período").andExpect(status().isCreated()));
        assertThat(reaberto.get("status").asText()).isEqualTo("REABERTO");
        assertThat(reaberto.get("reaberturaJustificativa").asText()).isEqualTo("Corrigir o pagamento do período");
        reabrir(admin, fechamento, "reab-1", "Corrigir o pagamento do período").andExpect(status().isOk());
        reabrir(admin, fechamento, "reab-2", "Corrigir o pagamento do período").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("FECHAMENTO_NAO_VIGENTE"));
        financeiro(gerente, urlAjustes, ajuste("aj-2", "RECEITA", "1.00", "Ajuste após a reabertura do período"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("FECHAMENTO_NAO_VIGENTE"));
        // com o período reaberto, o lançamento direto volta a ser aceito, e o período pode ser fechado de novo
        pagar(gerente, obrigacao, parcelaCompra, "pg-4", "10.00", hoje.minusDays(6)).andExpect(status().isCreated());
        JsonNode novo = corpo(fechar(gerente, de, ate, "fch-3", "Fechado de novo após a correção", true).andExpect(status().isCreated()));
        assertThat(novo.get("numero").asInt()).isEqualTo(2);
        // o pagamento corrigido (R$ 10,00 em hoje-6) entrou no período; o de hoje (pg-3) não
        assertThat(novo.get("apuracao").get("caixa").get("pagamentos").decimalValue()).isEqualByComparingTo("30.00");
        assertThat(novo.get("divergenciasAceitas").asBoolean()).isFalse();

        // ações sensíveis auditadas com operador e loja
        assertThat(auditorias("FECHAMENTO_FINANCEIRO")).isEqualTo(2);
        assertThat(auditorias("FECHAMENTO_REABERTO")).isEqualTo(1);
        assertThat(auditorias("FECHAMENTO_AJUSTE")).isEqualTo(1);
        assertThat(auditorias("FINANCEIRO_CRITERIO_CUSTO")).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from auditoria where acao = 'FECHAMENTO_REABERTO' and loja_id = ? "
                + "and operador_id is not null", Integer.class, loja1)).isEqualTo(1);
    }

    // ---------- critério: pendências que nenhuma justificativa supera ----------

    @Test
    void semCriterioGravadoUsaCustoMedioMasComDespesaSemClasseTurnoAbertoOuPeriodoEmCursoNaoFecha() throws Exception {
        financeiro(gerente, "/contas-pagar/despesas", "{\"chaveOperacao\":\"d1\",\"descricao\":\"Taxa de limpeza\",\"categoria\":\"Limpeza\","
                + "\"parcelas\":[" + parcelaPagar(hoje, "12.00") + "]}").andExpect(status().isCreated());
        recuar(4);

        JsonNode sem = apuracao(gerente, hoje.minusDays(6), hoje.minusDays(2));
        // sem critério gravado vale o padrão aprovado pela loja (custo médio): a margem não fica indisponível
        assertThat(sem.get("criterioCusto").asText()).isEqualTo("CUSTO_MEDIO");
        assertThat(sem.get("competencia").get("custoMercadoria").isNull()).isFalse();
        assertThat(codigos(sem.get("pendencias"))).doesNotContain("CRITERIO_CUSTO_NAO_DEFINIDO").contains("TURNO_ABERTO_NO_PERIODO",
                "DESPESAS_NAO_CLASSIFICADAS");
        fechar(gerente, hoje.minusDays(6), hoje.minusDays(2), "p-1", "Tentativa com pendências", true)
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.codigo").value("FECHAMENTO_COM_PENDENCIAS"));

        definirCriterio(gerente, "INVALIDO").andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("CRITERIO_INVALIDO"));
        definirCriterio(caixa, "CUSTO_MEDIO").andExpect(status().isForbidden());
        definirCriterio(gerente, "ULTIMA_COMPRA").andExpect(status().isOk()).andExpect(jsonPath("$.criterioCusto").value("ULTIMA_COMPRA"));
        assertThat(codigos(apuracao(gerente, hoje.minusDays(6), hoje.minusDays(2)).get("pendencias")))
                .containsExactlyInAnyOrder("TURNO_ABERTO_NO_PERIODO", "DESPESAS_NAO_CLASSIFICADAS");
        fecharTurno(caixa, turnoCaixa, "100.00");
        fecharTurno(gerente, turnoGerente, "50.00");

        JsonNode ap = apuracao(gerente, hoje.minusDays(6), hoje.minusDays(2));
        assertThat(codigos(ap.get("pendencias"))).containsExactly("DESPESAS_NAO_CLASSIFICADAS");
        assertThat(ap.get("pendencias").get(0).get("mensagem").asText()).contains("limpeza");
        fechar(gerente, hoje.minusDays(6), hoje.minusDays(2), "p-2", "Tentativa com despesa sem classe", true)
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.codigo").value("FECHAMENTO_COM_PENDENCIAS"));
        classificar(caixa, "limpeza", "OPERACIONAL").andExpect(status().isForbidden());
        classificar(gerente, "limpeza", "INEXISTENTE").andExpect(status().isBadRequest());
        classificar(gerente, " Limpeza ", "ADMINISTRATIVA").andExpect(status().isOk()).andExpect(jsonPath("$.categoria").value("limpeza"));
        assertThat(apuracao(gerente, hoje.minusDays(6), hoje.minusDays(2)).get("pendencias")).isEmpty();

        // o período que inclui hoje ainda está em curso
        JsonNode emCurso = apuracao(gerente, hoje.minusDays(1), hoje);
        assertThat(codigos(emCurso.get("pendencias"))).contains("PERIODO_NAO_ENCERRADO");
        fechar(gerente, hoje.minusDays(1), hoje, "p-3", "Tentativa de fechar o dia de hoje", true)
                .andExpect(status().isUnprocessableEntity());
        fechar(gerente, hoje.minusDays(6), hoje.minusDays(2), "p-4", "Período sem movimento conferido", false).andExpect(status().isCreated());
        fechar(gerente, hoje.plusDays(1), hoje, "p-5", "Período invertido para testar", false).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("PERIODO_INVALIDO"));
        apuracaoStatus(gerente, hoje.minusDays(400), hoje.minusDays(1)).andExpect(status().isBadRequest());
    }

    // ---------- critério: diferença entre competência e títulos só fecha com aceite justificado ----------

    @Test
    void divergenciaComTitulosExigeAceiteJustificadoEFicaRegistrada() throws Exception {
        definirCriterio(gerente, "CUSTO_MEDIO").andExpect(status().isOk());
        receberEstoque("r1", "10", "4.00");
        vender("v1", "5", "{\"meio\":\"PIX\",\"valor\":50.00,\"referenciaExterna\":\"TX-1\"}"); // sem título gerado
        fecharTurno(caixa, turnoCaixa, "100.00");
        fecharTurno(gerente, turnoGerente, "50.00");
        recuar(7);
        LocalDate de = hoje.minusDays(8);
        LocalDate ate = hoje.minusDays(6);

        JsonNode ap = apuracao(gerente, de, ate);
        assertThat(ap.get("semDivergencias").asBoolean()).isFalse();
        assertThat(ap.get("aptoParaFechar").asBoolean()).isTrue();
        JsonNode titulos = conferencia(ap, "TITULOS_CARTAO_PIX");
        assertThat(titulos.get("esperado").decimalValue()).isEqualByComparingTo("50.00");
        assertThat(titulos.get("apurado").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(titulos.get("diferenca").decimalValue()).isEqualByComparingTo("50.00");
        // o custo da venda (5 un a R$ 4,00) fica pelo custo histórico
        assertThat(ap.get("competencia").get("custoMercadoria").decimalValue()).isEqualByComparingTo("20.00");

        fechar(gerente, de, ate, "d-1", "Período com título pendente", false).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.codigo").value("FECHAMENTO_COM_DIVERGENCIAS"));
        assertThat(contagem("fechamento_financeiro")).isZero();
        JsonNode f = corpo(fechar(gerente, de, ate, "d-1", "Título do Pix será gerado após o fechamento", true).andExpect(status().isCreated()));
        assertThat(f.get("divergenciasAceitas").asBoolean()).isTrue();
        assertThat(conferencia(f.get("apuracao"), "TITULOS_CARTAO_PIX").get("diferenca").decimalValue()).isEqualByComparingTo("50.00");
        // a listagem mostra o fechamento sem a fotografia pesada
        JsonNode lista = corpo(mvc.perform(get("/api/v1/lojas/{l}/financeiro/fechamentos", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk()));
        assertThat(lista).hasSize(1);
        assertThat(lista.get(0).has("apuracao")).isFalse();
    }

    // ---------- critério: o custo da venda não muda com compra posterior ----------

    @Test
    void custoDaVendaNaoMudaDepoisDeNovaCompraEUltimaCompraUsaOCustoVigenteNoMomento() throws Exception {
        definirCriterio(gerente, "ULTIMA_COMPRA").andExpect(status().isOk());
        receberEstoque("r1", "10", "4.00");
        vender("v1", "5", "{\"meio\":\"DINHEIRO\",\"valor\":50.00}");
        receberEstoque("r2", "10", "9.00");
        vender("v2", "5", "{\"meio\":\"DINHEIRO\",\"valor\":50.00}");
        recuar(3);
        LocalDate de = hoje.minusDays(4);
        LocalDate ate = hoje.minusDays(2);
        // 5 x 4,00 (última compra na venda 1) + 5 x 9,00 (última compra na venda 2)
        assertThat(apuracao(gerente, de, ate).get("competencia").get("custoMercadoria").decimalValue()).isEqualByComparingTo("65.00");
        // uma compra posterior mais cara não reescreve o custo do que já foi vendido
        receberEstoque("r3", "10", "20.00");
        assertThat(apuracao(gerente, de, ate).get("competencia").get("custoMercadoria").decimalValue()).isEqualByComparingTo("65.00");
        // trocar o critério muda só as próximas apurações: a média móvel (5 un a 4,00 + 10 un a 9,00 = 7,333333) dá outro valor
        definirCriterio(gerente, "CUSTO_MEDIO").andExpect(status().isOk());
        assertThat(apuracao(gerente, de, ate).get("competencia").get("custoMercadoria").decimalValue()).isEqualByComparingTo("56.67");
    }

    // ---------- critério: lançamento de recebimento datado em período fechado é recusado ----------

    @Test
    void recebimentoDeTituloComDataEmPeriodoFechadoEhRecusadoEOutroDiaSegueAceito() throws Exception {
        definirCriterio(gerente, "CUSTO_MEDIO").andExpect(status().isOk());
        receberEstoque("r1", "10", "4.00");
        JsonNode venda = vender("v1", "5", "{\"meio\":\"CARTAO_CREDITO\",\"valor\":50.00,\"referenciaExterna\":\"NSU-9\"}");
        JsonNode titulo = corpo(financeiro(gerente, "/contas-receber/pagamentos", "{\"pagamentoId\":\""
                + venda.get("pagamentos").get(0).get("id").asText() + "\",\"chaveOperacao\":\"t1\",\"intermediario\":\"Adquirente X\","
                + "\"liquidado\":false,\"parcelas\":[{\"vencimento\":\"" + hoje.plusDays(30) + "\",\"valorBruto\":50.00,\"taxa\":1.00}]}")
                .andExpect(status().isCreated()));
        fecharTurno(caixa, turnoCaixa, "100.00");
        fecharTurno(gerente, turnoGerente, "50.00");
        recuar(7);
        fechar(gerente, hoje.minusDays(8), hoje.minusDays(6), "c1", "Período sem recebimentos", true).andExpect(status().isCreated());

        String parcela = titulo.get("parcelas").get(0).get("id").asText();
        String url = "/api/v1/lojas/" + loja1 + "/financeiro/contas-receber/" + titulo.get("id").asText() + "/parcelas/" + parcela + "/baixas";
        mvc.perform(post(url).header("Authorization", "Bearer " + gerente).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"chaveOperacao\":\"b1\",\"valor\":10.00,\"meio\":\"TRANSFERENCIA\",\"dataRecebimento\":\"" + hoje.minusDays(7) + "\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("PERIODO_FECHADO"));
        mvc.perform(post(url).header("Authorization", "Bearer " + gerente).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"chaveOperacao\":\"b2\",\"valor\":10.00,\"meio\":\"TRANSFERENCIA\"}"))
                .andExpect(status().isCreated());
        assertThat(contagem("conta_receber_baixa")).isEqualTo(1);
    }

    // ---------- critério: loja, permissão e simultaneidade ----------

    @Test
    void permissoesELojaSaoValidadasNaApiEFechamentosSimultaneosGeramUmSo() throws Exception {
        definirCriterio(gerente, "CUSTO_MEDIO").andExpect(status().isOk());
        fecharTurno(caixa, turnoCaixa, "100.00");
        fecharTurno(gerente, turnoGerente, "50.00");
        recuar(5);
        LocalDate de = hoje.minusDays(9);
        LocalDate ate = hoje.minusDays(6);

        apuracaoStatus(caixa, de, ate).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/financeiro/fechamentos", loja1).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isForbidden());
        // gerente de outra loja não lê nem fecha a loja 1
        mvc.perform(get("/api/v1/lojas/{l}/financeiro/apuracao?de={d}&ate={a}", loja1, de, ate)
                .header("Authorization", "Bearer " + gerente2)).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/lojas/{l}/financeiro/fechamentos", loja1).header("Authorization", "Bearer " + gerente2)
                .contentType(MediaType.APPLICATION_JSON).content(corpoFechamento(de, ate, "x-1", "Tentativa de outra loja", false)))
                .andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("select count(*) from auditoria where acao = 'ACESSO_OUTRA_LOJA' and loja_id = ?",
                Integer.class, loja2)).isGreaterThanOrEqualTo(2);

        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Future<Integer>> futuros = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                String chave = "sim-" + i;
                futuros.add(pool.submit(() -> fechar(gerente, de, ate, chave, "Fechamento simultâneo do período", false)
                        .andReturn().getResponse().getStatus()));
            }
            int criados = 0;
            for (Future<Integer> f : futuros) {
                int s = f.get();
                assertThat(s).isIn(201, 409);
                if (s == 201) {
                    criados++;
                }
            }
            assertThat(criados).isEqualTo(1);
        } finally {
            pool.shutdown();
        }
        assertThat(contagem("fechamento_financeiro")).isEqualTo(1);
        // reabertura de um fechamento anterior com outro posterior: só o mais recente reabre
        JsonNode primeiro = corpo(mvc.perform(get("/api/v1/lojas/{l}/financeiro/fechamentos", loja1)
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk())).get(0);
        fechar(gerente, hoje.minusDays(4), hoje.minusDays(3), "seg-1", "Segundo período conferido", false).andExpect(status().isCreated());
        reabrir(admin, primeiro, "r-ant", "Reabrir o período mais antigo").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("REABRIR_MAIS_RECENTE_PRIMEIRO"));
    }

    // ---------- apoio ----------

    ResultActions definirCriterio(String token, String criterio) throws Exception {
        return mvc.perform(put("/api/v1/lojas/{l}/financeiro/politica-custo", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"criterioCusto\":\"" + criterio + "\"}"));
    }

    ResultActions classificar(String token, String categoria, String classe) throws Exception {
        return mvc.perform(put("/api/v1/lojas/{l}/financeiro/classificacao-despesas", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"categoria\":\"" + categoria + "\",\"classe\":\"" + classe + "\"}"));
    }

    JsonNode apuracao(String token, LocalDate de, LocalDate ate) throws Exception {
        return corpo(apuracaoStatus(token, de, ate).andExpect(status().isOk()));
    }

    ResultActions apuracaoStatus(String token, LocalDate de, LocalDate ate) throws Exception {
        return mvc.perform(get("/api/v1/lojas/{l}/financeiro/apuracao?de={d}&ate={a}", loja1, de, ate)
                .header("Authorization", "Bearer " + token));
    }

    String corpoFechamento(LocalDate de, LocalDate ate, String chave, String justificativa, boolean aceitar) {
        return "{\"de\":\"" + de + "\",\"ate\":\"" + ate + "\",\"chaveOperacao\":\"" + chave + "\",\"justificativa\":\""
                + justificativa + "\",\"aceitarDivergencias\":" + aceitar + "}";
    }

    ResultActions fechar(String token, LocalDate de, LocalDate ate, String chave, String justificativa, boolean aceitar) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/financeiro/fechamentos", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpoFechamento(de, ate, chave, justificativa, aceitar)));
    }

    ResultActions reabrir(String token, JsonNode fechamento, String chave, String justificativa) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/financeiro/fechamentos/{id}/reabertura", loja1, fechamento.get("id").asText())
                .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"chaveOperacao\":\"" + chave + "\",\"justificativa\":\"" + justificativa + "\"}"));
    }

    String ajuste(String chave, String classe, String valor, String justificativa) {
        return "{\"chaveOperacao\":\"" + chave + "\",\"classe\":\"" + classe + "\",\"valor\":" + valor
                + ",\"descricao\":\"Ajuste de teste\",\"justificativa\":\"" + justificativa + "\"}";
    }

    ResultActions financeiro(String token, String caminho, String corpo) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/financeiro" + caminho, loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    ResultActions pagar(String token, JsonNode conta, String parcelaId, String chave, String valor, LocalDate data) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"valor\":" + valor + ",\"meio\":\"PIX\""
                + (data == null ? "" : ",\"dataPagamento\":\"" + data + "\"") + "}";
        return mvc.perform(post("/api/v1/lojas/{l}/financeiro/contas-pagar/{c}/parcelas/{p}/baixas", loja1, conta.get("id").asText(), parcelaId)
                .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    String parcelaPagar(LocalDate vencimento, String valor) {
        return "{\"vencimento\":\"" + vencimento + "\",\"valor\":" + valor + "}";
    }

    JsonNode conferencia(JsonNode apuracao, String codigo) {
        for (JsonNode c : apuracao.get("conferencias")) {
            if (c.get("codigo").asText().equals(codigo)) {
                return c;
            }
        }
        throw new AssertionError("conferência ausente: " + codigo);
    }

    List<String> codigos(JsonNode pendencias) {
        List<String> codigos = new ArrayList<>();
        pendencias.forEach(p -> codigos.add(p.get("codigo").asText()));
        return codigos;
    }

    int auditorias(String acao) {
        return jdbc.queryForObject("select count(*) from auditoria where acao = ? and loja_id = ?", Integer.class, acao, loja1);
    }

    int contagem(String tabela) {
        return jdbc.queryForObject("select count(*) from " + tabela + " where loja_id = ?", Integer.class, loja1);
    }

    /** Leva todo o movimento da loja 1 {@code dias} dias para trás, como se tivesse ocorrido naquele período. */
    void recuar(int dias) {
        for (String t : TABELAS_COM_DATA) {
            jdbc.execute("alter table " + t + " disable trigger user");
        }
        try {
            String intervalo = dias + " days";
            jdbc.update("update venda set criado_em = criado_em - interval '" + intervalo + "' where loja_id = ?", loja1);
            jdbc.update("update venda_devolucao set criado_em = criado_em - interval '" + intervalo + "' where loja_id = ?", loja1);
            jdbc.update("update caixa_movimento set criado_em = criado_em - interval '" + intervalo + "' where loja_id = ?", loja1);
            jdbc.update("update turno_caixa set aberto_em = aberto_em - interval '" + intervalo + "', fechado_em = fechado_em - interval '"
                    + intervalo + "' where loja_id = ?", loja1);
            jdbc.update("update estoque_movimento set criado_em = criado_em - interval '" + intervalo + "' where loja_id = ?", loja1);
            jdbc.update("update recebimento set confirmado_em = confirmado_em - interval '" + intervalo + "' where loja_id = ?", loja1);
            jdbc.update("update conta_receber set criado_em = criado_em - interval '" + intervalo + "' where loja_id = ?", loja1);
            jdbc.update("update conta_receber_baixa set criado_em = criado_em - interval '" + intervalo + "', data_efetiva = data_efetiva - "
                    + dias + " where loja_id = ?", loja1);
            jdbc.update("update conta_pagar set criado_em = criado_em - interval '" + intervalo + "' where loja_id = ?", loja1);
            jdbc.update("update conta_pagar_baixa set criado_em = criado_em - interval '" + intervalo + "', data_efetiva = data_efetiva - "
                    + dias + " where loja_id = ?", loja1);
        } finally {
            for (String t : TABELAS_COM_DATA) {
                jdbc.execute("alter table " + t + " enable trigger user");
            }
        }
    }

    JsonNode pedidoAprovado() throws Exception {
        JsonNode p = corpo(mvc.perform(post("/api/v1/lojas/{l}/compras/pedidos", loja1).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"fornecedorId\":\"" + fornecedor + "\",\"itens\":[{\"produtoId\":\""
                        + produto + "\",\"quantidade\":20,\"custoUnitario\":5}]}")).andExpect(status().isCreated()));
        return corpo(mvc.perform(post("/api/v1/lojas/{l}/compras/pedidos/{id}/aprovar", loja1, p.get("id").asText())
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
    }

    void receberEstoque(String chave, String quantidade, String custo) throws Exception {
        mvc.perform(post("/api/v1/lojas/{l}/estoque/recebimentos", loja1).header("Authorization", "Bearer " + gerente)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"chaveOperacao\":\"" + chave + "\",\"itens\":[{\"produtoId\":\"" + produto + "\",\"quantidade\":"
                                + quantidade + ",\"custoUnitario\":" + custo + "}]}"))
                .andExpect(status().isCreated());
    }

    JsonNode vender(String chave, String quantidade, String pagamento) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"turnoId\":\"" + turnoCaixa + "\",\"itens\":[{\"produtoId\":\"" + produto
                + "\",\"quantidade\":" + quantidade + "}],\"pagamentos\":[" + pagamento + "]}";
        return corpo(mvc.perform(post("/api/v1/lojas/{l}/vendas", loja1).header("Authorization", "Bearer " + caixa)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isCreated()));
    }

    String abrirTurno(String token, String terminal, String fundo) throws Exception {
        String corpo = "{\"chaveOperacao\":\"t-" + UUID.randomUUID() + "\",\"terminal\":\"" + terminal + "\",\"fundoInicial\":" + fundo + "}";
        return corpo(mvc.perform(post("/api/v1/lojas/{l}/caixa/turnos", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isCreated())).get("id").asText();
    }

    void fecharTurno(String token, String turnoId, String contado) throws Exception {
        mvc.perform(post("/api/v1/lojas/{l}/caixa/turnos/{t}/fechar", loja1, turnoId).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"chaveOperacao\":\"f-" + UUID.randomUUID() + "\",\"valorContado\":"
                        + contado + ",\"justificativa\":\"Conferência do turno\"}")).andExpect(status().isCreated());
    }

    UUID novoProduto(UUID loja) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into produto (id, loja_id, sku, descricao, unidade, preco_atual) values (?,?,?,?,?,?)",
                id, loja, "SKU-" + id, "Produto " + id, "UN", new BigDecimal("10.00"));
        return id;
    }

    UUID novoFornecedor() throws Exception {
        JsonNode f = corpo(mvc.perform(post("/api/v1/lojas/{l}/fornecedores", loja1).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"nome\":\"Distribuidora " + UUID.randomUUID()
                        + "\",\"documento\":\"12345678000190\"}")).andExpect(status().isCreated()));
        return UUID.fromString(f.get("id").asText());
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
