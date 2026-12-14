package br.com.mercadinho.api.migracao;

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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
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

/** MIG-02. Dados sintéticos; PostgreSQL isolado com as migrações Flyway reais. */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class SaldoAberturaIntegracaoTest {

    static final String SENHA = "senha-de-teste-123";
    static final String CPF_A = "529.982.247-25";
    static final String CPF_B = "111.444.777-35";
    static final String CPF_C = "390.533.447-05";
    static final String CPF_SEM_CADASTRO = "168.995.350-09";
    static final String CABECALHO = "tipo;documento;pessoa;referencia;vencimento;valor original;valor baixado;saldo\n";
    static final LocalDate CORTE = FusoDeTeste.hoje().minusDays(1);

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
    String caixa;
    String estoquista;
    String gerente2;
    String clienteA;
    String clienteB;
    UUID fornecedor;
    UUID produto;
    String turno;

    @BeforeEach
    void cenario() throws Exception {
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
        gerente = entrar(criarUsuario(loja1, PerfisPadrao.GERENTE), loja1);
        caixa = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        estoquista = entrar(criarUsuario(loja1, PerfisPadrao.ESTOQUISTA), loja1);
        gerente2 = entrar(criarUsuario(loja2, PerfisPadrao.GERENTE), loja2);
        clienteA = cadastrarCliente("Maria da Silva", CPF_A);
        clienteB = cadastrarCliente("José Pereira", CPF_B);
        fornecedor = UUID.randomUUID();
        jdbc.update("insert into fornecedor (id, loja_id, nome, documento) values (?,?,?,?)", fornecedor, loja1,
                "Distribuidora Sol", "11.222.333/0001-81");
        produto = UUID.randomUUID();
        jdbc.update("insert into produto (id, loja_id, sku, descricao, unidade, preco_atual) values (?,?,?,?,?,?)",
                produto, loja1, "ARROZ", "Arroz", "UN", new BigDecimal("10.00"));
        jdbc.update("insert into estoque_saldo (produto_id, loja_id, quantidade) values (?,?,?)", produto, loja1, new BigDecimal("100"));
        turno = abrirTurno(caixa, loja1);
    }

    String planilha() {
        return CABECALHO
                + "FIADO;" + CPF_A + ";Maria da Silva;CAD-1;" + dias(10) + ";120,00;20,00;100,00\n"
                + "FIADO;" + CPF_A + ";Maria da Silva;CAD-2;" + dias(40) + ";50,00;0;50,00\n"
                + "FIADO;" + CPF_B + ";José Pereira;CAD-3;" + dias(-5) + ";80,00;0;80,00\n"
                + "PAGAR;11222333000181;Distribuidora Sol;NF-77;" + dias(15) + ";300,00;100,00;200,00\n"
                + "PAGAR;;Distribuidora Sol;NF-78;" + dias(30) + ";50,00;50,00;0\n"      // quitada: só histórico
                + "CREDITO;11222333000181;Distribuidora Sol;DEV-1;;25,00;0;25,00\n";   // crédito: só registrado
    }

    // ---------- critério: a simulação concilia total por loja, pessoa e vencimento sem gravar nada ----------

    @Test
    void simulacaoConciliaTotaisPorTipoPessoaEVencimentoSemGravarNada() throws Exception {
        JsonNode a = corpo(simular(gerente, loja1, planilha(), "230.00", "200.00", "25.00").andExpect(status().isOk()));

        assertThat(a.get("totalLinhas").asInt()).isEqualTo(6);
        assertThat(a.get("importaveis").asInt()).isEqualTo(4);   // 3 fiados + 1 a pagar em aberto
        assertThat(a.get("registrados").asInt()).isEqualTo(2);   // pagar quitada + crédito
        assertThat(a.get("segregados").asInt()).isZero();
        assertThat(a.get("comErro").asInt()).isZero();
        JsonNode c = a.get("conciliacao");
        assertThat(c.get("conciliado").asBoolean()).isTrue();
        assertThat(c.get("divergencias")).isEmpty();
        JsonNode fiado = tipo(c, "RECEBER_FIADO");
        assertThat(fiado.get("saldoOrigem").decimalValue()).isEqualByComparingTo("230.00");
        assertThat(fiado.get("saldoImportado").decimalValue()).isEqualByComparingTo("230.00");
        assertThat(fiado.get("diferencaControle").decimalValue()).isEqualByComparingTo("0");
        assertThat(tipo(c, "PAGAR").get("saldoImportado").decimalValue()).isEqualByComparingTo("200.00");
        assertThat(tipo(c, "CREDITO_FORNECEDOR").get("saldoRegistrado").decimalValue()).isEqualByComparingTo("25.00");
        // por pessoa: Maria soma 150,00 em dois vencimentos; José 80,00
        Map<String, BigDecimal> porPessoa = new HashMap<>();
        c.get("porPessoa").forEach(p -> porPessoa.put(p.get("tipo").asText() + "|" + p.get("documento").asText(), p.get("saldoOrigem").decimalValue()));
        assertThat(porPessoa.get("RECEBER_FIADO|" + CPF_A.replaceAll("\\D", ""))).isEqualByComparingTo("150.00");
        assertThat(porPessoa.get("RECEBER_FIADO|" + CPF_B.replaceAll("\\D", ""))).isEqualByComparingTo("80.00");
        // por vencimento: um grupo por tipo e data
        assertThat(c.get("porVencimento").size()).isGreaterThanOrEqualTo(5);

        assertThat(contagem("abertura_carga")).isZero();
        assertThat(contagem("conta_receber")).isZero();
        assertThat(contagem("conta_pagar")).isZero();
    }

    // ---------- critério: importação concilia, não vira receita nem despesa e o saldo bloqueia a primeira venda ----------

    @Test
    void importacaoCriaTitulosDeAberturaForaDaReceitaEDaDespesaEBloqueiaAPrimeiraVenda() throws Exception {
        String hoje = FusoDeTeste.hoje().toString();
        JsonNode antes = corpo(mvc.perform(get("/api/v1/lojas/{l}/financeiro/apuracao", loja1).param("de", hoje).param("ate", hoje)
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));

        JsonNode carga = corpo(importar(gerente, loja1, "mig-1", planilha(), "230.00", "200.00", "25.00").andExpect(status().isCreated())
                .andExpect(jsonPath("$.importados").value(4)).andExpect(jsonPath("$.registrados").value(2)));
        assertThat(carga.get("origemDados").asText()).isEqualTo("Caderneta anterior");
        assertThat(carga.get("dataCorte").asText()).isEqualTo(CORTE.toString());
        // conciliado também contra o que de fato entrou no financeiro
        assertThat(carga.get("conciliacao").get("conciliado").asBoolean()).isTrue();
        assertThat(tipo(carga.get("conciliacao"), "RECEBER_FIADO").get("saldoNoFinanceiro").decimalValue()).isEqualByComparingTo("230.00");
        assertThat(tipo(carga.get("conciliacao"), "PAGAR").get("saldoNoFinanceiro").decimalValue()).isEqualByComparingTo("200.00");

        // fiado de abertura: sem venda, ligado ao cliente, no saldo e no vencimento da caderneta
        assertThat(contagem("conta_receber")).isEqualTo(3);
        assertThat(jdbc.queryForObject("select count(*) from conta_receber where venda_id is not null and loja_id = ?", Integer.class, loja1)).isZero();
        assertThat(jdbc.queryForObject("select sum(valor_bruto) from conta_receber where origem = 'FIADO' and loja_id = ?", BigDecimal.class, loja1))
                .isEqualByComparingTo("230.00");
        assertThat(jdbc.queryForObject("select count(*) from conta_receber_parcela p join conta_receber c on c.id = p.conta_id "
                + "where c.cliente_id = ?::uuid and p.vencimento = ?", Integer.class, clienteB, FusoDeTeste.hoje().plusDays(-5))).isEqualTo(1);
        // a pagar: só a em aberto vira obrigação, com origem própria (nem compra recebida, nem despesa)
        assertThat(jdbc.queryForObject("select count(*) from conta_pagar where origem = 'ABERTURA' and loja_id = ?", Integer.class, loja1)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from conta_pagar where origem <> 'ABERTURA' and loja_id = ?", Integer.class, loja1)).isZero();
        // nenhuma venda, movimento de caixa, estoque nem recebimento novo
        assertThat(contagem("venda")).isZero();
        assertThat(contagem("caixa_movimento")).isEqualTo(1); // só o fundo do turno aberto no cenário
        assertThat(contagem("conta_receber_baixa")).isZero();
        assertThat(contagem("conta_pagar_baixa")).isZero();
        assertThat(contagem("estoque_movimento")).isZero();

        // o período não ganha receita nem despesa: a apuração (competência e conferências) fica igual
        JsonNode depois = corpo(mvc.perform(get("/api/v1/lojas/{l}/financeiro/apuracao", loja1).param("de", hoje).param("ate", hoje)
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        assertThat(depois.get("competencia")).isEqualTo(antes.get("competencia"));
        assertThat(depois.get("conferencias")).isEqualTo(antes.get("conferencias"));
        assertThat(depois.get("semDivergencias").asBoolean()).isEqualTo(antes.get("semDivergencias").asBoolean());

        // o saldo importado em aberto bloqueia a primeira venda aplicável após a virada, em qualquer meio
        assertThat(fiado(clienteA).get("bloqueado").asBoolean()).isTrue();
        assertThat(fiado(clienteA).get("saldoEmAberto").decimalValue()).isEqualByComparingTo("150.00");
        vender(caixa, "v-1", clienteA, null, "[{\"meio\":\"DINHEIRO\",\"valor\":10.00}]").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CLIENTE_BLOQUEADO_FIADO"));
        vender(caixa, "v-2", clienteA, "{\"valor\":10.00}", "[]").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CLIENTE_BLOQUEADO_FIADO"));
        assertThat(contagem("venda")).isZero();
        // quem não tem fiado antigo vende normalmente
        String clienteC = cadastrarCliente("Carlos Souza", CPF_C);
        vender(caixa, "v-3", clienteC, null, "[{\"meio\":\"DINHEIRO\",\"valor\":10.00}]").andExpect(status().isCreated());

        // baixa parcial mantém o bloqueio; a quitação integral libera; o recebimento é caixa, não receita nova
        JsonNode titulo = corpo(mvc.perform(get("/api/v1/lojas/{l}/clientes/{c}/historico", loja1, clienteA)
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk())).get("titulos").get(0);
        assertThat(titulo.get("vendaId").isNull()).isTrue();
        assertThat(titulo.get("prazoDias").isNull()).isTrue();
        for (JsonNode t : corpo(mvc.perform(get("/api/v1/lojas/{l}/clientes/{c}/historico", loja1, clienteA)
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk())).get("titulos")) {
            JsonNode conta = corpo(mvc.perform(get("/api/v1/lojas/{l}/financeiro/contas-receber/{c}", loja1, t.get("id").asText())
                    .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
            assertThat(conta.get("vendaId").isNull()).isTrue();
            String parcela = conta.get("parcelas").get(0).get("id").asText();
            BigDecimal saldo = conta.get("saldo").decimalValue();
            if (saldo.compareTo(new BigDecimal("100.00")) == 0) {
                receber(gerente, conta, parcela, "rb-parcial", "40.00").andExpect(status().isCreated());
                assertThat(fiado(clienteA).get("bloqueado").asBoolean()).isTrue();
                receber(gerente, conta, parcela, "rb-resto", "60.00").andExpect(status().isCreated());
            } else {
                receber(gerente, conta, parcela, "rb-outro", saldo.toPlainString()).andExpect(status().isCreated());
            }
        }
        assertThat(fiado(clienteA).get("bloqueado").asBoolean()).isFalse();
        vender(caixa, "v-4", clienteA, null, "[{\"meio\":\"DINHEIRO\",\"valor\":10.00}]").andExpect(status().isCreated());
    }

    // ---------- critério: reenvio não duplica títulos ----------

    @Test
    void reenvioNaoDuplicaTitulosNemComOutraChaveNemComPlanilhaCorrigida() throws Exception {
        JsonNode primeira = corpo(importar(gerente, loja1, "mig-1", planilha(), null, null, null).andExpect(status().isCreated()));
        int contasReceber = contagem("conta_receber");
        int contasPagar = contagem("conta_pagar");

        // mesma chave e mesmo conteúdo: 200 com a carga original
        importar(gerente, loja1, "mig-1", planilha(), null, null, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(primeira.get("id").asText()));
        // mesmo conteúdo com outra chave: 200 com a carga original
        importar(gerente, loja1, "mig-outra", planilha(), null, null, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(primeira.get("id").asText()));
        // mesma chave com outra planilha: conflito
        importar(gerente, loja1, "mig-1", planilha() + "FIADO;" + CPF_B + ";José;CAD-9;" + dias(3) + ";10;0;10\n", null, null, null)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("CHAVE_OPERACAO_REUTILIZADA"));
        assertThat(contagem("abertura_carga")).isEqualTo(1);

        // planilha ampliada (outro conteúdo): as linhas já importadas não duplicam, só a nova entra
        JsonNode segunda = corpo(importar(gerente, loja1, "mig-2", planilha() + "FIADO;" + CPF_B + ";José Pereira;CAD-9;" + dias(3) + ";10;0;10\n",
                null, null, null).andExpect(status().isCreated()));
        assertThat(segunda.get("existentes").asInt()).isEqualTo(6);
        assertThat(segunda.get("importados").asInt()).isEqualTo(1);
        assertThat(contagem("conta_receber")).isEqualTo(contasReceber + 1);
        assertThat(contagem("conta_pagar")).isEqualTo(contasPagar);

        // a linha já importada com outro valor não altera nem duplica o título: fica segregada
        String alterada = planilha().replace(";120,00;20,00;100,00", ";130,00;20,00;110,00");
        JsonNode terceira = corpo(importar(gerente, loja1, "mig-3", alterada, null, null, null).andExpect(status().isCreated()));
        assertThat(terceira.get("segregados").asInt()).isEqualTo(1);
        assertThat(contagem("conta_receber")).isEqualTo(contasReceber + 1);
        assertThat(jdbc.queryForObject("select sum(valor_bruto) from conta_receber where cliente_id = ?::uuid", BigDecimal.class, clienteA))
                .isEqualByComparingTo("150.00");
        JsonNode pendentes = corpo(mvc.perform(get("/api/v1/lojas/{l}/migracao/saldos-abertura/segregados", loja1)
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        assertThat(pendentes).hasSize(1);
        assertThat(pendentes.get(0).get("codigo").asText()).isEqualTo("JA_IMPORTADO_DIVERGENTE");
    }

    @Test
    void importacoesSimultaneasDoMesmoConteudoCriamUmaCargaESeusTitulosUmaSoVez() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<Integer>> tarefas = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                String chave = "sim-" + i;
                tarefas.add(() -> importar(gerente, loja1, chave, planilha(), null, null, null).andReturn().getResponse().getStatus());
            }
            List<Integer> codigos = new ArrayList<>();
            for (Future<Integer> f : pool.invokeAll(tarefas)) {
                codigos.add(f.get());
            }
            assertThat(codigos).containsOnly(200, 201);
            assertThat(codigos.stream().filter(c -> c == 201).count()).isEqualTo(1);
        } finally {
            pool.shutdown();
        }
        assertThat(contagem("abertura_carga")).isEqualTo(1);
        assertThat(contagem("conta_receber")).isEqualTo(3);
        assertThat(contagem("conta_pagar")).isEqualTo(1);
    }

    // ---------- critério: dívidas sem cliente e valores divergentes ficam segregados para revisão ----------

    @Test
    void dividasSemClienteEValoresDivergentesSaoSegregadosSemBloquearNemCriarTitulo() throws Exception {
        String csv = CABECALHO
                + "FIADO;" + CPF_SEM_CADASTRO + ";Fulano de Tal;CAD-20;" + dias(5) + ";70,00;0;70,00\n"   // cliente não cadastrado
                + "FIADO;;Beltrano;CAD-21;" + dias(5) + ";30,00;0;30,00\n"                                // sem documento
                + "FIADO;" + CPF_A + ";Maria da Silva;CAD-22;" + dias(5) + ";100,00;10,00;95,00\n"       // 100 - 10 != 95
                + "FIADO;" + CPF_B + ";José Pereira;CAD-23;" + dias(5) + ";60,00;0;60,00\n"              // normal
                + "PAGAR;;Fornecedor Inexistente;NF-1;" + dias(5) + ";90,00;0;90,00\n";                  // fornecedor não cadastrado

        JsonNode a = corpo(simular(gerente, loja1, csv, null, null, null).andExpect(status().isOk()));
        assertThat(a.get("segregados").asInt()).isEqualTo(4);
        assertThat(a.get("importaveis").asInt()).isEqualTo(1);
        List<String> codigos = a.get("linhas").findValuesAsText("codigo");
        assertThat(codigos).contains("CLIENTE_NAO_ENCONTRADO", "CLIENTE_NAO_VINCULADO", "SALDO_DIVERGENTE", "FORNECEDOR_NAO_ENCONTRADO");

        JsonNode carga = corpo(importar(gerente, loja1, "mig-seg", csv, null, null, null).andExpect(status().isCreated()));
        assertThat(carga.get("segregados").asInt()).isEqualTo(4);
        assertThat(contagem("conta_receber")).isEqualTo(1);
        assertThat(contagem("conta_pagar")).isZero();
        // Maria teve só valor divergente: nenhum título, então nenhum bloqueio; José, com título importado, bloqueia
        assertThat(fiado(clienteA).get("bloqueado").asBoolean()).isFalse();
        assertThat(fiado(clienteB).get("bloqueado").asBoolean()).isTrue();
        // as segregadas aparecem para revisão e o valor delas fica na conciliação (não se perde dinheiro)
        JsonNode pendentes = corpo(mvc.perform(get("/api/v1/lojas/{l}/migracao/saldos-abertura/segregados", loja1)
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        assertThat(pendentes).hasSize(4);
        JsonNode fiado = tipo(carga.get("conciliacao"), "RECEBER_FIADO");
        assertThat(fiado.get("saldoSegregado").decimalValue()).isEqualByComparingTo("195.00");
        assertThat(fiado.get("saldoImportado").decimalValue()).isEqualByComparingTo("60.00");

        // depois de cadastrar o cliente, a planilha corrigida importa a linha e a pendência some
        cadastrarCliente("Fulano de Tal", CPF_SEM_CADASTRO);
        String corrigida = csv.replace("100,00;10,00;95,00", "100,00;10,00;90,00");
        JsonNode segunda = corpo(importar(gerente, loja1, "mig-seg-2", corrigida, null, null, null).andExpect(status().isCreated()));
        assertThat(segunda.get("importados").asInt()).isEqualTo(2); // Fulano e Maria
        assertThat(segunda.get("existentes").asInt()).isEqualTo(1);  // José, sem duplicar
        assertThat(contagem("conta_receber")).isEqualTo(3);
        JsonNode restantes = corpo(mvc.perform(get("/api/v1/lojas/{l}/migracao/saldos-abertura/segregados", loja1)
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        assertThat(restantes.findValuesAsText("codigo")).containsExactlyInAnyOrder("CLIENTE_NAO_VINCULADO", "FORNECEDOR_NAO_ENCONTRADO");
    }

    @Test
    void totalDeControleQueNaoFechaRecusaAImportacaoSemGravarNada() throws Exception {
        importar(gerente, loja1, "mig-ctl", planilha(), "999.00", "200.00", "25.00").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.codigo").value("TOTAL_CONTROLE_DIVERGE"));
        assertThat(contagem("abertura_carga")).isZero();
        assertThat(contagem("conta_receber")).isZero();
        assertThat(contagem("conta_pagar")).isZero();
        JsonNode a = corpo(simular(gerente, loja1, planilha(), "999.00", null, null).andExpect(status().isOk()));
        assertThat(a.get("conciliacao").get("conciliado").asBoolean()).isFalse();
        assertThat(tipo(a.get("conciliacao"), "RECEBER_FIADO").get("diferencaControle").decimalValue()).isEqualByComparingTo("769.00");
    }

    @Test
    void linhasInvalidasSaoRegistradasComoErroENaoImportadas() throws Exception {
        String csv = CABECALHO
                + "FIADO;" + CPF_A + ";Maria;CAD-1;" + dias(5) + ";50,00;0;50,00\n"
                + "FIADO;" + CPF_A + ";Maria;CAD-1;" + dias(5) + ";50,00;0;50,00\n"       // repetida na planilha
                + "XYZ;" + CPF_A + ";Maria;CAD-2;" + dias(5) + ";50,00;0;50,00\n"          // tipo desconhecido
                + "FIADO;" + CPF_A + ";Maria;CAD-3;31/02/2026;50,00;0;50,00\n"             // data inexistente
                + "FIADO;" + CPF_A + ";Maria;CAD-4;" + dias(5) + ";50,00;80,00;0\n"        // baixado acima do original
                + "FIADO;" + CPF_A + ";Maria;CAD-5;" + dias(5) + ";-5;0;-5\n"              // negativo
                + "FIADO;" + CPF_A + ";Maria;CAD-6;" + dias(5) + ";50,555;0;50,555\n";     // 3 casas
        JsonNode carga = corpo(importar(gerente, loja1, "mig-err", csv, null, null, null).andExpect(status().isCreated()));
        assertThat(carga.get("linhasComErro").asInt()).isEqualTo(6);
        assertThat(carga.get("importados").asInt()).isEqualTo(1);
        assertThat(carga.get("itens").findValuesAsText("codigo")).contains("DUPLICADA_NA_PLANILHA", "TIPO_INVALIDO",
                "VENCIMENTO_INVALIDO", "BAIXADO_ACIMA_DO_ORIGINAL", "VALOR_INVALIDO");
        assertThat(contagem("conta_receber")).isEqualTo(1);
        // data de corte futura e origem ausente são recusadas
        mvc.perform(post("/api/v1/lojas/{l}/migracao/saldos-abertura", loja1).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("chaveCarga", "x", "origemDados", "Caderneta",
                        "dataCorte", FusoDeTeste.hoje().plusDays(2).toString(), "csv", csv)))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("DATA_CORTE_FUTURA"));
    }

    // ---------- acesso, loja e auditoria ----------

    @Test
    void exigePermissaoFinanceiraIsolaPorLojaEAudita() throws Exception {
        simular(caixa, loja1, planilha(), null, null, null).andExpect(status().isForbidden());
        importar(estoquista, loja1, "mig-x", planilha(), null, null, null).andExpect(status().isForbidden());
        // outra loja não importa nem consulta nesta
        simular(gerente2, loja1, planilha(), null, null, null).andExpect(status().isForbidden());

        JsonNode carga = corpo(importar(gerente, loja1, "mig-ok", planilha(), null, null, null).andExpect(status().isCreated()));
        mvc.perform(get("/api/v1/lojas/{l}/migracao/saldos-abertura/{c}", loja1, carga.get("id").asText())
                .header("Authorization", "Bearer " + gerente2)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/migracao/saldos-abertura/{c}", loja1, carga.get("id").asText())
                .header("Authorization", "Bearer " + caixa)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/migracao/saldos-abertura", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(carga.get("id").asText()));
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'SALDO_ABERTURA_IMPORTADO' and alvo_id = ?",
                Integer.class, loja1, carga.get("id").asText())).isEqualTo(1);
        // cliente de outra loja com o mesmo documento não é vinculado
        cadastrarClienteEm(loja2, gerente2, "Outro", CPF_C);
        JsonNode outra = corpo(importarEm(loja2, gerente2, "mig-l2", CABECALHO + "FIADO;" + CPF_A + ";Maria;CAD-1;" + dias(5) + ";50;0;50\n")
                .andExpect(status().isCreated()));
        assertThat(outra.get("segregados").asInt()).isEqualTo(1);
    }

    @Test
    void obrigacaoDeAberturaPagaNaoViraDespesaEOPagamentoEhSaidaDeCaixa() throws Exception {
        importar(gerente, loja1, "mig-pg", planilha(), null, null, null).andExpect(status().isCreated());
        String contaId = jdbc.queryForObject("select id::text from conta_pagar where origem = 'ABERTURA' and loja_id = ?", String.class, loja1);
        JsonNode conta = corpo(mvc.perform(get("/api/v1/lojas/{l}/financeiro/contas-pagar/{c}", loja1, contaId)
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        assertThat(conta.get("origem").asText()).isEqualTo("ABERTURA");
        assertThat(conta.get("saldo").decimalValue()).isEqualByComparingTo("200.00");
        String parcela = conta.get("parcelas").get(0).get("id").asText();
        mvc.perform(post("/api/v1/lojas/{l}/financeiro/contas-pagar/{c}/parcelas/{p}/baixas", loja1, contaId, parcela)
                .header("Authorization", "Bearer " + gerente).contentType(MediaType.APPLICATION_JSON)
                .content("{\"chaveOperacao\":\"pg-1\",\"valor\":200.00,\"meio\":\"PIX\"}")).andExpect(status().isCreated());
        String hoje = FusoDeTeste.hoje().toString();
        JsonNode ap = corpo(mvc.perform(get("/api/v1/lojas/{l}/financeiro/apuracao", loja1).param("de", hoje).param("ate", hoje)
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        // pago é saída de caixa (conta a pagar), não despesa nem compra: a competência segue sem despesa
        assertThat(ap.get("competencia").toString()).doesNotContain("200.00");
        assertThat(ap.get("semDivergencias").asBoolean()).isTrue();
    }

    // ---------- apoio ----------

    String dias(int dias) {
        return FusoDeTeste.hoje().plusDays(dias).toString();
    }

    JsonNode tipo(JsonNode conciliacao, String tipo) {
        for (JsonNode t : conciliacao.get("totais")) {
            if (tipo.equals(t.get("tipo").asText())) {
                return t;
            }
        }
        throw new AssertionError("Sem total para " + tipo);
    }

    ResultActions simular(String token, UUID loja, String csv, String receber, String pagar, String credito) throws Exception {
        Map<String, Object> corpo = new HashMap<>(Map.of("dataCorte", CORTE.toString(), "csv", csv));
        controles(corpo, receber, pagar, credito);
        return mvc.perform(post("/api/v1/lojas/{l}/migracao/saldos-abertura/simulacao", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(corpo)));
    }

    ResultActions importar(String token, UUID loja, String chave, String csv, String receber, String pagar, String credito) throws Exception {
        Map<String, Object> corpo = new HashMap<>(Map.of("chaveCarga", chave, "arquivoNome", "abertura.csv",
                "origemDados", "Caderneta anterior", "dataCorte", CORTE.toString(), "csv", csv));
        controles(corpo, receber, pagar, credito);
        return mvc.perform(post("/api/v1/lojas/{l}/migracao/saldos-abertura", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(corpo)));
    }

    ResultActions importarEm(UUID loja, String token, String chave, String csv) throws Exception {
        return importar(token, loja, chave, csv, null, null, null);
    }

    void controles(Map<String, Object> corpo, String receber, String pagar, String credito) {
        if (receber != null) {
            corpo.put("totalControleReceber", new BigDecimal(receber));
        }
        if (pagar != null) {
            corpo.put("totalControlePagar", new BigDecimal(pagar));
        }
        if (credito != null) {
            corpo.put("totalControleCredito", new BigDecimal(credito));
        }
    }

    ResultActions vender(String token, String chave, String clienteId, String fiado, String pagamentos) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"turnoId\":\"" + turno + "\",\"itens\":[{\"produtoId\":\"" + produto
                + "\",\"quantidade\":1}],\"pagamentos\":" + pagamentos + ",\"clienteId\":\"" + clienteId + "\""
                + (fiado == null ? "" : ",\"fiado\":" + fiado) + "}";
        return mvc.perform(post("/api/v1/lojas/{l}/vendas", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    ResultActions receber(String token, JsonNode conta, String parcelaId, String chave, String valor) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "-" + conta.get("id").asText() + "\",\"valor\":" + valor
                + ",\"meio\":\"PIX\",\"referenciaExterna\":\"TX-" + UUID.randomUUID() + "\"}";
        return mvc.perform(post("/api/v1/lojas/{l}/financeiro/contas-receber/{c}/parcelas/{p}/baixas", loja1, conta.get("id").asText(), parcelaId)
                .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    JsonNode fiado(String cliente) throws Exception {
        return corpo(mvc.perform(get("/api/v1/lojas/{l}/clientes/{c}/fiado", loja1, cliente).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isOk()));
    }

    String cadastrarCliente(String nome, String documento) throws Exception {
        return cadastrarClienteEm(loja1, gerente, nome, documento);
    }

    String cadastrarClienteEm(UUID loja, String token, String nome, String documento) throws Exception {
        return corpo(mvc.perform(post("/api/v1/lojas/{l}/clientes", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"nome\":\"" + nome + "\",\"documento\":\"" + documento + "\"}"))
                .andExpect(status().isCreated())).get("id").asText();
    }

    String abrirTurno(String token, UUID loja) throws Exception {
        String corpo = "{\"chaveOperacao\":\"t-" + UUID.randomUUID() + "\",\"terminal\":\"PDV-1\",\"fundoInicial\":100.00}";
        return corpo(mvc.perform(post("/api/v1/lojas/{l}/caixa/turnos", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isCreated())).get("id").asText();
    }

    int contagem(String tabela) {
        return jdbc.queryForObject("select count(*) from " + tabela + " where loja_id = ?", Integer.class, loja1);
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
