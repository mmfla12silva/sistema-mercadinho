package br.com.mercadinho.api.venda;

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
@org.springframework.context.annotation.Import(VendaIntegracaoTest.ContagemDeConsultas.class)
class VendaIntegracaoTest {

    /** Conta os comandos preparados no banco, para a listagem não voltar a consultar venda por venda. */
    @org.springframework.boot.test.context.TestConfiguration
    static class ContagemDeConsultas {
        static final java.util.concurrent.atomic.AtomicInteger CONSULTAS = new java.util.concurrent.atomic.AtomicInteger();

        @org.springframework.context.annotation.Bean
        static org.springframework.beans.factory.config.BeanPostProcessor contarConsultas() {
            return new org.springframework.beans.factory.config.BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String nome) {
                    if (!(bean instanceof javax.sql.DataSource origem)) {
                        return bean;
                    }
                    return new org.springframework.jdbc.datasource.DelegatingDataSource(origem) {
                        @Override
                        public java.sql.Connection getConnection() throws java.sql.SQLException {
                            java.sql.Connection conexao = super.getConnection();
                            return (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(
                                    getClass().getClassLoader(), new Class<?>[] {java.sql.Connection.class}, (p, m, args) -> {
                                        if (m.getName().equals("prepareStatement")) {
                                            CONSULTAS.incrementAndGet();
                                        }
                                        try {
                                            return m.invoke(conexao, args);
                                        } catch (java.lang.reflect.InvocationTargetException e) {
                                            throw e.getCause();
                                        }
                                    });
                        }
                    };
                }
            };
        }
    }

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
    String estoquistaEmail;
    String outraLojaGerenteEmail;
    @Autowired VendaService vendaService;
    String estoquista;
    String outraLoja;
    String turno;
    UUID arroz;   // UN, R$ 10,00, saldo 10
    UUID queijo;  // KG, R$ 40,00, saldo 5

    @BeforeEach
    void cenario() throws Exception {
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
        caixa = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        gerenteEmail = criarUsuario(loja1, PerfisPadrao.GERENTE);
        gerente = entrar(gerenteEmail, loja1);
        outraLojaGerenteEmail = criarUsuario(loja2, PerfisPadrao.GERENTE);
        estoquistaEmail = criarUsuario(loja1, PerfisPadrao.ESTOQUISTA);
        estoquista = entrar(estoquistaEmail, loja1);
        outraLoja = entrar(criarUsuario(loja2, PerfisPadrao.OPERADOR_CAIXA), loja2);
        arroz = novoProduto(loja1, "UN", "10.00", "10");
        queijo = novoProduto(loja1, "KG", "40.00", "5");
        turno = abrirTurno(caixa, loja1, "PDV-1", "100.00");
    }

    // ---------- caminho principal ----------

    @Test
    void vendaMistaGravaTudoJuntoComTrocoBaixaDeEstoqueELancamentoNoCaixa() throws Exception {
        // 2 arroz (20,00) + 0,5 kg de queijo (20,00) com R$ 5,00 de desconto = 35,00; Pix 20,00 + dinheiro 20,00 (troco 5,00)
        // o operador não aprova desconto: a API recusa
        vender(caixa, "v-1", turno, "[" + item(arroz, "2", null, "10.00") + "," + item(queijo, "0.5", "5.00", null) + "]",
                "[" + pagamento("PIX", "20.00", "TX-123") + "," + pagamento("DINHEIRO", "20.00", null) + "]")
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.codigo").value("DESCONTO_NAO_AUTORIZADO"));
        assertThat(contagem("venda")).isZero();

        // o gerente (pode aprovar desconto) vende no próprio turno
        String turnoGerente = abrirTurno(gerente, loja1, "PDV-2", "50.00");
        JsonNode v = corpo(vender(gerente, "v-2", turnoGerente,
                "[" + item(arroz, "2", null, "10.00") + "," + item(queijo, "0.5", "5.00", null) + "]",
                "[" + pagamento("PIX", "20.00", "TX-123") + "," + pagamento("DINHEIRO", "20.00", null) + "]")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.numero").value(1))
                .andExpect(jsonPath("$.subtotal").value(40.00))
                .andExpect(jsonPath("$.descontoTotal").value(5.00))
                .andExpect(jsonPath("$.total").value(35.00))
                .andExpect(jsonPath("$.totalPago").value(40.00))
                .andExpect(jsonPath("$.troco").value(5.00)));
        assertThat(v.get("itens")).hasSize(2);
        assertThat(v.get("pagamentos")).hasSize(2);

        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("8");
        assertThat(saldoEstoque(queijo)).isEqualByComparingTo("4.5");
        assertThat(jdbc.queryForObject("select count(*) from estoque_movimento where tipo = 'VENDA' and quantidade < 0 and loja_id = ?",
                Integer.class, loja1)).isEqualTo(2);
        // numerário do turno: fundo 50 + (dinheiro 20 - troco 5) = 65; o Pix não entra no caixa físico
        assertThat(jdbc.queryForObject("select valor from caixa_movimento where tipo = 'VENDA' and turno_id = ?::uuid", BigDecimal.class,
                turnoGerente)).isEqualByComparingTo("15.00");
        mvc.perform(get("/api/v1/lojas/{l}/caixa/turnos/{t}", loja1, turnoGerente).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.saldo").value(65.00));
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'VENDA_CONCLUIDA'", Integer.class, loja1))
                .isEqualTo(1);
    }

    @Test
    void vendaPagaSoNoCartaoNaoMexeNoNumerario() throws Exception {
        vender(caixa, "v-cartao", turno, "[" + item(arroz, "1", null, null) + "]",
                "[" + pagamento("CARTAO_CREDITO", "10.00", "NSU-1") + "]").andExpect(status().isCreated())
                .andExpect(jsonPath("$.troco").value(0));
        assertThat(jdbc.queryForObject("select count(*) from caixa_movimento where tipo = 'VENDA' and loja_id = ?", Integer.class, loja1)).isZero();
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("9");
    }

    @Test
    void precoEQuantidadeSaoValidadosENumeroDoComprovanteEhSequencial() throws Exception {
        vender(caixa, "p-1", turno, "[" + item(arroz, "1.5", null, null) + "]", "[" + pagamento("DINHEIRO", "20.00", null) + "]")
                .andExpect(status().isBadRequest()); // UN só aceita inteiro
        vender(caixa, "p-2", turno, "[" + item(arroz, "1", null, "9.00") + "]", "[" + pagamento("DINHEIRO", "10.00", null) + "]")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("PRECO_ALTERADO"));
        vender(caixa, "p-3", turno, "[" + item(arroz, "1", null, "10.00") + "]", "[" + pagamento("DINHEIRO", "9.99", null) + "]")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("PAGAMENTO_INSUFICIENTE"));
        vender(caixa, "p-4", turno, "[" + item(arroz, "1", null, null) + "]", "[" + pagamento("PIX", "11.00", "TX-9") + "]")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("PAGAMENTO_EXCEDE_TOTAL"));
        vender(caixa, "p-5", turno, "[" + item(arroz, "1", null, null) + "]", "[" + pagamento("PIX", "10.00", null) + "]")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("REFERENCIA_INVALIDA"));
        vender(caixa, "ok-1", turno, "[" + item(arroz, "1", null, null) + "]", "[" + pagamento("DINHEIRO", "10.00", null) + "]")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.numero").value(1));
        vender(caixa, "ok-2", turno, "[" + item(arroz, "1", null, null) + "]", "[" + pagamento("DINHEIRO", "10.00", null) + "]")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.numero").value(2));
        // as tentativas recusadas não deixaram numeração nem estoque pendurados
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("8");
    }

    @Test
    void precoDaVendaFicaPreservadoDepoisDeAlteracaoNoCatalogo() throws Exception {
        JsonNode v = corpo(vender(caixa, "hist-1", turno, "[" + item(arroz, "1", null, null) + "]",
                "[" + pagamento("DINHEIRO", "10.00", null) + "]").andExpect(status().isCreated()));
        jdbc.update("update produto set preco_atual = 99.00, descricao = 'Renomeado' where id = ?", arroz);
        JsonNode lida = corpo(mvc.perform(get("/api/v1/lojas/{l}/vendas/{v}", loja1, v.get("id").asText())
                .header("Authorization", "Bearer " + caixa)).andExpect(status().isOk()));
        assertThat(lida.get("itens").get(0).get("precoUnitario").decimalValue()).isEqualByComparingTo("10.00");
        assertThat(lida.get("itens").get(0).get("descricao").asText()).startsWith("Produto ");
    }

    // ---------- atomicidade e reenvio ----------

    @Test
    void falhaNoMeioDaVendaDesfazTudo() throws Exception {
        // a falha vem no último passo (a mesma transação de Pix informada duas vezes): estoque, caixa, venda e
        // numeração já gravados dentro da transação precisam voltar
        vender(caixa, "atom-1", turno, "[" + item(arroz, "2", null, null) + "]",
                "[" + pagamento("PIX", "5.00", "TX-REPETIDA") + "," + pagamento("PIX", "5.00", "TX-REPETIDA") + ","
                        + pagamento("DINHEIRO", "10.00", null) + "]").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("REFERENCIA_PAGAMENTO_JA_REGISTRADA"));
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("10");
        assertThat(saldoEstoque(queijo)).isEqualByComparingTo("5");
        assertThat(contagem("venda")).isZero();
        assertThat(contagem("venda_item")).isZero();
        assertThat(contagem("venda_pagamento")).isZero();
        assertThat(jdbc.queryForObject("select count(*) from caixa_movimento where tipo = 'VENDA' and loja_id = ?", Integer.class, loja1)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from estoque_movimento where tipo = 'VENDA' and loja_id = ?", Integer.class, loja1)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from venda_contador where loja_id = ?", Integer.class, loja1)).isZero();
        // depois da falha a mesma chave pode ser usada com um carrinho válido
        vender(caixa, "atom-1", turno, "[" + item(arroz, "2", null, null) + "]", "[" + pagamento("DINHEIRO", "20.00", null) + "]")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.numero").value(1));
    }

    @Test
    void reenvioDevolveAMesmaVendaSemNovaBaixaNemLancamento() throws Exception {
        String itens = "[" + item(arroz, "3", null, null) + "]";
        String pagamentos = "[" + pagamento("DINHEIRO", "50.00", null) + "]";
        JsonNode primeira = corpo(vender(caixa, "dup-1", turno, itens, pagamentos).andExpect(status().isCreated())
                .andExpect(jsonPath("$.troco").value(20.00)));
        JsonNode segunda = corpo(vender(caixa, "dup-1", turno, itens, pagamentos).andExpect(status().isOk()));
        assertThat(segunda.get("id").asText()).isEqualTo(primeira.get("id").asText());
        assertThat(segunda.get("numero").asLong()).isEqualTo(primeira.get("numero").asLong());
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("7");
        assertThat(contagem("venda")).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from caixa_movimento where tipo = 'VENDA' and loja_id = ?", Integer.class, loja1)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from auditoria where acao = 'VENDA_CONCLUIDA' and loja_id = ?", Integer.class, loja1)).isEqualTo(1);
    }

    @Test
    void reenvioDepoisDoFechamentoDoTurnoAindaDevolveAVendaOriginal() throws Exception {
        String itens = "[" + item(arroz, "1", null, null) + "]";
        String pagamentos = "[" + pagamento("DINHEIRO", "10.00", null) + "]";
        corpo(vender(caixa, "fecha-1", turno, itens, pagamentos).andExpect(status().isCreated()));
        jdbc.update("update turno_caixa set status = 'FECHADO', fechado_em = now() where id = ?::uuid", turno);
        vender(caixa, "fecha-1", turno, itens, pagamentos).andExpect(status().isOk());
        vender(caixa, "fecha-2", turno, itens, pagamentos).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("TURNO_FECHADO"));
    }

    @Test
    void mesmaChaveComOutroConteudoEhRecusada() throws Exception {
        vender(caixa, "chave-1", turno, "[" + item(arroz, "1", null, null) + "]", "[" + pagamento("DINHEIRO", "10.00", null) + "]")
                .andExpect(status().isCreated());
        vender(caixa, "chave-1", turno, "[" + item(arroz, "2", null, null) + "]", "[" + pagamento("DINHEIRO", "20.00", null) + "]")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("CHAVE_OPERACAO_REUTILIZADA"));
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("9");
    }

    @Test
    void reenviosSimultaneosDaMesmaVendaGravamUmaSo() throws Exception {
        int n = 6;
        String itens = "[" + item(arroz, "1", null, null) + "]";
        String pagamentos = "[" + pagamento("DINHEIRO", "10.00", null) + "]";
        List<Integer> codigos = emParalelo(n, i -> vender(caixa, "corrida-1", turno, itens, pagamentos).andReturn().getResponse().getStatus());
        assertThat(codigos.stream().filter(s -> s == 201).count()).isEqualTo(1);
        assertThat(codigos.stream().filter(s -> s == 200).count()).isEqualTo(n - 1);
        assertThat(contagem("venda")).isEqualTo(1);
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("9");
        assertThat(jdbc.queryForObject("select count(*) from caixa_movimento where tipo = 'VENDA' and loja_id = ?", Integer.class, loja1)).isEqualTo(1);
    }

    // ---------- última unidade e saldo negativo ----------

    @Test
    void politicaDoPilotoPermiteVenderAlemDoSaldoERegistraSaldoNegativo() throws Exception {
        vender(caixa, "neg-1", turno, "[" + item(arroz, "12", null, null) + "]", "[" + pagamento("DINHEIRO", "120.00", null) + "]")
                .andExpect(status().isCreated());
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("-2");
        UUID semSaldo = novoProduto(loja1, "UN", "3.00", null); // sem linha de saldo
        vender(caixa, "neg-2", turno, "[" + item(semSaldo, "1", null, null) + "]", "[" + pagamento("DINHEIRO", "3.00", null) + "]")
                .andExpect(status().isCreated());
        assertThat(saldoEstoque(semSaldo)).isEqualByComparingTo("-1");
    }

    @Test
    void vendasSimultaneasDaUltimaUnidadeNaoPerdemBaixaComSaldoNegativoPermitido() throws Exception {
        UUID ultimo = novoProduto(loja1, "UN", "7.00", "1");
        List<String> tokens = new ArrayList<>();
        List<String> turnos = new ArrayList<>();
        int n = 5;
        for (int i = 0; i < n; i++) {
            String t = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
            tokens.add(t);
            turnos.add(abrirTurno(t, loja1, "CX-" + i, "0"));
        }
        List<Integer> codigos = emParalelo(n, i -> vender(tokens.get(i), "ultima-" + i, turnos.get(i),
                "[" + item(ultimo, "1", null, null) + "]", "[" + pagamento("DINHEIRO", "7.00", null) + "]")
                .andReturn().getResponse().getStatus());
        assertThat(codigos).allMatch(s -> s == 201);
        assertThat(saldoEstoque(ultimo)).isEqualByComparingTo("-4"); // nenhuma baixa se perde
        assertThat(jdbc.queryForObject("select count(*) from estoque_movimento where produto_id = ? and tipo = 'VENDA'", Integer.class, ultimo))
                .isEqualTo(n);
    }

    @Test
    void comSaldoNegativoDesligadoVendasSimultaneasDaUltimaUnidadeVendemSoUmaVez() throws Exception {
        comPoliticaDeSaldoNegativo(false, () -> {
            UUID ultimo = novoProduto(loja1, "UN", "7.00", "1");
            List<String> tokens = new ArrayList<>();
            List<String> turnos = new ArrayList<>();
            int n = 5;
            for (int i = 0; i < n; i++) {
                String t = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
                tokens.add(t);
                turnos.add(abrirTurno(t, loja1, "CX-" + i, "0"));
            }
            List<Integer> codigos = emParalelo(n, i -> vender(tokens.get(i), "ultima-" + i, turnos.get(i),
                    "[" + item(ultimo, "1", null, null) + "]", "[" + pagamento("DINHEIRO", "7.00", null) + "]")
                    .andReturn().getResponse().getStatus());
            assertThat(codigos.stream().filter(s -> s == 201).count()).isEqualTo(1);
            assertThat(codigos.stream().filter(s -> s == 409).count()).isEqualTo(n - 1);
            assertThat(saldoEstoque(ultimo)).isEqualByComparingTo("0");
            assertThat(jdbc.queryForObject("select count(*) from estoque_movimento where produto_id = ? and tipo = 'VENDA'", Integer.class, ultimo))
                    .isEqualTo(1);
            assertThat(jdbc.queryForObject("select count(*) from caixa_movimento where tipo = 'VENDA' and loja_id = ?", Integer.class, loja1)).isEqualTo(1);
        });
    }

    @Test
    void comSaldoNegativoDesligadoProdutoSemSaldoEFalhaDoSegundoItemDesfazemTudo() throws Exception {
        comPoliticaDeSaldoNegativo(false, () -> {
            UUID semSaldo = novoProduto(loja1, "UN", "3.00", null);
            vender(caixa, "sem-1", turno, "[" + item(semSaldo, "1", null, null) + "]", "[" + pagamento("DINHEIRO", "3.00", null) + "]")
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("ESTOQUE_INSUFICIENTE"));
            vender(caixa, "sem-2", turno, "[" + item(arroz, "2", null, null) + "," + item(queijo, "6", null, null) + "]",
                    "[" + pagamento("DINHEIRO", "500.00", null) + "]").andExpect(status().isConflict());
            assertThat(saldoEstoque(arroz)).isEqualByComparingTo("10");
            assertThat(saldoEstoque(queijo)).isEqualByComparingTo("5");
            assertThat(contagem("venda")).isZero();
            assertThat(jdbc.queryForObject("select count(*) from caixa_movimento where tipo = 'VENDA' and loja_id = ?", Integer.class, loja1)).isZero();
        });
    }

    // ---------- aprovação de desconto ----------

    @Test
    void operadorSemPermissaoPrecisaDaAprovacaoDoGerenteQueFicaRegistrada() throws Exception {
        String itens = "[" + item(arroz, "2", "5.00", null) + "]";
        String pagamentos = "[" + pagamento("DINHEIRO", "15.00", null) + "]";
        vender(caixa, "desc-0", turno, itens, pagamentos).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("DESCONTO_NAO_AUTORIZADO"));
        vender(caixa, "desc-1", turno, itens, pagamentos, aprovacao(gerenteEmail, "senha-errada")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("APROVACAO_INVALIDA"));
        vender(caixa, "desc-2", turno, itens, pagamentos, aprovacao(estoquistaEmail, SENHA)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("APROVACAO_INVALIDA"));
        vender(caixa, "desc-3", turno, itens, pagamentos, aprovacao(outraLojaGerenteEmail, SENHA)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("APROVACAO_INVALIDA"));
        assertThat(contagem("venda")).isZero();
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("10");

        JsonNode v = corpo(vender(caixa, "desc-4", turno, itens, pagamentos, aprovacao(gerenteEmail, SENHA))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.total").value(15.00)));
        assertThat(v.get("descontoAprovadorId").asText()).isEqualTo(idDe(gerenteEmail).toString());
        assertThat(v.get("operadorId").asText()).isNotEqualTo(v.get("descontoAprovadorId").asText());
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'DESCONTO_APROVADO' and operador_id = ?",
                Integer.class, loja1, idDe(gerenteEmail))).isEqualTo(1);
        // reenvio não pede a aprovação de novo e a senha nunca fica gravada
        vender(caixa, "desc-4", turno, itens, pagamentos).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and detalhe like ?", Integer.class, loja1, "%" + SENHA + "%"))
                .isZero();
    }

    @Test
    void falhasDeAprovacaoContamParaOBloqueioDaContaDoGerente() throws Exception {
        String itens = "[" + item(arroz, "1", "1.00", null) + "]";
        String pagamentos = "[" + pagamento("DINHEIRO", "9.00", null) + "]";
        for (int i = 0; i < 5; i++) {
            vender(caixa, "bloq-" + i, turno, itens, pagamentos, aprovacao(gerenteEmail, "errada-" + i)).andExpect(status().isForbidden());
        }
        vender(caixa, "bloq-ok", turno, itens, pagamentos, aprovacao(gerenteEmail, SENHA)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("APROVACAO_INVALIDA"));
        assertThat(contagem("venda")).isZero();
    }

    // ---------- pagamento confirmado externamente e timeout ----------

    @Test
    void retomadaAposTimeoutDePixNaoCobraNemBaixaNemDuplicaComprovante() throws Exception {
        String itens = "[" + item(arroz, "2", null, null) + "]";
        String pagamentos = "[" + pagamento("PIX", "20.00", "E2E-ABC-123") + "]";
        JsonNode original = corpo(vender(caixa, "pix-1", turno, itens, pagamentos).andExpect(status().isCreated()));
        // o PDV não viu a resposta (timeout). Localiza a tentativa pela referência original...
        JsonNode achadas = corpo(mvc.perform(get("/api/v1/lojas/{l}/vendas", loja1).param("referenciaPagamento", "e2e-abc-123")
                .header("Authorization", "Bearer " + caixa)).andExpect(status().isOk()));
        assertThat(achadas).hasSize(1);
        assertThat(achadas.get(0).get("id").asText()).isEqualTo(original.get("id").asText());
        // ...e retoma: o reenvio com a mesma chave devolve a venda, sem novo comprovante
        JsonNode retomada = corpo(vender(caixa, "pix-1", turno, itens, pagamentos).andExpect(status().isOk()));
        assertThat(retomada.get("numero").asLong()).isEqualTo(original.get("numero").asLong());
        // uma nova tentativa (outra chave) com a mesma transação também não cobra nem baixa de novo
        vender(caixa, "pix-2", turno, itens, pagamentos).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("REFERENCIA_PAGAMENTO_JA_REGISTRADA"));
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("8");
        assertThat(contagem("venda")).isEqualTo(1);
        assertThat(contagem("venda_pagamento")).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from auditoria where acao = 'VENDA_CONCLUIDA' and loja_id = ?", Integer.class, loja1)).isEqualTo(1);
    }

    @Test
    void referenciaSemVendaEncaminhaParaConciliacaoComListaVazia() throws Exception {
        mvc.perform(get("/api/v1/lojas/{l}/vendas", loja1).param("referenciaPagamento", "NAO-EXISTE")
                .header("Authorization", "Bearer " + caixa)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void vendaForaDasMaisRecentesEhLocalizadaPeloNumeroSomenteNaPropriaLoja() throws Exception {
        for (int i = 1; i <= 51; i++) {
            vender(caixa, "num-" + i, turno, "[" + item(arroz, "1", null, null) + "]",
                    "[" + pagamento("DINHEIRO", "10.00", null) + "]").andExpect(status().isCreated());
        }
        // a lista sem filtro traz só as 50 mais recentes: a venda 1 fica de fora
        JsonNode recentes = corpo(mvc.perform(get("/api/v1/lojas/{l}/vendas", loja1).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isOk()));
        assertThat(recentes).hasSize(50);
        assertThat(recentes).noneMatch(v -> v.get("numero").asLong() == 1);

        mvc.perform(get("/api/v1/lojas/{l}/vendas", loja1).param("numero", "1").header("Authorization", "Bearer " + caixa))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].numero").value(1));
        mvc.perform(get("/api/v1/lojas/{l}/vendas", loja1).param("numero", "999").header("Authorization", "Bearer " + caixa))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        // o número é por loja: a outra loja não vê a venda 1 desta, nem na própria lista nem consultando a loja alheia
        mvc.perform(get("/api/v1/lojas/{l}/vendas", loja2).param("numero", "1").header("Authorization", "Bearer " + outraLoja))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/v1/lojas/{l}/vendas", loja1).param("numero", "1").header("Authorization", "Bearer " + outraLoja))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/vendas", loja1).param("numero", "abc").header("Authorization", "Bearer " + caixa))
                .andExpect(status().isBadRequest());
    }

    @Test
    void transacoesSimultaneasComAMesmaReferenciaGravamUmaVendaSo() throws Exception {
        List<String> tokens = new ArrayList<>();
        List<String> turnos = new ArrayList<>();
        int n = 4;
        for (int i = 0; i < n; i++) {
            String t = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
            tokens.add(t);
            turnos.add(abrirTurno(t, loja1, "TX-" + i, "0"));
        }
        List<Integer> codigos = emParalelo(n, i -> vender(tokens.get(i), "tx-" + i, turnos.get(i),
                "[" + item(arroz, "1", null, null) + "]", "[" + pagamento("CARTAO_DEBITO", "10.00", "NSU-DUP") + "]")
                .andReturn().getResponse().getStatus());
        assertThat(codigos.stream().filter(s -> s == 201).count()).isEqualTo(1);
        assertThat(codigos.stream().filter(s -> s == 409).count()).isEqualTo(n - 1);
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("9");
        assertThat(contagem("venda")).isEqualTo(1);
    }

    // ---------- acesso por loja e permissão ----------

    @Test
    void permissaoTurnoDoOperadorELojaSaoValidadosNaApi() throws Exception {
        String itens = "[" + item(arroz, "1", null, null) + "]";
        String pagamentos = "[" + pagamento("DINHEIRO", "10.00", null) + "]";
        vender(estoquista, "perm-1", turno, itens, pagamentos).andExpect(status().isForbidden());
        vender(gerente, "perm-2", turno, itens, pagamentos).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("TURNO_DE_OUTRO_OPERADOR"));
        // sessão de outra loja nem na rota desta loja nem com produto desta loja
        vender(outraLoja, "perm-3", turno, itens, pagamentos).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/lojas/{l}/vendas", loja2).header("Authorization", "Bearer " + outraLoja)
                .contentType(MediaType.APPLICATION_JSON).content(corpoVenda("perm-4", turno, itens, pagamentos)))
                .andExpect(status().isNotFound());
        assertThat(contagem("venda")).isZero();
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("10");
        // a venda de uma loja não aparece na outra
        String id = corpo(vender(caixa, "perm-5", turno, itens, pagamentos).andExpect(status().isCreated())).get("id").asText();
        mvc.perform(get("/api/v1/lojas/{l}/vendas/{v}", loja2, id).header("Authorization", "Bearer " + outraLoja))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/lojas/{l}/vendas/{v}", loja1, id).header("Authorization", "Bearer " + estoquista))
                .andExpect(status().isForbidden());
    }

    @Test
    void bancoProtegeVendaItensEPagamentos() throws Exception {
        String id = corpo(vender(caixa, "imut-1", turno, "[" + item(arroz, "1", null, null) + "]",
                "[" + pagamento("DINHEIRO", "10.00", null) + "]").andExpect(status().isCreated())).get("id").asText();
        for (String sql : List.of("update venda set total = 1 where id = ?::uuid", "delete from venda where id = ?::uuid",
                "update venda_item set quantidade = 9 where venda_id = ?::uuid", "delete from venda_pagamento where venda_id = ?::uuid")) {
            try {
                jdbc.update(sql, id);
                throw new AssertionError("deveria ser imutável: " + sql);
            } catch (org.springframework.dao.DataAccessException esperado) {
                assertThat(esperado.getMostSpecificCause().getMessage()).contains("imutável");
            }
        }
    }

    // ---------- apoio ----------

    @Test
    void listagemConsultaOBancoEmLoteEMantemItensEPagamentosDeCadaVenda() throws Exception {
        vender(caixa, "l-1", turno, "[" + item(arroz, "1", null, null) + "]",
                "[" + pagamento("DINHEIRO", "10.00", null) + "]").andExpect(status().isCreated());
        int comUma = consultasDaListagem();
        vender(caixa, "l-2", turno, "[" + item(queijo, "0.5", null, null) + "," + item(arroz, "2", null, null) + "]",
                "[" + pagamento("PIX", "30.00", "L-2") + "," + pagamento("DINHEIRO", "10.00", null) + "]")
                .andExpect(status().isCreated());
        vender(caixa, "l-3", turno, "[" + item(queijo, "1", null, null) + "]",
                "[" + pagamento("CARTAO_DEBITO", "40.00", "L-3") + "]").andExpect(status().isCreated());

        assertThat(consultasDaListagem()).isEqualTo(comUma).isLessThanOrEqualTo(4);
        var lista = vendaService.listar(loja1, null, null, null, 50, 0);
        assertThat(lista).hasSize(3);
        assertThat(lista).allSatisfy(v -> assertThat(v).isEqualTo(vendaService.obter(loja1, v.id())));
        assertThat(vendaService.listar(loja2, null, null, null, 50, 0)).isEmpty();
    }

    private int consultasDaListagem() {
        ContagemDeConsultas.CONSULTAS.set(0);
        vendaService.listar(loja1, null, null, null, 50, 0);
        return ContagemDeConsultas.CONSULTAS.get();
    }

    String item(UUID produto, String qtd, String desconto, String precoEsperado) {
        return "{\"produtoId\":\"" + produto + "\",\"quantidade\":" + qtd
                + (desconto == null ? "" : ",\"desconto\":" + desconto)
                + (precoEsperado == null ? "" : ",\"precoEsperado\":" + precoEsperado) + "}";
    }

    String pagamento(String meio, String valor, String referencia) {
        return "{\"meio\":\"" + meio + "\",\"valor\":" + valor
                + (referencia == null ? "" : ",\"referenciaExterna\":\"" + referencia + "\"") + "}";
    }

    String corpoVenda(String chave, String turnoId, String itens, String pagamentos) {
        return "{\"chaveOperacao\":\"" + chave + "\",\"turnoId\":\"" + turnoId + "\",\"itens\":" + itens
                + ",\"pagamentos\":" + pagamentos + "}";
    }

    ResultActions vender(String token, String chave, String turnoId, String itens, String pagamentos) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/vendas", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpoVenda(chave, turnoId, itens, pagamentos)));
    }

    ResultActions vender(String token, String chave, String turnoId, String itens, String pagamentos, String aprovacao) throws Exception {
        String base = corpoVenda(chave, turnoId, itens, pagamentos);
        return mvc.perform(post("/api/v1/lojas/{l}/vendas", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(base.substring(0, base.length() - 1) + ",\"aprovacaoDesconto\":" + aprovacao + "}"));
    }

    String aprovacao(String email, String senha) {
        return "{\"email\":\"" + email + "\",\"senha\":\"" + senha + "\"}";
    }

    UUID idDe(String email) {
        return jdbc.queryForObject("select id from usuario where email = ?", UUID.class, email);
    }

    interface Cenario {
        void executar() throws Exception;
    }

    /** Liga ou desliga a política de saldo negativo só durante o cenário. */
    void comPoliticaDeSaldoNegativo(boolean permitir, Cenario cenario) throws Exception {
        boolean original = vendaService.permitirSaldoNegativo();
        org.springframework.test.util.ReflectionTestUtils.setField(vendaService, "permitirSaldoNegativo", permitir);
        try {
            cenario.executar();
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(vendaService, "permitirSaldoNegativo", original);
        }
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

    // ---------- fechamento e conciliação do turno (CX-02) ----------

    @Test
    void fechamentoConciliaVendaSangriaESuprimentoEBloqueiaNovasVendas() throws Exception {
        // dinheiro líquido: 2 x 10,00 pagos com 50,00 (troco 30,00) = 20,00; Pix não entra no numerário
        vender(caixa, "cx-v1", turno, "[" + item(arroz, "2", null, null) + "]", "[" + pagamento("DINHEIRO", "50.00", null) + "]")
                .andExpect(status().isCreated());
        vender(caixa, "cx-v2", turno, "[" + item(arroz, "1", null, null) + "]", "[" + pagamento("PIX", "10.00", "E2E-CX-1") + "]")
                .andExpect(status().isCreated());
        caixaPost(caixa, turno, "suprimentos", "{\"chaveOperacao\":\"cx-s1\",\"valor\":25.00,\"motivo\":\"Troco extra\"}").andExpect(status().isCreated());
        caixaPost(caixa, turno, "sangrias", "{\"chaveOperacao\":\"cx-g1\",\"valor\":30.00,\"motivo\":\"Recolhimento\"}").andExpect(status().isCreated());

        // 100 (fundo) + 20 (venda) + 25 (suprimento) - 30 (sangria) = 115
        mvc.perform(get("/api/v1/lojas/{l}/caixa/turnos/{t}/conciliacao", loja1, turno).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isOk()).andExpect(jsonPath("$.fundoInicial").value(100.00))
                .andExpect(jsonPath("$.totalVendas").value(20.00)).andExpect(jsonPath("$.totalSuprimentos").value(25.00))
                .andExpect(jsonPath("$.totalSangrias").value(30.00)).andExpect(jsonPath("$.totalDevolucoes").value(0))
                .andExpect(jsonPath("$.esperado").value(115.00)).andExpect(jsonPath("$.totalPix").value(10.00));

        fechar(caixa, turno, "cx-f1", "115.00", null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.esperado").value(115.00)).andExpect(jsonPath("$.contado").value(115.00))
                .andExpect(jsonPath("$.diferenca").value(0));
        assertThat(jdbc.queryForObject("select status from turno_caixa where id = ?::uuid", String.class, turno)).isEqualTo("FECHADO");

        vender(caixa, "cx-v3", turno, "[" + item(arroz, "1", null, null) + "]", "[" + pagamento("DINHEIRO", "10.00", null) + "]")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("TURNO_FECHADO"));
        caixaPost(caixa, turno, "suprimentos", "{\"chaveOperacao\":\"cx-s2\",\"valor\":5.00,\"motivo\":\"Depois de fechar\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("TURNO_FECHADO"));
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("7");
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'CAIXA_TURNO_FECHADO'", Integer.class, loja1)).isEqualTo(1);
    }

    @Test
    void diferencaExigeJustificativaEFicaRegistradaComReenvioSeguro() throws Exception {
        vender(caixa, "dif-v1", turno, "[" + item(arroz, "1", null, null) + "]", "[" + pagamento("DINHEIRO", "10.00", null) + "]")
                .andExpect(status().isCreated()); // esperado 110,00
        fechar(caixa, turno, "dif-1", "105.00", null).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.codigo").value("JUSTIFICATIVA_OBRIGATORIA"));
        fechar(caixa, turno, "dif-1", "105.00", "   ").andExpect(status().isUnprocessableEntity());
        assertThat(jdbc.queryForObject("select status from turno_caixa where id = ?::uuid", String.class, turno)).isEqualTo("ABERTO");

        JsonNode fechamento = corpo(fechar(caixa, turno, "dif-1", "105.00", "Troco dado a maior").andExpect(status().isCreated())
                .andExpect(jsonPath("$.diferenca").value(-5.00)).andExpect(jsonPath("$.justificativa").value("Troco dado a maior")));
        // reenvio devolve o original; a mesma chave com outro valor é recusada
        fechar(caixa, turno, "dif-1", "105.00", "Troco dado a maior").andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(fechamento.get("id").asText()));
        fechar(caixa, turno, "dif-1", "110.00", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CHAVE_OPERACAO_REUTILIZADA"));
        fechar(caixa, turno, "dif-2", "110.00", null).andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("TURNO_FECHADO"));
        mvc.perform(get("/api/v1/lojas/{l}/caixa/turnos/{t}/fechamento", loja1, turno).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk()).andExpect(jsonPath("$.contado").value(105.00)).andExpect(jsonPath("$.esperado").value(110.00));
        assertThat(contagem("fechamento_turno")).isEqualTo(1);
    }

    @Test
    void sangriaPendenteImpedeFecharEApenasOOperadorDoTurnoFecha() throws Exception {
        caixaPost(caixa, turno, "suprimentos", "{\"chaveOperacao\":\"pe-s1\",\"valor\":500.00,\"motivo\":\"Reforço\"}").andExpect(status().isCreated());
        caixaPost(caixa, turno, "sangrias", "{\"chaveOperacao\":\"pe-g1\",\"valor\":300.00,\"motivo\":\"Cofre\"}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("PENDENTE"));
        fechar(caixa, turno, "pe-f1", "600.00", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("SANGRIAS_PENDENTES"));
        fechar(gerente, turno, "pe-f2", "600.00", null).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("TURNO_DE_OUTRO_OPERADOR"));
        fechar(estoquista, turno, "pe-f3", "600.00", null).andExpect(status().isForbidden());
        fechar(outraLoja, turno, "pe-f4", "600.00", null).andExpect(status().isForbidden());
        assertThat(contagem("fechamento_turno")).isZero();
    }

    @Test
    void bancoRecusaMovimentoEmTurnoFechado() throws Exception {
        fechar(caixa, turno, "bd-f1", "100.00", null).andExpect(status().isCreated());
        assertThatThrownBy(() -> jdbc.update("""
                insert into caixa_movimento (id, loja_id, turno_id, tipo, status, valor, motivo, chave_operacao, impressao, operador_id,
                                             saldo_antes, saldo_depois)
                select gen_random_uuid(), loja_id, id, 'SUPRIMENTO', 'CONFIRMADO', 5, 'Direto no banco', 'bd-x', 'x', operador_id, 100, 105
                from turno_caixa where id = ?::uuid
                """, turno)).hasMessageContaining("fechado");
        assertThatThrownBy(() -> jdbc.update("delete from fechamento_turno where turno_id = ?::uuid", turno)).hasMessageContaining("imutável");
    }

    ResultActions fechar(String token, String turnoId, String chave, String contado, String justificativa) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"valorContado\":" + contado
                + (justificativa == null ? "" : ",\"justificativa\":\"" + justificativa + "\"") + "}";
        return caixaPost(token, turnoId, "fechar", corpo);
    }

    ResultActions caixaPost(String token, String turnoId, String rota, String corpo) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/caixa/turnos/{t}/" + rota, loja1, turnoId).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }
}
