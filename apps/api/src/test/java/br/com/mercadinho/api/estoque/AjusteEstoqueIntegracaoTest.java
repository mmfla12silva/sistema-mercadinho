package br.com.mercadinho.api.estoque;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasSize;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Dados sintéticos; PostgreSQL isolado com as migrações Flyway reais. */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class AjusteEstoqueIntegracaoTest {

    static final String SENHA = "senha-de-teste-123";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired PerfisPadrao perfisPadrao;
    @Autowired ObjectMapper json;
    @Autowired AjusteEstoqueService ajustes;
    @Autowired PlatformTransactionManager transacoes;

    UUID loja1;
    UUID loja2;
    String estoquista;
    String gerente;
    String gerente2;
    UUID gerenteId;
    UUID arroz;   // UN
    UUID queijo;  // KG

    @BeforeEach
    void cenario() throws Exception {
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
        estoquista = entrar(criarUsuario(loja1, PerfisPadrao.ESTOQUISTA), loja1);
        String emailGerente = criarUsuario(loja1, PerfisPadrao.GERENTE);
        gerente = entrar(emailGerente, loja1);
        gerenteId = jdbc.queryForObject("select id from usuario where email = ?", UUID.class, emailGerente);
        gerente2 = entrar(criarUsuario(loja2, PerfisPadrao.GERENTE), loja2);
        arroz = novoProduto(loja1, "UN");
        queijo = novoProduto(loja1, "KG");
    }

    // ---------- critério: a aprovação gera um movimento rastreável ----------

    @Test
    void contagemFicaPendenteEAprovacaoGeraMovimentoRastreavel() throws Exception {
        receber(arroz, "10", "r1");
        JsonNode pedido = corpo(registrar(estoquista, loja1, "c1", "CONTAGEM", arroz, "7", "Contagem do corredor 3")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("PENDENTE"))
                .andExpect(jsonPath("$.saldoSistema").value(10)).andExpect(jsonPath("$.quantidadeContada").value(7))
                .andExpect(jsonPath("$.variacao").value(-3))
                .andExpect(jsonPath("$.exigeAlcadaSuperior").value(false))
                .andExpect(jsonPath("$.solicitanteNome").isNotEmpty()));
        String id = pedido.get("id").asText();

        // pedido pendente não mexe no saldo nem no razão
        assertThat(saldo(arroz)).isEqualByComparingTo("10");
        assertThat(movimentosDeAjuste()).isZero();

        corpo(aprovar(gerente, loja1, id).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APROVADO"))
                .andExpect(jsonPath("$.decisorId").value(gerenteId.toString())).andExpect(jsonPath("$.movimentoId").isNotEmpty()));

        assertThat(saldo(arroz)).isEqualByComparingTo("7");
        var mov = jdbc.queryForMap("select * from estoque_movimento where origem_tipo = 'AJUSTE_ESTOQUE' and loja_id = ?", loja1);
        assertThat(mov.get("tipo")).isEqualTo("AJUSTE");
        assertThat((BigDecimal) mov.get("quantidade")).isEqualByComparingTo("-3");
        assertThat(mov.get("origem_id")).isEqualTo(UUID.fromString(id));
        assertThat(mov.get("operador_id")).isEqualTo(gerenteId);
        assertThat(jdbc.queryForObject("select movimento_id from ajuste_estoque where id = ?", UUID.class, UUID.fromString(id)))
                .isEqualTo(mov.get("id"));
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'AJUSTE_ESTOQUE_APROVADO' and alvo_id = ?",
                Integer.class, loja1, id)).isEqualTo(1);
        // o movimento aparece no razão consultável
        mvc.perform(get("/api/v1/lojas/{l}/estoque/movimentos", loja1).param("produtoId", arroz.toString())
                        .header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].tipo").value("AJUSTE"))
                .andExpect(jsonPath("$[0].origemId").value(id));
        assertSaldoIgualASomaDosMovimentos(arroz);
    }

    @Test
    void perdaAprovadaGeraMovimentoDoTipoPerda() throws Exception {
        receber(arroz, "10", "r1");
        String id = registrarOk(estoquista, "p1", "PERDA", arroz, "2", "Embalagem rasgada");
        aprovar(gerente, loja1, id).andExpect(status().isOk());
        assertThat(saldo(arroz)).isEqualByComparingTo("8");
        assertThat(jdbc.queryForObject("select tipo from estoque_movimento where origem_id = ?", String.class, UUID.fromString(id)))
                .isEqualTo("PERDA");
        assertThat(jdbc.queryForObject("select quantidade from estoque_movimento where origem_id = ?", BigDecimal.class, UUID.fromString(id)))
                .isEqualByComparingTo("-2");
    }

    @Test
    void ajustePositivoESegundoPedidoUsamOSaldoDoSeuRegistro() throws Exception {
        receber(queijo, "1.500", "r1");
        String id = registrarOk(estoquista, "a1", "AJUSTE", queijo, "0.250", "Sobra de fracionamento");
        aprovar(gerente, loja1, id).andExpect(status().isOk());
        assertThat(saldo(queijo)).isEqualByComparingTo("1.75");
        assertSaldoIgualASomaDosMovimentos(queijo);
    }

    @Test
    void contagemIgualAoSaldoNaoPrecisaDeAprovacao() throws Exception {
        receber(arroz, "10", "r1");
        String id = corpo(registrar(estoquista, loja1, "c-ok", "CONTAGEM", arroz, "10", "Conferência semanal")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("SEM_DIVERGENCIA"))
                .andExpect(jsonPath("$.variacao").value(0))).get("id").asText();
        aprovar(gerente, loja1, id).andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("AJUSTE_SEM_DIVERGENCIA"));
        assertThat(movimentosDeAjuste()).isZero();
    }

    // ---------- critério: concorrência com vendas ----------

    @Test
    void vendaEntreContagemEAprovacaoNaoEApagadaPeloAjuste() throws Exception {
        receber(arroz, "10", "r1");
        String id = registrarOk(estoquista, "c1", "CONTAGEM", arroz, "7", "Contagem"); // divergência -3
        venda(arroz, "2");                                                              // saldo 8 antes de aprovar
        assertThat(saldo(arroz)).isEqualByComparingTo("8");

        aprovar(gerente, loja1, id).andExpect(status().isOk())
                .andExpect(jsonPath("$.saldoSistema").value(10)).andExpect(jsonPath("$.variacao").value(-3));

        // 10 - 2 (venda) - 3 (divergência) = 5; gravar a contagem como saldo final daria 7 e apagaria a venda
        assertThat(saldo(arroz)).isEqualByComparingTo("5");
        assertSaldoIgualASomaDosMovimentos(arroz);
        assertThat(jdbc.queryForObject("select count(*) from estoque_movimento where loja_id = ? and tipo = 'VENDA'", Integer.class, loja1))
                .isEqualTo(1);
    }

    @Test
    void vendasSimultaneasAAprovacaoNaoPerdemAtualizacao() throws Exception {
        receber(arroz, "100", "r1");
        String id = registrarOk(estoquista, "c1", "CONTAGEM", arroz, "97", "Contagem"); // divergência -3
        int vendas = 30;
        ExecutorService pool = Executors.newFixedThreadPool(10);
        try {
            List<Future<Integer>> futuros = new ArrayList<>();
            for (int i = 0; i < vendas; i++) {
                futuros.add(pool.submit(() -> {
                    venda(arroz, "1");
                    return 200;
                }));
            }
            futuros.add(pool.submit(() -> aprovar(gerente, loja1, id).andReturn().getResponse().getStatus()));
            for (Future<Integer> f : futuros) assertThat(f.get()).isEqualTo(200);
        } finally {
            pool.shutdownNow();
        }
        assertThat(saldo(arroz)).isEqualByComparingTo("67"); // 100 - 30 vendas - 3 de divergência
        assertSaldoIgualASomaDosMovimentos(arroz);
        assertThat(movimentosDeAjuste()).isEqualTo(1);
    }

    @Test
    void aprovacoesSimultaneasDoMesmoAjusteGeramUmUnicoMovimento() throws Exception {
        receber(arroz, "10", "r1");
        String id = registrarOk(estoquista, "c1", "CONTAGEM", arroz, "6", "Contagem");
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Integer>> futuros = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                Callable<Integer> c = () -> aprovar(gerente, loja1, id).andReturn().getResponse().getStatus();
                futuros.add(pool.submit(c));
            }
            for (Future<Integer> f : futuros) assertThat(f.get()).isEqualTo(200);
        } finally {
            pool.shutdownNow();
        }
        assertThat(saldo(arroz)).isEqualByComparingTo("6");
        assertThat(movimentosDeAjuste()).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'AJUSTE_ESTOQUE_APROVADO'",
                Integer.class, loja1)).isEqualTo(1);
    }

    @Test
    void aprovarERejeitarSimultaneosTerminamEmUmaUnicaDecisao() throws Exception {
        receber(arroz, "10", "r1");
        String id = registrarOk(estoquista, "c1", "CONTAGEM", arroz, "6", "Contagem");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> a = pool.submit(() -> aprovar(gerente, loja1, id).andReturn().getResponse().getStatus());
            Future<Integer> r = pool.submit(() -> rejeitar(gerente, loja1, id, "Contagem duvidosa").andReturn().getResponse().getStatus());
            assertThat(List.of(a.get(), r.get())).containsExactlyInAnyOrder(200, 409);
        } finally {
            pool.shutdownNow();
        }
        String statusFinal = jdbc.queryForObject("select status from ajuste_estoque where id = ?", String.class, UUID.fromString(id));
        assertThat(movimentosDeAjuste()).isEqualTo(statusFinal.equals("APROVADO") ? 1 : 0);
        assertThat(saldo(arroz)).isEqualByComparingTo(statusFinal.equals("APROVADO") ? "6" : "10");
    }

    @Test
    void doisPedidosSobreOMesmoProdutoSomamAsDuasVariacoes() throws Exception {
        receber(arroz, "10", "r1");
        String a = registrarOk(estoquista, "c1", "CONTAGEM", arroz, "8", "Contagem A"); // -2
        String b = registrarOk(estoquista, "c2", "PERDA", arroz, "1", "Quebra");        // -1
        aprovar(gerente, loja1, a).andExpect(status().isOk());
        aprovar(gerente, loja1, b).andExpect(status().isOk());
        assertThat(saldo(arroz)).isEqualByComparingTo("7");
        assertSaldoIgualASomaDosMovimentos(arroz);
    }

    @Test
    void ajusteQueDeixariaSaldoNegativoEAprovadoPelaPoliticaDoPiloto() throws Exception {
        receber(arroz, "5", "r1");
        String id = registrarOk(estoquista, "c1", "CONTAGEM", arroz, "0", "Prateleira vazia"); // -5
        venda(arroz, "3");                                                                      // saldo 2
        aprovar(gerente, loja1, id).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APROVADO"));
        assertThat(saldo(arroz)).isEqualByComparingTo("-3");
        assertThat(movimentosDeAjuste()).isEqualTo(1);
        assertSaldoIgualASomaDosMovimentos(arroz);
    }

    @Test
    void comSaldoNegativoDesligadoOAjusteEBarradoESegueAprovavelDepois() throws Exception {
        boolean original = (boolean) org.springframework.test.util.ReflectionTestUtils.getField(ajustes, "permitirSaldoNegativo");
        org.springframework.test.util.ReflectionTestUtils.setField(ajustes, "permitirSaldoNegativo", false);
        try {
            receber(arroz, "5", "r1");
            String id = registrarOk(estoquista, "c1", "CONTAGEM", arroz, "0", "Prateleira vazia"); // -5
            venda(arroz, "3");                                                                      // saldo 2
            aprovar(gerente, loja1, id).andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("SALDO_INSUFICIENTE"));
            assertThat(saldo(arroz)).isEqualByComparingTo("2");
            assertThat(movimentosDeAjuste()).isZero();
            assertThat(jdbc.queryForObject("select status from ajuste_estoque where id = ?", String.class, UUID.fromString(id)))
                    .isEqualTo("PENDENTE");
            receber(arroz, "3", "r2"); // chegou mercadoria: saldo 5, agora cabe a divergência
            aprovar(gerente, loja1, id).andExpect(status().isOk());
            assertThat(saldo(arroz)).isZero();
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(ajustes, "permitirSaldoNegativo", original);
        }
    }

    // ---------- decisão ----------

    @Test
    void rejeicaoExigeMotivoENaoAlteraSaldo() throws Exception {
        receber(arroz, "10", "r1");
        String id = registrarOk(estoquista, "c1", "CONTAGEM", arroz, "6", "Contagem");
        rejeitar(gerente, loja1, id, " ").andExpect(status().isBadRequest());
        rejeitar(gerente, loja1, id, "Recontar corredor").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJEITADO")).andExpect(jsonPath("$.decisaoMotivo").value("Recontar corredor"))
                .andExpect(jsonPath("$.movimentoId").doesNotExist());
        assertThat(saldo(arroz)).isEqualByComparingTo("10");
        assertThat(movimentosDeAjuste()).isZero();
        // decidido, não volta atrás
        aprovar(gerente, loja1, id).andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("AJUSTE_JA_REJEITADO"));
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'AJUSTE_ESTOQUE_REJEITADO'",
                Integer.class, loja1)).isEqualTo(1);
    }

    @Test
    void aprovadoNaoPodeSerRejeitadoEReenvioDaAprovacaoNaoDuplica() throws Exception {
        receber(arroz, "10", "r1");
        String id = registrarOk(estoquista, "c1", "CONTAGEM", arroz, "6", "Contagem");
        aprovar(gerente, loja1, id).andExpect(status().isOk());
        aprovar(gerente, loja1, id).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APROVADO"));
        rejeitar(gerente, loja1, id, "Mudei de ideia").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("AJUSTE_JA_APROVADO"));
        assertThat(saldo(arroz)).isEqualByComparingTo("6");
        assertThat(movimentosDeAjuste()).isEqualTo(1);
    }

    // ---------- registro idempotente (fila offline) ----------

    @Test
    void reenvioDoMesmoPedidoDevolveOOriginalSemDuplicar() throws Exception {
        receber(arroz, "10", "r1");
        JsonNode primeiro = corpo(registrar(estoquista, loja1, "c-dup", "CONTAGEM", arroz, "7", "Contagem").andExpect(status().isCreated()));
        receber(arroz, "5", "r2"); // o saldo mudou; o reenvio não recalcula a divergência do original
        JsonNode segundo = corpo(registrar(estoquista, loja1, "c-dup", "CONTAGEM", arroz, "7", "Contagem").andExpect(status().isOk()));
        assertThat(segundo.get("id").asText()).isEqualTo(primeiro.get("id").asText());
        assertThat(segundo.get("variacao").asInt()).isEqualTo(-3);
        assertThat(jdbc.queryForObject("select count(*) from ajuste_estoque where loja_id = ?", Integer.class, loja1)).isEqualTo(1);
        registrar(estoquista, loja1, "c-dup", "CONTAGEM", arroz, "8", "Contagem")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("CHAVE_OPERACAO_REUTILIZADA"));
    }

    @Test
    void registrosSimultaneosComAMesmaChaveGeramUmUnicoPedido() throws Exception {
        receber(arroz, "10", "r1");
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Integer>> futuros = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                Callable<Integer> c = () -> registrar(estoquista, loja1, "c-corrida", "CONTAGEM", arroz, "7", "Contagem")
                        .andReturn().getResponse().getStatus();
                futuros.add(pool.submit(c));
            }
            int criados = 0;
            for (Future<Integer> f : futuros) {
                int s = f.get();
                assertThat(s).isIn(200, 201);
                if (s == 201) criados++;
            }
            assertThat(criados).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("select count(*) from ajuste_estoque where loja_id = ?", Integer.class, loja1)).isEqualTo(1);
    }

    // ---------- validações ----------

    @Test
    void recusaPedidosInvalidos() throws Exception {
        receber(arroz, "10", "r1");
        registrar(estoquista, loja1, "v1", "CONTAGEM", arroz, "5", "  ").andExpect(status().isBadRequest());
        registrar(estoquista, loja1, "v2", "CONTAGEM", arroz, "5", "ab").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("MOTIVO_INVALIDO"));
        registrar(estoquista, loja1, "v3", "CONTAGEM", arroz, "-1", "Contagem").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("QUANTIDADE_INVALIDA"));
        registrar(estoquista, loja1, "v4", "PERDA", arroz, "0", "Quebra").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("QUANTIDADE_INVALIDA"));
        registrar(estoquista, loja1, "v5", "PERDA", arroz, "-1", "Quebra").andExpect(status().isBadRequest());
        registrar(estoquista, loja1, "v6", "AJUSTE", arroz, "0", "Acerto").andExpect(status().isBadRequest());
        registrar(estoquista, loja1, "v7", "CONTAGEM", arroz, "1.5", "Contagem").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("QUANTIDADE_INVALIDA"));
        registrar(estoquista, loja1, "v8", "CONTAGEM", queijo, "1.2345", "Contagem").andExpect(status().isBadRequest());
        registrar(estoquista, loja1, "v9", "OUTRO", arroz, "1", "Contagem").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("TIPO_INVALIDO"));
        registrar(estoquista, loja1, "v10", "CONTAGEM", UUID.randomUUID(), "1", "Contagem").andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("select count(*) from ajuste_estoque where loja_id = ?", Integer.class, loja1)).isZero();
    }

    @Test
    void contagemDeProdutoSemMovimentoUsaSaldoZero() throws Exception {
        registrar(estoquista, loja1, "c1", "CONTAGEM", queijo, "2.500", "Contagem inicial")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.saldoSistema").value(0))
                .andExpect(jsonPath("$.variacao").value(2.5));
    }

    // ---------- loja e permissão ----------

    @Test
    void ajusteAcimaDaAlcadaSaiMarcadoEExigeAlcadaSuperiorParaAprovar() throws Exception {
        jdbc.update("""
                insert into loja_politica (loja_id, versao, desconto_limite_percentual, sangria_limite, ajuste_limite,
                                           fiado_prazo_dias, exigir_terminal_cadastrado, atualizada_por)
                values (?, 1, 10, 100, 0.01, 15, false, ?)
                """, loja1, gerenteId);
        receber(arroz, "10", "r1");
        JsonNode pedido = corpo(registrar(estoquista, loja1, "c1", "CONTAGEM", arroz, "7", "Contagem do corredor 3")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.exigeAlcadaSuperior").value(true)));
        String id = pedido.get("id").asText();
        aprovar(gerente, loja1, id).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("ALCADA_SUPERIOR_NECESSARIA"));
        assertThat(saldo(arroz)).isEqualByComparingTo("10");
    }

    @Test
    void estoquistaRegistraMasNaoAprovaNemRejeita() throws Exception {
        receber(arroz, "10", "r1");
        String id = registrarOk(estoquista, "c1", "CONTAGEM", arroz, "6", "Contagem");
        aprovar(estoquista, loja1, id).andExpect(status().isForbidden());
        rejeitar(estoquista, loja1, id, "Quero rejeitar").andExpect(status().isForbidden());
        assertThat(saldo(arroz)).isEqualByComparingTo("10");
        mvc.perform(get("/api/v1/lojas/{l}/estoque/ajustes", loja1).header("Authorization", "Bearer " + estoquista))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)));
    }

    @Test
    void operadorDeCaixaNaoRegistraNemConsulta() throws Exception {
        String caixa = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        registrar(caixa, loja1, "c1", "CONTAGEM", arroz, "6", "Contagem").andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/estoque/ajustes", loja1).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/lojas/{l}/estoque/ajustes", loja1).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void ajusteNaoCruzaLojas() throws Exception {
        receber(arroz, "10", "r1");
        String id = registrarOk(estoquista, "c1", "CONTAGEM", arroz, "6", "Contagem");
        // gerente da loja 2 não age na loja 1 nem enxerga o pedido pela própria loja
        aprovar(gerente2, loja1, id).andExpect(status().isForbidden());
        aprovar(gerente2, loja2, id).andExpect(status().isNotFound());
        rejeitar(gerente2, loja2, id, "Tentativa").andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/lojas/{l}/estoque/ajustes/{a}", loja2, id).header("Authorization", "Bearer " + gerente2))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/lojas/{l}/estoque/ajustes", loja2).header("Authorization", "Bearer " + gerente2))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
        // produto da loja 1 por usuário da loja 2
        registrar(gerente2, loja2, "x1", "CONTAGEM", arroz, "1", "Contagem").andExpect(status().isNotFound());
        assertThat(saldo(arroz)).isEqualByComparingTo("10");
    }

    @Test
    void listaFiltraPorStatusEProduto() throws Exception {
        receber(arroz, "10", "r1");
        receber(queijo, "5", "r2");
        String a = registrarOk(estoquista, "c1", "CONTAGEM", arroz, "6", "Contagem");
        registrarOk(estoquista, "c2", "PERDA", queijo, "1", "Quebra");
        aprovar(gerente, loja1, a).andExpect(status().isOk());
        mvc.perform(get("/api/v1/lojas/{l}/estoque/ajustes", loja1).param("status", "PENDENTE").header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$", hasSize(1))).andExpect(jsonPath("$[0].tipo").value("PERDA"))
                .andExpect(jsonPath("$[0].saldoAtual").value(5));
        mvc.perform(get("/api/v1/lojas/{l}/estoque/ajustes", loja1).param("produtoId", arroz.toString()).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$", hasSize(1))).andExpect(jsonPath("$[0].status").value("APROVADO"));
        mvc.perform(get("/api/v1/lojas/{l}/estoque/ajustes", loja1).param("status", "XPTO").header("Authorization", "Bearer " + gerente))
                .andExpect(status().isBadRequest());
    }

    // ---------- rastreabilidade imutável ----------

    @Test
    void pedidosDecididosEMovimentosSaoImutaveis() throws Exception {
        receber(arroz, "10", "r1");
        String id = registrarOk(estoquista, "c1", "CONTAGEM", arroz, "6", "Contagem");
        UUID uuid = UUID.fromString(id);
        assertThatThrownBy(() -> jdbc.update("update ajuste_estoque set motivo = 'Outro motivo' where id = ?", uuid))
                .hasMessageContaining("não podem ser alterados");
        assertThatThrownBy(() -> jdbc.update("delete from ajuste_estoque where id = ?", uuid)).hasMessageContaining("imutável");
        aprovar(gerente, loja1, id).andExpect(status().isOk());
        assertThatThrownBy(() -> jdbc.update("update ajuste_estoque set status = 'REJEITADO' where id = ?", uuid))
                .hasMessageContaining("imutável");
        assertThatThrownBy(() -> jdbc.update("delete from estoque_movimento where origem_id = ?", uuid)).hasMessageContaining("imutável");
    }

    // ---------- segregação: quem pediu não aprova (decisão padrão da loja) ----------

    @Test
    void quemPediuNaoAprovaOProprioAjusteSalvoComAlcadaSuperiorEFicaAuditado() throws Exception {
        receber(arroz, "10", "r-seg");
        String idGerente = registrar(gerente, loja1, "seg-1", "CONTAGEM", arroz, "8", "Contagem do gerente")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");

        // o gerente não aprova o que ele mesmo pediu; nada muda no saldo
        aprovar(gerente, loja1, idGerente).andExpect(status().isForbidden()).andExpect(jsonPath("$.codigo").value("APROVACAO_PROPRIA_PROIBIDA"));
        assertThat(saldo(arroz)).isEqualByComparingTo("10");
        assertThat(movimentosDeAjuste()).isZero();

        // outra pessoa com permissão de aprovar decide normalmente
        String outroGerente = entrar(criarUsuario(loja1, PerfisPadrao.GERENTE), loja1);
        aprovar(outroGerente, loja1, idGerente).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APROVADO"));
        assertThat(saldo(arroz)).isEqualByComparingTo("8");

        // com alçada superior (administrador) a autoaprovação é permitida e deixa marca na auditoria
        String admin = entrar(criarUsuario(loja1, PerfisPadrao.ADMINISTRADOR), loja1);
        String idAdmin = registrar(admin, loja1, "seg-2", "CONTAGEM", arroz, "6", "Contagem do dono")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString().replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        aprovar(admin, loja1, idAdmin).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APROVADO"));
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'AJUSTE_ESTOQUE_APROVADO' "
                + "and detalhe like '%autoaprovado=true%'", Integer.class, loja1)).isEqualTo(1);
    }

    // ---------- apoio ----------

    ResultActions registrar(String token, UUID loja, String chave, String tipo, UUID produto, String quantidade, String motivo) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"tipo\":\"" + tipo + "\",\"produtoId\":\"" + produto
                + "\",\"quantidade\":" + quantidade + ",\"motivo\":\"" + motivo + "\"}";
        return mvc.perform(post("/api/v1/lojas/{l}/estoque/ajustes", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    String registrarOk(String token, String chave, String tipo, UUID produto, String quantidade, String motivo) throws Exception {
        return corpo(registrar(token, loja1, chave, tipo, produto, quantidade, motivo).andExpect(status().isCreated())).get("id").asText();
    }

    ResultActions aprovar(String token, UUID loja, String id) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/estoque/ajustes/{a}/aprovar", loja, id).header("Authorization", "Bearer " + token));
    }

    ResultActions rejeitar(String token, UUID loja, String id, String motivo) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/estoque/ajustes/{a}/rejeitar", loja, id).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"motivo\":\"" + motivo + "\"}"));
    }

    /** Entrada pelo recebimento real (EST-01), com a chave informada. */
    void receber(UUID produto, String quantidade, String chave) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"itens\":[{\"produtoId\":\"" + produto
                + "\",\"quantidade\":" + quantidade + ",\"custoUnitario\":4}]}";
        mvc.perform(post("/api/v1/lojas/{l}/estoque/recebimentos", loja1).header("Authorization", "Bearer " + estoquista)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isCreated());
    }

    /**
     * Venda simulada com o mesmo contrato que o PDV seguirá: trava a linha do saldo, lança o movimento VENDA e
     * baixa o saldo na mesma transação. O módulo de vendas ainda não existe; este é o ponto de concorrência real.
     */
    void venda(UUID produto, String quantidade) {
        new TransactionTemplate(transacoes).executeWithoutResult(s -> {
            jdbc.queryForObject("select quantidade from estoque_saldo where produto_id = ? for update", BigDecimal.class, produto);
            jdbc.update("""
                    insert into estoque_movimento (id, loja_id, produto_id, tipo, quantidade, origem_tipo, origem_id, operador_id)
                    values (?, ?, ?, 'VENDA', ?, 'VENDA_ITEM', ?, ?)
                    """, UUID.randomUUID(), loja1, produto, new BigDecimal(quantidade).negate(), UUID.randomUUID(), gerenteId);
            jdbc.update("update estoque_saldo set quantidade = quantidade - ?, atualizado_em = now() where produto_id = ?",
                    new BigDecimal(quantidade), produto);
        });
    }

    int movimentosDeAjuste() {
        return jdbc.queryForObject("select count(*) from estoque_movimento where loja_id = ? and origem_tipo = 'AJUSTE_ESTOQUE'",
                Integer.class, loja1);
    }

    void assertSaldoIgualASomaDosMovimentos(UUID produto) throws Exception {
        BigDecimal soma = jdbc.queryForObject("select coalesce(sum(quantidade), 0) from estoque_movimento where produto_id = ?",
                BigDecimal.class, produto);
        assertThat(saldo(produto)).isEqualByComparingTo(soma);
    }

    BigDecimal saldo(UUID produto) throws Exception {
        JsonNode s = corpo(mvc.perform(get("/api/v1/lojas/{l}/estoque/saldos/{p}", loja1, produto)
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        return new BigDecimal(s.get("quantidade").asText());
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
