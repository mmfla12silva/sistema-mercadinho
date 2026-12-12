package br.com.mercadinho.api.migracao;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import br.com.mercadinho.api.acesso.PerfisPadrao;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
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
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Dados sintéticos; PostgreSQL isolado com as migrações Flyway reais. */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class CargaInicialIntegracaoTest {

    static final String SENHA = "senha-de-teste-123";
    static final String CABECALHO = "sku;descricao;unidade;preco;saldo;codigos\n";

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
    String gerente2;

    @BeforeEach
    void cenario() throws Exception {
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
        gerente = entrar(criarUsuario(loja1, PerfisPadrao.GERENTE), loja1);
        estoquista = entrar(criarUsuario(loja1, PerfisPadrao.ESTOQUISTA), loja1);
        gerente2 = entrar(criarUsuario(loja2, PerfisPadrao.GERENTE), loja2);
    }

    // ---------- critério: a simulação mostra as divergências antes de importar ----------

    @Test
    void simulacaoMostraDivergenciasSemGravarNada() throws Exception {
        produto(loja1, "ARROZ", "Arroz 5kg", "UN", "24.90", "7");
        String csv = CABECALHO
                + "ARROZ;Arroz Tipo 1 5kg;UN;26,90;10;7891\n"   // existente: descrição, preço e saldo divergem
                + "FEIJAO;Feijão 1kg;UN;8,50;20;7892\n"         // novo
                + "LEITE;Leite;UN;abc;5;\n"                       // preço inválido
                + "feijao;Feijão repetido;UN;9;1;\n"             // SKU repetido na planilha
                + "SUCO;Suco;UN;5;1;7892\n"                       // código repetido na planilha
                + "QUEIJO;Queijo;UN;30;1,5;\n";                   // saldo fracionado em UN

        JsonNode a = corpo(simular(gerente, loja1, csv).andExpect(status().isOk()));

        assertThat(a.get("totalLinhas").asInt()).isEqualTo(6);
        assertThat(a.get("novos").asInt()).isEqualTo(1);
        assertThat(a.get("existentes").asInt()).isEqualTo(1);
        assertThat(a.get("comErro").asInt()).isEqualTo(4);
        assertThat(a.get("ajustes").asInt()).isEqualTo(2);
        assertThat(codigos(a.get("linhas").get(0))).contains("DESCRICAO_DIVERGENTE", "PRECO_DIVERGENTE", "SALDO_DIVERGENTE");
        assertThat(a.get("linhas").get(0).get("ajuste").decimalValue()).isEqualByComparingTo("3");
        assertThat(codigos(a.get("linhas").get(2))).contains("PRECO_INVALIDO");
        assertThat(codigos(a.get("linhas").get(3))).contains("SKU_DUPLICADO_NA_PLANILHA");
        assertThat(codigos(a.get("linhas").get(4))).contains("CODIGO_DUPLICADO_NA_PLANILHA");
        assertThat(codigos(a.get("linhas").get(5))).contains("SALDO_INVALIDO");
        assertThat(a.get("saldoAtualTotal").decimalValue()).isEqualByComparingTo("7");
        assertThat(a.get("saldoPlanilhaTotal").decimalValue()).isEqualByComparingTo("30");

        // nada foi gravado: nem produto novo, nem movimento, nem carga
        assertThat(contar("select count(*) from produto where loja_id = ?", loja1)).isEqualTo(1);
        assertThat(contar("select count(*) from carga_inicial where loja_id = ?", loja1)).isZero();
        assertThat(contar("select count(*) from estoque_movimento where tipo = 'CARGA_INICIAL' and loja_id = ?", loja1)).isZero();
    }

    @Test
    void simulacaoApontaCodigoJaCadastradoEmOutroProdutoEUnidadeDivergente() throws Exception {
        UUID a = produto(loja1, "A", "Produto A", "UN", "5", "0");
        jdbc.update("insert into produto_codigo (id, loja_id, produto_id, codigo) values (?,?,?,?)", UUID.randomUUID(), loja1, a, "111");
        String csv = CABECALHO
                + "B;Produto B;UN;5;1;111\n"   // código de A
                + "A;Produto A;KG;5;1;\n";      // unidade diferente do catálogo
        JsonNode r = corpo(simular(gerente, loja1, csv).andExpect(status().isOk()));
        assertThat(codigos(r.get("linhas").get(0))).contains("CODIGO_EM_USO");
        assertThat(codigos(r.get("linhas").get(1))).contains("UNIDADE_DIVERGENTE");
    }

    // ---------- critério: reenvio da mesma carga não duplica saldos ----------

    @Test
    void importacaoCriaProdutosEmovimentosEReenvioNaoDuplicaSaldo() throws Exception {
        UUID arroz = produto(loja1, "ARROZ", "Arroz 5kg", "UN", "24.90", "7");
        String csv = CABECALHO
                + "ARROZ;Arroz 5kg;UN;24,90;10;7891\n"
                + "QUEIJO;Queijo;KG;39,90;2,350;\n"
                + "ERRO1;Sem preço;UN;;1;\n";

        JsonNode primeira = corpo(importar(gerente, loja1, "carga-1", csv).andExpect(status().isCreated()));
        assertThat(primeira.get("produtosCriados").asInt()).isEqualTo(1);
        assertThat(primeira.get("produtosExistentes").asInt()).isEqualTo(1);
        assertThat(primeira.get("linhasComErro").asInt()).isEqualTo(1);
        assertThat(primeira.get("ajustesSaldo").asInt()).isEqualTo(2);

        UUID queijo = jdbc.queryForObject("select id from produto where loja_id = ? and sku = 'QUEIJO'", UUID.class, loja1);
        assertThat(saldo(arroz)).isEqualByComparingTo("10"); // era 7: ajusta +3, não soma 10
        assertThat(saldo(queijo)).isEqualByComparingTo("2.350");
        assertThat(contar("select count(*) from produto_codigo where produto_id = ?", arroz)).isEqualTo(1);
        assertThat(primeira.get("itens").get(2).get("situacao").asText()).isEqualTo("ERRO");
        assertThat(primeira.get("itens").get(2).get("erroCodigo").asText()).isEqualTo("PRECO_INVALIDO");

        // reenvio com a mesma chave devolve a carga original
        JsonNode igual = corpo(importar(gerente, loja1, "carga-1", csv).andExpect(status().isOk()));
        assertThat(igual.get("id").asText()).isEqualTo(primeira.get("id").asText());
        // a mesma planilha com outra chave também não duplica
        JsonNode outraChave = corpo(importar(gerente, loja1, "carga-2", csv).andExpect(status().isOk()));
        assertThat(outraChave.get("id").asText()).isEqualTo(primeira.get("id").asText());

        assertThat(saldo(arroz)).isEqualByComparingTo("10");
        assertThat(saldo(queijo)).isEqualByComparingTo("2.350");
        assertThat(contar("select count(*) from carga_inicial where loja_id = ?", loja1)).isEqualTo(1);
        assertThat(contar("select count(*) from estoque_movimento where tipo = 'CARGA_INICIAL' and loja_id = ?", loja1)).isEqualTo(2);
    }

    @Test
    void planilhaCorrigidaReconciliaApenasADiferencaSemDuplicarOQueJaEntrou() throws Exception {
        String ruim = CABECALHO + "A;Produto A;UN;5;10;\nB;Produto B;UN;;4;\n";
        importar(gerente, loja1, "c1", ruim).andExpect(status().isCreated());
        UUID a = jdbc.queryForObject("select id from produto where loja_id = ? and sku = 'A'", UUID.class, loja1);

        // depois da carga, o produto A vendeu 3: saldo 7
        jdbc.update("update estoque_saldo set quantidade = 7 where produto_id = ?", a);

        String corrigida = CABECALHO + "A;Produto A;UN;5;10;\nB;Produto B;UN;6;4;\n";
        JsonNode r = corpo(importar(gerente, loja1, "c2", corrigida).andExpect(status().isCreated()));
        assertThat(r.get("produtosCriados").asInt()).isEqualTo(1);
        // A foi reconciliado com o inventário (10), B entrou com 4; ninguém ficou com 14 ou 20
        assertThat(saldo(a)).isEqualByComparingTo("10");
        UUID b = jdbc.queryForObject("select id from produto where loja_id = ? and sku = 'B'", UUID.class, loja1);
        assertThat(saldo(b)).isEqualByComparingTo("4");
    }

    @Test
    void chaveReutilizadaComOutraPlanilhaEConflito() throws Exception {
        importar(gerente, loja1, "c1", CABECALHO + "A;Produto A;UN;5;1;\n").andExpect(status().isCreated());
        importar(gerente, loja1, "c1", CABECALHO + "A;Produto A;UN;5;2;\n").andExpect(status().isConflict());
    }

    @Test
    void envioSimultaneoDaMesmaCargaGravaUmaUnicaVez() throws Exception {
        String csv = CABECALHO + "A;Produto A;UN;5;10;\nB;Produto B;UN;6;4;\n";
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<Integer>> envios = List.of(0, 1, 2, 3).stream()
                    .<Callable<Integer>>map(i -> () -> importar(gerente, loja1, "k" + i, csv).andReturn().getResponse().getStatus())
                    .toList();
            int criadas = 0;
            for (Future<Integer> f : pool.invokeAll(envios)) {
                int s = f.get();
                assertThat(s).isIn(200, 201);
                criadas += s == 201 ? 1 : 0;
            }
            assertThat(criadas).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(contar("select count(*) from carga_inicial where loja_id = ?", loja1)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select coalesce(sum(quantidade), 0) from estoque_saldo where loja_id = ?",
                BigDecimal.class, loja1)).isEqualByComparingTo("14");
    }

    // ---------- permissões e loja ----------

    @Test
    void exigePermissaoDeCatalogoEEstoqueEIsolaLojas() throws Exception {
        String csv = CABECALHO + "A;Produto A;UN;5;1;\n";
        simular(estoquista, loja1, csv).andExpect(status().isForbidden()); // sem CATALOGO_GERENCIAR
        importar(estoquista, loja1, "x", csv).andExpect(status().isForbidden());
        simular(gerente2, loja1, csv).andExpect(status().isForbidden());   // outra loja
        importar(gerente, loja1, "ok", csv).andExpect(status().isCreated());
        String id = corpo(mvc.perform(get("/api/v1/lojas/{l}/migracao/cargas", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk())).get(0).get("id").asText();
        mvc.perform(get("/api/v1/lojas/{l}/migracao/cargas/{c}", loja1, id).header("Authorization", "Bearer " + estoquista))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/lojas/{l}/migracao/cargas/{c}", loja2, id).header("Authorization", "Bearer " + gerente2))
                .andExpect(status().isNotFound());
        assertThat(contar("select count(*) from auditoria where loja_id = ? and acao = 'CARGA_INICIAL_IMPORTADA'", loja1)).isEqualTo(1);
    }

    // ---------- apoio ----------

    ResultActions simular(String token, UUID loja, String csv) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/migracao/cargas/simulacao", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(java.util.Map.of("csv", csv))));
    }

    ResultActions importar(String token, UUID loja, String chave, String csv) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/migracao/cargas", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(java.util.Map.of("chaveCarga", chave, "arquivoNome", "inicial.csv", "csv", csv))));
    }

    List<String> codigos(JsonNode linha) {
        return linha.get("problemas").findValuesAsText("codigo");
    }

    UUID produto(UUID loja, String sku, String descricao, String unidade, String preco, String saldo) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into produto (id, loja_id, sku, descricao, unidade, preco_atual) values (?,?,?,?,?,?)",
                id, loja, sku, descricao, unidade, new BigDecimal(preco));
        jdbc.update("insert into produto_preco (id, loja_id, produto_id, preco) values (?,?,?,?)", UUID.randomUUID(), loja, id, new BigDecimal(preco));
        jdbc.update("insert into estoque_saldo (produto_id, loja_id, quantidade) values (?,?,?)", id, loja, new BigDecimal(saldo));
        return id;
    }

    BigDecimal saldo(UUID produto) {
        return jdbc.queryForObject("select coalesce((select quantidade from estoque_saldo where produto_id = ?), 0)", BigDecimal.class, produto);
    }

    int contar(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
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
