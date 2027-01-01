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
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Dados sintéticos; PostgreSQL isolado com as migrações Flyway reais. */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class EstoqueIntegracaoTest {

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
    String gerente2;
    UUID arroz;   // UN
    UUID queijo;  // KG

    @BeforeEach
    void cenario() throws Exception {
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
        estoquista = entrar(criarUsuario(loja1, PerfisPadrao.ESTOQUISTA), loja1);
        gerente2 = entrar(criarUsuario(loja2, PerfisPadrao.GERENTE), loja2);
        arroz = novoProduto(loja1, "UN");
        queijo = novoProduto(loja1, "KG");
    }

    // ---------- critério: recebimento confirmado cria movimentos e saldo consultável ----------

    @Test
    void recebimentoConfirmadoCriaMovimentosESaldoConsultavel() throws Exception {
        UUID fornecedor = fornecedor(estoquista, loja1, "Distribuidora Alfa");
        JsonNode r = corpo(receber(estoquista, loja1, "op-1", fornecedor,
                item(arroz, "10", "4.5000", "L-001", "2027-06-30"), item(queijo, "2.350", "38.9", null, null))
                .andExpect(status().isCreated()));
        assertThat(r.get("itens")).hasSize(2);
        assertThat(r.get("fornecedorNome").asText()).isEqualTo("Distribuidora Alfa");

        assertThat(saldo(estoquista, loja1, arroz)).isEqualByComparingTo("10");
        assertThat(saldo(estoquista, loja1, queijo)).isEqualByComparingTo("2.35");

        mvc.perform(get("/api/v1/lojas/{l}/estoque/movimentos", loja1).header("Authorization", "Bearer " + estoquista))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].tipo").value("ENTRADA_RECEBIMENTO"));
        mvc.perform(get("/api/v1/lojas/{l}/estoque/recebimentos/{id}", loja1, r.get("id").asText())
                        .header("Authorization", "Bearer " + estoquista))
                .andExpect(status().isOk()).andExpect(jsonPath("$.itens[?(@.lote == 'L-001')]").exists());
        assertThat(jdbc.queryForObject("select count(*) from auditoria where acao = 'RECEBIMENTO_CONFIRMADO' and loja_id = ?",
                Integer.class, loja1)).isEqualTo(1);
    }

    @Test
    void saldoSempreIgualASomaDosMovimentos() throws Exception {
        receber(estoquista, loja1, "a", null, item(arroz, "5", "4", null, null)).andExpect(status().isCreated());
        receber(estoquista, loja1, "b", null, item(arroz, "7", "4.2", "L-2", null), item(arroz, "1", "4", "L-3", null))
                .andExpect(status().isCreated());
        BigDecimal soma = jdbc.queryForObject("select sum(quantidade) from estoque_movimento where produto_id = ?",
                BigDecimal.class, arroz);
        assertThat(saldo(estoquista, loja1, arroz)).isEqualByComparingTo(soma).isEqualByComparingTo("13");
    }

    // ---------- critério: reenvio mantém uma única entrada ----------

    @Test
    void reenvioDaMesmaOperacaoMantemUmaUnicaEntrada() throws Exception {
        JsonNode primeiro = corpo(receber(estoquista, loja1, "op-dup", null, item(arroz, "10", "4.5", null, null))
                .andExpect(status().isCreated()));
        JsonNode segundo = corpo(receber(estoquista, loja1, "op-dup", null, item(arroz, "10", "4.5", null, null))
                .andExpect(status().isOk()));

        assertThat(segundo.get("id").asText()).isEqualTo(primeiro.get("id").asText());
        assertThat(saldo(estoquista, loja1, arroz)).isEqualByComparingTo("10");
        assertThat(jdbc.queryForObject("select count(*) from recebimento where loja_id = ?", Integer.class, loja1)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from estoque_movimento where loja_id = ?", Integer.class, loja1)).isEqualTo(1);
    }

    @Test
    void reenviosSimultaneosGeramUmaUnicaEntrada() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Integer>> futuros = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                Callable<Integer> c = () -> receber(estoquista, loja1, "op-corrida", null, item(arroz, "10", "4.5", null, null))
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
        assertThat(saldo(estoquista, loja1, arroz)).isEqualByComparingTo("10");
        assertThat(jdbc.queryForObject("select count(*) from estoque_movimento where loja_id = ?", Integer.class, loja1)).isEqualTo(1);
    }

    @Test
    void recebimentosDistintosSimultaneosSomamSemPerderAtualizacao() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Integer>> futuros = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                String chave = "op-" + i;
                Callable<Integer> c = () -> receber(estoquista, loja1, chave, null, item(arroz, "3", "4", null, null))
                        .andReturn().getResponse().getStatus();
                futuros.add(pool.submit(c));
            }
            for (Future<Integer> f : futuros) assertThat(f.get()).isEqualTo(201);
        } finally {
            pool.shutdownNow();
        }
        assertThat(saldo(estoquista, loja1, arroz)).isEqualByComparingTo("24");
    }

    @Test
    void chaveReutilizadaComOutroConteudoEConflito() throws Exception {
        receber(estoquista, loja1, "op-x", null, item(arroz, "10", "4.5", null, null)).andExpect(status().isCreated());
        receber(estoquista, loja1, "op-x", null, item(arroz, "11", "4.5", null, null))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("CHAVE_OPERACAO_REUTILIZADA"));
        assertThat(saldo(estoquista, loja1, arroz)).isEqualByComparingTo("10");
    }

    // ---------- validações ----------

    @Test
    void recusaQuantidadeCustoEUnidadeInvalidos() throws Exception {
        receber(estoquista, loja1, "v1", null, item(arroz, "0", "4", null, null))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("QUANTIDADE_INVALIDA"));
        receber(estoquista, loja1, "v2", null, item(arroz, "1.5", "4", null, null))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("QUANTIDADE_INVALIDA"));
        receber(estoquista, loja1, "v3", null, item(queijo, "1.2345", "4", null, null))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("QUANTIDADE_INVALIDA"));
        receber(estoquista, loja1, "v4", null, item(arroz, "1", "-1", null, null))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("CUSTO_INVALIDO"));
        mvc.perform(post("/api/v1/lojas/{l}/estoque/recebimentos", loja1).header("Authorization", "Bearer " + estoquista)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"chaveOperacao\":\"v5\",\"itens\":[]}"))
                .andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("select count(*) from recebimento where loja_id = ?", Integer.class, loja1)).isZero();
    }

    @Test
    void itemInvalidoDesfazTodoORecebimentoEPermiteNovaTentativaComAMesmaChave() throws Exception {
        UUID inativo = novoProduto(loja1, "UN");
        jdbc.update("update produto set ativo = false where id = ?", inativo);
        receber(estoquista, loja1, "op-atomica", null, item(arroz, "5", "4", null, null), item(inativo, "1", "4", null, null))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("PRODUTO_INATIVO"));
        assertThat(saldo(estoquista, loja1, arroz)).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("select count(*) from recebimento where loja_id = ?", Integer.class, loja1)).isZero();

        receber(estoquista, loja1, "op-atomica", null, item(arroz, "5", "4", null, null)).andExpect(status().isCreated());
        assertThat(saldo(estoquista, loja1, arroz)).isEqualByComparingTo("5");
    }

    // ---------- loja e permissão ----------

    @Test
    void produtoEFornecedorDeOutraLojaSaoRecusados() throws Exception {
        UUID fornecedorLoja2 = fornecedor(gerente2, loja2, "Fornecedor da Loja 2");
        receber(estoquista, loja1, "o1", null, item(arroz, "1", "4", null, null)).andExpect(status().isCreated());
        // produto da loja 1 enviado por usuário da loja 2
        receber(gerente2, loja2, "o2", null, item(arroz, "1", "4", null, null))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.codigo").value("PRODUTO_NAO_ENCONTRADO"));
        // fornecedor da loja 2 usado na loja 1
        receber(estoquista, loja1, "o3", fornecedorLoja2, item(arroz, "1", "4", null, null))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.codigo").value("FORNECEDOR_NAO_ENCONTRADO"));
        assertThat(saldo(estoquista, loja1, arroz)).isEqualByComparingTo("1");
    }

    @Test
    void consultaEOperacaoNaoCruzamLojas() throws Exception {
        receber(estoquista, loja1, "c1", null, item(arroz, "1", "4", null, null)).andExpect(status().isCreated());
        mvc.perform(get("/api/v1/lojas/{l}/estoque/saldos", loja1).header("Authorization", "Bearer " + gerente2))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/estoque/saldos", loja2).header("Authorization", "Bearer " + gerente2))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
        mvc.perform(get("/api/v1/lojas/{l}/estoque/saldos/{p}", loja2, arroz).header("Authorization", "Bearer " + gerente2))
                .andExpect(status().isNotFound());
    }

    @Test
    void operadorDeCaixaSoConsultaSaldoENaoMexeNoEstoque() throws Exception {
        String caixa = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        receber(caixa, loja1, "p1", null, item(arroz, "1", "4", null, null)).andExpect(status().isForbidden());
        // o PDV mostra o saldo no cartão do produto; o resto do estoque continua fechado ao caixa
        mvc.perform(get("/api/v1/lojas/{l}/estoque/saldos?produtoId={p}", loja1, arroz).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/lojas/{l}/estoque/saldos", loja2).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/estoque/movimentos", loja1).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/estoque/recebimentos", loja1).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/lojas/{l}/estoque/recebimentos", loja1).contentType(MediaType.APPLICATION_JSON)
                        .content("{}")).andExpect(status().isUnauthorized());
    }

    @Test
    void movimentosERecebimentosSaoImutaveis() throws Exception {
        receber(estoquista, loja1, "i1", null, item(arroz, "1", "4", null, null)).andExpect(status().isCreated());
        assertThatThrownBy(() -> jdbc.update("update estoque_movimento set quantidade = 99")).hasMessageContaining("imutável");
        assertThatThrownBy(() -> jdbc.update("delete from estoque_movimento")).hasMessageContaining("imutável");
        assertThatThrownBy(() -> jdbc.update("delete from recebimento")).hasMessageContaining("imutável");
        assertThatThrownBy(() -> jdbc.update("update recebimento_item set quantidade = 99")).hasMessageContaining("imutável");
    }

    @Test
    void fornecedorDuplicadoNaLojaERecusado() throws Exception {
        fornecedor(estoquista, loja1, "Atacado Beta");
        mvc.perform(post("/api/v1/lojas/{l}/fornecedores", loja1).header("Authorization", "Bearer " + estoquista)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"nome\":\"ATACADO beta\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("FORNECEDOR_DUPLICADO"));
        fornecedor(gerente2, loja2, "Atacado Beta"); // outra loja pode ter o mesmo nome
    }

    // ---------- apoio ----------

    String item(UUID produto, String qtd, String custo, String lote, String validade) {
        return "{\"produtoId\":\"" + produto + "\",\"quantidade\":" + qtd + ",\"custoUnitario\":" + custo
                + (lote == null ? "" : ",\"lote\":\"" + lote + "\"")
                + (validade == null ? "" : ",\"validade\":\"" + validade + "\"") + "}";
    }

    ResultActions receber(String token, UUID loja, String chave, UUID fornecedor, String... itens) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\""
                + (fornecedor == null ? "" : ",\"fornecedorId\":\"" + fornecedor + "\"")
                + ",\"documentoRef\":\"NF 123\",\"itens\":[" + String.join(",", itens) + "]}";
        return mvc.perform(post("/api/v1/lojas/{l}/estoque/recebimentos", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    UUID fornecedor(String token, UUID loja, String nome) throws Exception {
        JsonNode f = corpo(mvc.perform(post("/api/v1/lojas/{l}/fornecedores", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"nome\":\"" + nome + "\",\"documento\":\"12345678000190\"}"))
                .andExpect(status().isCreated()));
        return UUID.fromString(f.get("id").asText());
    }

    BigDecimal saldo(String token, UUID loja, UUID produto) throws Exception {
        JsonNode s = corpo(mvc.perform(get("/api/v1/lojas/{l}/estoque/saldos/{p}", loja, produto)
                .header("Authorization", "Bearer " + token)).andExpect(status().isOk()));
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
