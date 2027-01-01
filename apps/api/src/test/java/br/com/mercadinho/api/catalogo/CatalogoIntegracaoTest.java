package br.com.mercadinho.api.catalogo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import br.com.mercadinho.api.acesso.PerfisPadrao;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.List;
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
class CatalogoIntegracaoTest {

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
    String gerente;

    @BeforeEach
    void cenario() throws Exception {
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
        gerente = entrar(criarUsuario(loja1, PerfisPadrao.GERENTE), loja1);
    }

    // ---------- critério: código duplicado é recusado ----------

    @Test
    void codigoDuplicadoERecusadoNaCriacaoENaInclusao() throws Exception {
        JsonNode arroz = criar(gerente, loja1, "ARZ-5", "Arroz 5kg", "UN", "25.90", "7891000100103", "7891000100110");
        assertThat(arroz.get("codigos")).hasSize(2);

        // mesmo código em outro produto, na criação
        mvc.perform(post("/api/v1/lojas/{l}/produtos", loja1).header("Authorization", "Bearer " + gerente)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(corpoProduto("FJ-1", "Feijão 1kg", "UN", "8.50", "\"7891000100110\"")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("CODIGO_DUPLICADO"));

        JsonNode feijao = criar(gerente, loja1, "FJ-1", "Feijão 1kg", "UN", "8.50", "7891000200207");
        // mesmo código em outro produto, na inclusão
        mvc.perform(post("/api/v1/lojas/{l}/produtos/{p}/codigos", loja1, feijao.get("id").asText())
                        .header("Authorization", "Bearer " + gerente).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"codigo\":\"7891000100103\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("CODIGO_DUPLICADO"));
        // o produto que recusou a inclusão não mudou
        mvc.perform(get("/api/v1/lojas/{l}/produtos/{p}", loja1, feijao.get("id").asText()).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.codigos", hasSize(1)));
    }

    @Test
    void skuDuplicadoERecusadoSemDiferenciarMaiusculas() throws Exception {
        criar(gerente, loja1, "ARZ-5", "Arroz 5kg", "UN", "25.90");
        mvc.perform(post("/api/v1/lojas/{l}/produtos", loja1).header("Authorization", "Bearer " + gerente)
                        .contentType(MediaType.APPLICATION_JSON).content(corpoProduto("arz-5", "Outro arroz", "UN", "10.00")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("SKU_DUPLICADO"));
    }

    @Test
    void codigoIgualAoSkuDeOutroProdutoERecusado() throws Exception {
        criar(gerente, loja1, "COD-9", "Sal 1kg", "UN", "4.00");
        mvc.perform(post("/api/v1/lojas/{l}/produtos", loja1).header("Authorization", "Bearer " + gerente)
                        .contentType(MediaType.APPLICATION_JSON).content(corpoProduto("AC-1", "Açúcar", "UN", "6.00", "\"COD-9\"")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("CODIGO_DUPLICADO"));
    }

    @Test
    void criacoesSimultaneasComOMesmoCodigoGravamApenasUma() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Integer>> tarefas = new java.util.ArrayList<>();
            for (int i = 0; i < 8; i++) {
                String sku = "CONC-" + i;
                tarefas.add(() -> mvc.perform(post("/api/v1/lojas/{l}/produtos", loja1).header("Authorization", "Bearer " + gerente)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(corpoProduto(sku, "Produto " + sku, "UN", "1.00", "\"7890000000001\"")))
                        .andReturn().getResponse().getStatus());
            }
            long criados = 0;
            for (Future<Integer> f : pool.invokeAll(tarefas)) {
                int s = f.get();
                assertThat(s).isIn(201, 409);
                if (s == 201) criados++;
            }
            assertThat(criados).isEqualTo(1);
        } finally {
            pool.shutdown();
        }
        Integer n = jdbc.queryForObject("select count(*) from produto_codigo where loja_id = ? and codigo = '7890000000001'", Integer.class, loja1);
        assertThat(n).isEqualTo(1);
    }

    // ---------- critério: busca por código retorna o produto correto ----------

    @Test
    void buscaPorCodigoRetornaOProdutoCorretoPorQualquerDosCodigosOuPeloSku() throws Exception {
        criar(gerente, loja1, "ARZ-5", "Arroz 5kg", "UN", "25.90", "7891000100103", "7891000100110");
        JsonNode feijao = criar(gerente, loja1, "FJ-1", "Feijão 1kg", "UN", "8.50", "7891000200207");

        mvc.perform(get("/api/v1/lojas/{l}/produtos/codigo/{c}", loja1, "7891000100110").header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk()).andExpect(jsonPath("$.sku").value("ARZ-5")).andExpect(jsonPath("$.descricao").value("Arroz 5kg"));
        mvc.perform(get("/api/v1/lojas/{l}/produtos/codigo/{c}", loja1, "7891000200207").header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.id").value(feijao.get("id").asText()));
        mvc.perform(get("/api/v1/lojas/{l}/produtos/codigo/{c}", loja1, "fj-1").header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.sku").value("FJ-1"));
        mvc.perform(get("/api/v1/lojas/{l}/produtos/codigo/{c}", loja1, "0000").header("Authorization", "Bearer " + gerente))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.codigo").value("PRODUTO_NAO_ENCONTRADO"));
    }

    @Test
    void buscaTextualPorDescricaoSkuECodigoParcial() throws Exception {
        criar(gerente, loja1, "ARZ-5", "Arroz 5kg", "UN", "25.90", "7891000100103");
        criar(gerente, loja1, "FJ-1", "Feijão 1kg", "UN", "8.50", "7891000200207");
        busca("arroz", 1, "ARZ-5");
        busca("fj-", 1, "FJ-1");
        busca("78910002", 1, "FJ-1");
        busca("", 2, null);
        busca("100%", 0, null); // curinga é tratado como texto
    }

    @Test
    void produtoInativoSaiDaBuscaPadraoMasPermaneceConsultavel() throws Exception {
        JsonNode p = criar(gerente, loja1, "ARZ-5", "Arroz 5kg", "UN", "25.90", "7891000100103");
        mvc.perform(put("/api/v1/lojas/{l}/produtos/{p}", loja1, p.get("id").asText()).header("Authorization", "Bearer " + gerente)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"descricao\":\"Arroz 5kg\",\"unidade\":\"UN\",\"ativo\":false}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ativo").value(false));
        busca("arroz", 0, null);
        mvc.perform(get("/api/v1/lojas/{l}/produtos?q=arroz&incluirInativos=true", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$", hasSize(1)));
    }

    // ---------- critério: preço anterior permanece no histórico ----------

    @Test
    void buscaComDeslocamentoAlcancaTodosOsProdutosDaLoja() throws Exception {
        for (int i = 1; i <= 133; i++) {
            jdbc.update("insert into produto (id, loja_id, sku, descricao, unidade, preco_atual) values (?,?,?,?,?,?)",
                    UUID.randomUUID(), loja1, "PAG-" + i, "Paginado %03d".formatted(i), "UN", java.math.BigDecimal.ONE);
        }
        java.util.List<String> nomes = new java.util.ArrayList<>();
        for (int deslocamento : new int[] {0, 50, 100}) {
            String resposta = mvc.perform(get("/api/v1/lojas/{l}/produtos?q=paginado&limite=50&deslocamento={d}", loja1, deslocamento)
                    .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            json.readTree(resposta).forEach(p -> nomes.add(p.get("descricao").asText()));
        }
        assertThat(nomes).hasSize(133).doesNotHaveDuplicates().isSorted().contains("Paginado 001", "Paginado 133");
    }

    @Test
    void precoAnteriorPermaneceNoHistorico() throws Exception {
        JsonNode p = criar(gerente, loja1, "ARZ-5", "Arroz 5kg", "UN", "25.90");
        String id = p.get("id").asText();
        alterarPreco(id, "27.50", "Reajuste do fornecedor").andExpect(status().isOk()).andExpect(jsonPath("$.preco").value(27.50));
        alterarPreco(id, "26.00", null).andExpect(status().isOk());

        mvc.perform(get("/api/v1/lojas/{l}/produtos/{p}/precos", loja1, id).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(3)))
                .andExpect(jsonPath("$[0].preco").value(26.00)).andExpect(jsonPath("$[0].vigenteAte").doesNotExist())
                .andExpect(jsonPath("$[1].preco").value(27.50)).andExpect(jsonPath("$[1].motivo").value("Reajuste do fornecedor"))
                .andExpect(jsonPath("$[1].vigenteAte").exists())
                .andExpect(jsonPath("$[2].preco").value(25.90)).andExpect(jsonPath("$[2].vigenteAte").exists());

        Integer vigentes = jdbc.queryForObject("select count(*) from produto_preco where produto_id = ?::uuid and vigente_ate is null", Integer.class, id);
        assertThat(vigentes).isEqualTo(1);
    }

    @Test
    void historicoDePrecosNaoPodeSerApagadoNemReescritoNoBanco() throws Exception {
        JsonNode p = criar(gerente, loja1, "ARZ-5", "Arroz 5kg", "UN", "25.90");
        alterarPreco(p.get("id").asText(), "27.50", null).andExpect(status().isOk());
        org.junit.jupiter.api.Assertions.assertThrows(Exception.class, () -> jdbc.update("delete from produto_preco"));
        org.junit.jupiter.api.Assertions.assertThrows(Exception.class, () -> jdbc.update("update produto_preco set preco = 1.00"));
    }

    @Test
    void precoInvalidoOuIgualAoVigenteERecusado() throws Exception {
        JsonNode p = criar(gerente, loja1, "ARZ-5", "Arroz 5kg", "UN", "25.90");
        String id = p.get("id").asText();
        alterarPreco(id, "25.90", null).andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("PRECO_SEM_ALTERACAO"));
        alterarPreco(id, "0", null).andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("PRECO_INVALIDO"));
        alterarPreco(id, "-1.00", null).andExpect(status().isBadRequest());
        alterarPreco(id, "10.999", null).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/lojas/{l}/produtos/{p}/precos", loja1, id).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$", hasSize(1)));
    }

    // ---------- códigos: remover e reutilizar ----------

    @Test
    void codigoRemovidoPodeSerReutilizadoEMudancasSaoAuditadas() throws Exception {
        JsonNode a = criar(gerente, loja1, "A-1", "Produto A", "UN", "1.50", "111");
        String idA = a.get("id").asText();
        String codigoId = a.get("codigos").get(0).get("id").asText();
        mvc.perform(delete("/api/v1/lojas/{l}/produtos/{p}/codigos/{c}", loja1, idA, codigoId).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk()).andExpect(jsonPath("$.codigos", hasSize(0)));
        JsonNode b = criar(gerente, loja1, "B-1", "Produto B", "KG", "3.00", "111");
        assertThat(b.get("codigos")).hasSize(1);

        Integer auditadas = jdbc.queryForObject(
                "select count(*) from auditoria where loja_id = ? and acao in ('PRODUTO_CRIADO','CODIGO_REMOVIDO')", Integer.class, loja1);
        assertThat(auditadas).isEqualTo(3);
    }

    // ---------- acesso por loja e permissão ----------

    @Test
    void lojasSaoIsoladasEPermissoesSaoAplicadasNaApi() throws Exception {
        JsonNode p = criar(gerente, loja1, "ARZ-5", "Arroz 5kg", "UN", "25.90", "7891000100103");
        String id = p.get("id").asText();
        String gerente2 = entrar(criarUsuario(loja2, PerfisPadrao.GERENTE), loja2);

        // a mesma identificação pode existir em outra loja
        criar(gerente2, loja2, "ARZ-5", "Arroz 5kg", "UN", "30.00", "7891000100103");
        mvc.perform(get("/api/v1/lojas/{l}/produtos/codigo/{c}", loja2, "7891000100103").header("Authorization", "Bearer " + gerente2))
                .andExpect(jsonPath("$.preco").value(30.00));

        // sessão da loja 2 não enxerga nem altera a loja 1
        mvc.perform(get("/api/v1/lojas/{l}/produtos", loja1).header("Authorization", "Bearer " + gerente2)).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/lojas/{l}/produtos", loja1).header("Authorization", "Bearer " + gerente2)
                        .contentType(MediaType.APPLICATION_JSON).content(corpoProduto("X", "X", "UN", "1.00")))
                .andExpect(status().isForbidden());
        // produto da loja 1 consultado pela rota da loja 2 não existe
        mvc.perform(get("/api/v1/lojas/{l}/produtos/{p}", loja2, id).header("Authorization", "Bearer " + gerente2)).andExpect(status().isNotFound());
        alterarComToken(gerente2, loja2, id, "1.00").andExpect(status().isNotFound());

        // operador de caixa consulta (PDV) mas não altera; estoquista também consulta
        String caixa = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        mvc.perform(get("/api/v1/lojas/{l}/produtos/codigo/{c}", loja1, "7891000100103").header("Authorization", "Bearer " + caixa))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/lojas/{l}/produtos", loja1).header("Authorization", "Bearer " + caixa)
                        .contentType(MediaType.APPLICATION_JSON).content(corpoProduto("X", "X", "UN", "1.00")))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.codigo").value("ACESSO_NEGADO"));
        alterarComToken(caixa, loja1, id, "1.00").andExpect(status().isForbidden());

        mvc.perform(get("/api/v1/lojas/{l}/produtos", loja1)).andExpect(status().isUnauthorized());
    }

    @Test
    void perfilSemAcessoAoCatalogoNaoConsulta() throws Exception {
        UUID semCatalogo = UUID.randomUUID();
        jdbc.update("insert into perfil (id, loja_id, nome) values (?,?,?)", semCatalogo, loja1, "Somente relatórios");
        jdbc.update("insert into perfil_permissao (perfil_id, permissao) values (?, 'RELATORIO_CONSULTAR')", semCatalogo);
        String token = entrar(criarUsuarioComPerfil(loja1, semCatalogo), loja1);
        mvc.perform(get("/api/v1/lojas/{l}/produtos", loja1).header("Authorization", "Bearer " + token)).andExpect(status().isForbidden());
    }

    // ---------- auxiliares ----------

    void busca(String q, int esperado, String sku) throws Exception {
        ResultActions r = mvc.perform(get("/api/v1/lojas/{l}/produtos", loja1).param("q", q).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(esperado)));
        if (sku != null) r.andExpect(jsonPath("$[0].sku").value(sku));
    }

    // ---------- MERC-REV-023: listagem operacional com saldo, mínimo, filtro e ordem ----------

    @Test
    void listagemFiltraEOrdenaPeloEstoqueEContaOsResultados() throws Exception {
        String normal = criar(gerente, loja1, "N-1", "Normal", "UN", "3.00").get("id").asText();
        String baixo = criar(gerente, loja1, "B-1", "Baixo", "UN", "9.00").get("id").asText();
        String zerado = criar(gerente, loja1, "Z-1", "Zerado", "UN", "1.00").get("id").asText();
        estoque(loja1, normal, "20", "5");
        estoque(loja1, baixo, "2", "5");

        assertThat(skus("")).containsExactly("B-1", "N-1", "Z-1");
        assertThat(skus("?estoque=BAIXO")).containsExactly("B-1");
        assertThat(skus("?estoque=ESGOTADO")).containsExactly("Z-1");
        assertThat(skus("?ordem=PRECO")).containsExactly("Z-1", "N-1", "B-1");
        assertThat(skus("?ordem=SALDO")).containsExactly("Z-1", "B-1", "N-1");

        listar(gerente, "/resumo").andExpect(status().isOk()).andExpect(jsonPath("$.total").value(3));
        listar(gerente, "/resumo?estoque=BAIXO").andExpect(jsonPath("$.total").value(1));
        listar(gerente, "/resumo?q=zera").andExpect(jsonPath("$.total").value(1));

        mvc.perform(get("/api/v1/lojas/{l}/estoque/saldos?produtoId={a}&produtoId={b}", loja1, baixo, zerado)
                        .header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].quantidade").value(2.0)).andExpect(jsonPath("$[0].estoqueMinimo").value(5.0))
                .andExpect(jsonPath("$[1].quantidade").value(0)).andExpect(jsonPath("$[1].estoqueMinimo").value(0));
    }

    @Test
    void operadorDeCaixaNaoFiltraNemOrdenaPeloEstoque() throws Exception {
        String caixa = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        listar(caixa, "").andExpect(status().isOk());
        listar(caixa, "?estoque=BAIXO").andExpect(status().isForbidden());
        listar(caixa, "?ordem=SALDO").andExpect(status().isForbidden());
        listar(caixa, "/resumo?estoque=ESGOTADO").andExpect(status().isForbidden());
        listar(gerente, "?ordem=OUTRA").andExpect(status().isBadRequest());
    }

    // ---------- categoria: opcional, filtra a listagem e é isolada por loja ----------

    @Test
    void categoriaFiltraAListagemReaproveitaAGrafiaENaoSePerdeSemOCampo() throws Exception {
        String suco = comCategoria("S-1", "Suco", "  Bebidas ").get("id").asText();
        assertThat(comCategoria("R-1", "Refrigerante", "BEBIDAS").get("categoria").asText()).isEqualTo("Bebidas");
        comCategoria("A-1", "Arroz", "Mercearia");
        assertThat(criar(gerente, loja1, "X-1", "Sem categoria", "UN", "1.00").get("categoria").isNull()).isTrue();

        assertThat(skus("?categoria=bebidas")).containsExactly("R-1", "S-1");
        listar(gerente, "/resumo?categoria=Bebidas").andExpect(jsonPath("$.total").value(2));
        listar(gerente, "/categorias").andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0]").value("Bebidas")).andExpect(jsonPath("$[1]").value("Mercearia"));
        String outra = entrar(criarUsuario(loja2, PerfisPadrao.GERENTE), loja2);
        mvc.perform(get("/api/v1/lojas/{l}/produtos/categorias", loja2).header("Authorization", "Bearer " + outra))
                .andExpect(jsonPath("$", hasSize(0)));
        listar(outra, "/categorias").andExpect(status().isForbidden());

        // cliente antigo não envia o campo: a categoria fica; texto vazio remove
        alterar(suco, "").andExpect(status().isOk()).andExpect(jsonPath("$.categoria").value("Bebidas"));
        alterar(suco, ",\"categoria\":\"\"").andExpect(status().isOk()).andExpect(jsonPath("$.categoria").isEmpty());
        alterar(suco, ",\"categoria\":\"" + "x".repeat(61) + "\"").andExpect(status().isBadRequest());
    }

    private JsonNode comCategoria(String sku, String descricao, String categoria) throws Exception {
        String corpo = corpoProduto(sku, descricao, "UN", "2.00").replaceFirst("\\{", "{\"categoria\":\"" + categoria + "\",");
        var r = mvc.perform(post("/api/v1/lojas/{l}/produtos", loja1).header("Authorization", "Bearer " + gerente)
                        .contentType(MediaType.APPLICATION_JSON).content(corpo))
                .andExpect(status().isCreated()).andReturn().getResponse();
        return new com.fasterxml.jackson.databind.ObjectMapper().readTree(r.getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    }

    private ResultActions alterar(String produtoId, String extra) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .put("/api/v1/lojas/{l}/produtos/{p}", loja1, produtoId).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"descricao\":\"Suco\",\"unidade\":\"UN\",\"ativo\":true" + extra + "}"));
    }

    ResultActions listar(String token, String sufixo) throws Exception {
        return mvc.perform(get("/api/v1/lojas/" + loja1 + "/produtos" + sufixo).header("Authorization", "Bearer " + token));
    }

    List<String> skus(String sufixo) throws Exception {
        return corpo(listar(gerente, sufixo).andExpect(status().isOk())).findValuesAsText("sku");
    }

    void estoque(UUID loja, String produto, String saldo, String minimo) {
        jdbc.update("insert into estoque_saldo (produto_id, loja_id, quantidade) values (?::uuid, ?, ?::numeric)", produto, loja, saldo);
        jdbc.update("insert into produto_estoque_politica (produto_id, loja_id, estoque_minimo, atualizado_por) "
                + "values (?::uuid, ?, ?::numeric, (select usuario_id from vinculo_loja where loja_id = ? limit 1))", produto, loja, minimo, loja);
    }

    ResultActions alterarPreco(String id, String preco, String motivo) throws Exception {
        return alterarComToken(gerente, loja1, id, preco, motivo);
    }

    ResultActions alterarComToken(String token, UUID loja, String id, String preco) throws Exception {
        return alterarComToken(token, loja, id, preco, null);
    }

    ResultActions alterarComToken(String token, UUID loja, String id, String preco, String motivo) throws Exception {
        String corpo = "{\"preco\":" + preco + (motivo == null ? "" : ",\"motivo\":\"" + motivo + "\"") + "}";
        return mvc.perform(put("/api/v1/lojas/{l}/produtos/{p}/preco", loja, id).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    String corpoProduto(String sku, String descricao, String unidade, String preco, String... codigosJson) {
        String codigos = codigosJson.length == 0 ? "" : ",\"codigos\":[" + String.join(",", codigosJson) + "]";
        return "{\"sku\":\"" + sku + "\",\"descricao\":\"" + descricao + "\",\"unidade\":\"" + unidade + "\",\"preco\":" + preco + codigos + "}";
    }

    JsonNode criar(String token, UUID loja, String sku, String descricao, String unidade, String preco, String... codigos) throws Exception {
        String[] aspas = java.util.Arrays.stream(codigos).map(c -> "\"" + c + "\"").toArray(String[]::new);
        return corpo(mvc.perform(post("/api/v1/lojas/{l}/produtos", loja).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(corpoProduto(sku, descricao, unidade, preco, aspas)))
                .andExpect(status().isCreated()));
    }

    UUID novaLoja(String nome) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into loja (id, nome) values (?, ?)", id, nome);
        perfisPadrao.garantir(id);
        return id;
    }

    String criarUsuario(UUID loja, String perfil) {
        UUID perfilId = jdbc.queryForObject("select id from perfil where loja_id = ? and nome = ?", UUID.class, loja, perfil);
        return criarUsuarioComPerfil(loja, perfilId);
    }

    String criarUsuarioComPerfil(UUID loja, UUID perfilId) {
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
