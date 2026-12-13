package br.com.mercadinho.api.catalogo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import br.com.mercadinho.api.acesso.PerfisPadrao;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.UUID;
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

/** CAT-02: produto pesável, etiqueta de balança e embalagens. Dados sintéticos; PostgreSQL isolado. */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class BalancaEmbalagemIntegracaoTest {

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
    String caixa;
    String turno;

    @BeforeEach
    void cenario() throws Exception {
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
        gerente = entrar(criarUsuario(loja1, PerfisPadrao.GERENTE), loja1);
        caixa = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        turno = abrirTurno(caixa, "PDV-1", "100.00");
    }

    // ---------- etiqueta: leitura, venda fracionada, total, baixa e devolução ----------

    @Test
    void etiquetaDePesoVendeQuantidadeFracionadaConfereTotalBaixaEstoqueEAceitaDevolucaoParcial() throws Exception {
        perfilPeso("Balança A", "2", 6, 5, "KG", 3);
        JsonNode queijo = produtoPesavel("QJ-1", "Queijo prato", "KG", "40.00", "000123");
        UUID produto = UUID.fromString(queijo.get("id").asText());
        jdbc.update("insert into estoque_saldo (produto_id, loja_id, quantidade) values (?,?,?)", produto, loja1, new BigDecimal("5"));

        // etiqueta real: prefixo 2, PLU 000123, 0,350 kg
        String etiqueta = ean("2" + "000123" + "00350");
        JsonNode leitura = corpo(interpretar(caixa, etiqueta).andExpect(status().isOk()));
        assertThat(leitura.get("quantidade").decimalValue()).isEqualByComparingTo("0.350");
        assertThat(leitura.get("precoUnitario").decimalValue()).isEqualByComparingTo("40.00");
        assertThat(leitura.get("total").decimalValue()).isEqualByComparingTo("14.00");
        assertThat(leitura.get("saldoSuficiente").asBoolean()).isTrue();
        assertThat(leitura.get("produto").get("id").asText()).isEqualTo(produto.toString());

        // venda da quantidade lida: total, baixa e item guardam a fração
        JsonNode venda = corpo(vender(caixa, "v-1", "[" + item(produto, "0.350") + "]", "[" + pagamento("DINHEIRO", "20.00") + "]")
                .andExpect(status().isCreated()));
        assertThat(venda.get("total").decimalValue()).isEqualByComparingTo("14.00");
        assertThat(venda.get("itens").get(0).get("quantidade").decimalValue()).isEqualByComparingTo("0.350");
        assertThat(saldo(produto)).isEqualByComparingTo("4.650");

        // devolução parcial de 0,150 kg: valor proporcional e estoque de volta
        String vendaId = venda.get("id").asText();
        String itemId = venda.get("itens").get(0).get("id").asText();
        devolver(vendaId, "d-1", "[{\"vendaItemId\":\"" + itemId + "\",\"quantidade\":0.150,\"destino\":\"REVENDA\"}]",
                "[" + pagamento("DINHEIRO", "6.00") + "]").andExpect(status().isCreated());
        assertThat(saldo(produto)).isEqualByComparingTo("4.800");
        // o restante (0,200) também volta, fechando o valor original sem diferença de centavo
        devolver(vendaId, "d-2", "[{\"vendaItemId\":\"" + itemId + "\",\"quantidade\":0.200,\"destino\":\"REVENDA\"}]",
                "[" + pagamento("DINHEIRO", "8.00") + "]").andExpect(status().isCreated());
        assertThat(saldo(produto)).isEqualByComparingTo("5.000");
    }

    @Test
    void arredondamentoDoTotalUsaMeioParaCimaComTresCasasDeQuantidade() throws Exception {
        perfilPeso("Balança A", "2", 6, 5, "KG", 3);
        produtoPesavel("PR-1", "Presunto", "KG", "33.33", "7");
        // 0,345 kg x 33,33 = 11,49885 -> 11,50
        JsonNode l = corpo(interpretar(caixa, ean("2" + "000007" + "00345")).andExpect(status().isOk()));
        assertThat(l.get("quantidade").decimalValue()).isEqualByComparingTo("0.345");
        assertThat(l.get("total").decimalValue()).isEqualByComparingTo("11.50");
        // peso em gramas na etiqueta, produto em KG: 1250 g = 1,250 kg
        perfilPeso("Balança G", "27", 5, 5, "G", 0);
        JsonNode g = corpo(interpretar(caixa, ean("27" + "00007" + "01250")).andExpect(status().isOk()));
        assertThat(g.get("quantidade").decimalValue()).isEqualByComparingTo("1.250");
        assertThat(g.get("total").decimalValue()).isEqualByComparingTo("41.66"); // 41,6625
    }

    @Test
    void etiquetaComTotalCalculaQuantidadeEInformaDiferencaDeCentavos() throws Exception {
        perfilTotal("Balança preço", "25", 5, 5, 2);
        produtoPesavel("FR-1", "Frango", "KG", "40.00", "42");
        // R$ 10,01 / 40,00 = 0,25025 -> 0,250 kg -> 10,00 (1 centavo abaixo do impresso)
        JsonNode l = corpo(interpretar(caixa, ean("25" + "00042" + "01001")).andExpect(status().isOk()));
        assertThat(l.get("quantidade").decimalValue()).isEqualByComparingTo("0.250");
        assertThat(l.get("total").decimalValue()).isEqualByComparingTo("10.00");
        assertThat(l.get("totalEtiqueta").decimalValue()).isEqualByComparingTo("10.01");
        assertThat(l.get("diferencaCentavos").decimalValue()).isEqualByComparingTo("1");
    }

    @Test
    void etiquetaInvalidaOuDeOutroTipoEhTratadaComErroExplicado() throws Exception {
        perfilPeso("Balança A", "2", 6, 5, "KG", 3);
        JsonNode queijo = produtoPesavel("QJ-1", "Queijo", "KG", "40.00", "123");
        UUID produto = UUID.fromString(queijo.get("id").asText());

        // dígito verificador errado
        String boa = ean("2" + "000123" + "00350");
        String ruim = boa.substring(0, 12) + ((boa.charAt(12) - '0' + 1) % 10);
        interpretar(caixa, ruim).andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("ETIQUETA_DIGITO_INVALIDO"));
        // código comum de produto (não segue nenhum layout): o PDV trata como código de barras
        interpretar(caixa, "7891000100103").andExpect(status().isNotFound()).andExpect(jsonPath("$.codigo").value("ETIQUETA_NAO_RECONHECIDA"));
        interpretar(caixa, "123").andExpect(status().isNotFound()).andExpect(jsonPath("$.codigo").value("ETIQUETA_NAO_RECONHECIDA"));
        // peso zero e PLU sem produto
        interpretar(caixa, ean("2" + "000123" + "00000")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("ETIQUETA_INVALIDA"));
        interpretar(caixa, ean("2" + "000999" + "00350")).andExpect(status().isNotFound()).andExpect(jsonPath("$.codigo").value("PRODUTO_NAO_ENCONTRADO"));
        // produto inativo deixa de ser lido
        mvc.perform(put("/api/v1/lojas/{l}/produtos/{p}", loja1, produto).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"descricao\":\"Queijo\",\"unidade\":\"KG\",\"ativo\":false,\"pesavel\":true,\"codigoBalanca\":\"123\"}"))
                .andExpect(status().isOk());
        interpretar(caixa, boa).andExpect(status().isNotFound());
    }

    @Test
    void saldoInsuficienteEhInformadoNaLeitura() throws Exception {
        perfilPeso("Balança A", "2", 6, 5, "KG", 3);
        JsonNode queijo = produtoPesavel("QJ-1", "Queijo", "KG", "40.00", "123");
        jdbc.update("insert into estoque_saldo (produto_id, loja_id, quantidade) values (?,?,?)",
                UUID.fromString(queijo.get("id").asText()), loja1, new BigDecimal("0.200"));
        JsonNode l = corpo(interpretar(caixa, ean("2" + "000123" + "00350")).andExpect(status().isOk()));
        assertThat(l.get("saldoSuficiente").asBoolean()).isFalse();
        assertThat(l.get("saldo").decimalValue()).isEqualByComparingTo("0.200");
    }

    @Test
    void cadastroDePesavelEPerfisSaoValidadosEIsoladosPorLoja() throws Exception {
        // pesável exige KG/G e código de balança; PLU não se repete na loja
        mvc.perform(post("/api/v1/lojas/{l}/produtos", loja1).header("Authorization", "Bearer " + gerente)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sku\":\"X\",\"descricao\":\"X\",\"unidade\":\"UN\",\"preco\":1.00,\"pesavel\":true,\"codigoBalanca\":\"5\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("PESAVEL_UNIDADE_INVALIDA"));
        mvc.perform(post("/api/v1/lojas/{l}/produtos", loja1).header("Authorization", "Bearer " + gerente)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sku\":\"X\",\"descricao\":\"X\",\"unidade\":\"KG\",\"preco\":1.00,\"pesavel\":true}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("CODIGO_BALANCA_INVALIDO"));
        produtoPesavel("A", "A", "KG", "1.00", "000005");
        mvc.perform(post("/api/v1/lojas/{l}/produtos", loja1).header("Authorization", "Bearer " + gerente)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sku\":\"B\",\"descricao\":\"B\",\"unidade\":\"KG\",\"preco\":1.00,\"pesavel\":true,\"codigoBalanca\":\"5\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("CODIGO_BALANCA_DUPLICADO"));

        // perfil: layout precisa fechar 13 posições; operador de caixa não cadastra
        postar(gerente, "/api/v1/lojas/" + loja1 + "/balanca/perfis",
                "{\"nome\":\"Ruim\",\"equipamento\":\"Modelo\",\"prefixo\":\"2\",\"tamanhoCodigo\":6,\"tamanhoValor\":4,\"tipoValor\":\"PESO\",\"unidadePeso\":\"KG\",\"casasValor\":3}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("PERFIL_BALANCA_INVALIDO"));
        postar(caixa, "/api/v1/lojas/" + loja1 + "/balanca/perfis", corpoPerfil("Caixa", "2", 6, 5, "KG", 3))
                .andExpect(status().isForbidden());
        perfilPeso("Balança A", "2", 6, 5, "KG", 3);
        postar(gerente, "/api/v1/lojas/" + loja1 + "/balanca/perfis", corpoPerfil("Outra", "2", 6, 5, "KG", 3))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("PERFIL_BALANCA_DUPLICADO"));

        // a outra loja não enxerga perfil nem produto
        String gerente2 = entrar(criarUsuario(loja2, PerfisPadrao.GERENTE), loja2);
        mvc.perform(post("/api/v1/lojas/{l}/balanca/etiquetas/interpretar", loja2).header("Authorization", "Bearer " + gerente2)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"codigo\":\"" + ean("2" + "000005" + "00100") + "\"}"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.codigo").value("ETIQUETA_NAO_RECONHECIDA"));
        mvc.perform(get("/api/v1/lojas/{l}/balanca/perfis", loja1).header("Authorization", "Bearer " + gerente2)).andExpect(status().isForbidden());
    }

    // ---------- embalagens ----------

    @Test
    void receberCaixaConverteParaUnidadesPreservaHistoricoEPermiteVenderUnidades() throws Exception {
        JsonNode refri = criarProduto("RF-1", "Refrigerante lata", "UN", "5.00");
        UUID produto = UUID.fromString(refri.get("id").asText());
        JsonNode comEmb = postarJson(gerente, "/api/v1/lojas/" + loja1 + "/produtos/" + produto + "/embalagens",
                "{\"nome\":\"Caixa com 12\",\"tipo\":\"CX\",\"fator\":12}", 201);
        UUID caixa12 = UUID.fromString(comEmb.get("embalagens").get(0).get("id").asText());

        // 3 caixas a R$ 24,00 cada: entram 36 unidades a R$ 2,00
        String corpoReceb = "{\"chaveOperacao\":\"r-1\",\"itens\":[{\"produtoId\":\"" + produto + "\",\"quantidade\":3,\"custoUnitario\":24.00,\"embalagemId\":\"" + caixa12 + "\"}]}";
        JsonNode rec = postarJson(gerente, "/api/v1/lojas/" + loja1 + "/estoque/recebimentos", corpoReceb, 201);
        JsonNode item = rec.get("itens").get(0);
        assertThat(item.get("quantidade").decimalValue()).isEqualByComparingTo("36");
        assertThat(item.get("custoUnitario").decimalValue()).isEqualByComparingTo("2.0000");
        assertThat(item.get("embalagem").get("quantidadeEmbalagens").decimalValue()).isEqualByComparingTo("3");
        assertThat(item.get("embalagem").get("fator").decimalValue()).isEqualByComparingTo("12");
        assertThat(item.get("embalagem").get("nome").asText()).isEqualTo("Caixa com 12");
        assertThat(saldo(produto)).isEqualByComparingTo("36");

        // reenvio da mesma operação não entra de novo
        postarJson(gerente, "/api/v1/lojas/" + loja1 + "/estoque/recebimentos", corpoReceb, 200);
        assertThat(saldo(produto)).isEqualByComparingTo("36");

        // vender unidades baixa o saldo na mesma unidade
        corpo(vender(caixa, "v-1", "[" + item(produto, "5") + "]", "[" + pagamento("DINHEIRO", "25.00") + "]").andExpect(status().isCreated()));
        assertThat(saldo(produto)).isEqualByComparingTo("31");

        // mudar o fator vale só para o futuro: o recebimento confirmado guarda 12 e 36
        mvc.perform(put("/api/v1/lojas/{l}/produtos/{p}/embalagens/{e}", loja1, produto, caixa12).header("Authorization", "Bearer " + gerente)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"nome\":\"Caixa com 12\",\"tipo\":\"CX\",\"fator\":6}"))
                .andExpect(status().isOk());
        JsonNode antigo = corpo(mvc.perform(get("/api/v1/lojas/{l}/estoque/recebimentos/{r}", loja1, rec.get("id").asText())
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        assertThat(antigo.get("itens").get(0).get("quantidade").decimalValue()).isEqualByComparingTo("36");
        assertThat(antigo.get("itens").get(0).get("embalagem").get("fator").decimalValue()).isEqualByComparingTo("12");
        JsonNode novo = postarJson(gerente, "/api/v1/lojas/" + loja1 + "/estoque/recebimentos",
                "{\"chaveOperacao\":\"r-2\",\"itens\":[{\"produtoId\":\"" + produto + "\",\"quantidade\":1,\"custoUnitario\":12.00,\"embalagemId\":\"" + caixa12 + "\"}]}", 201);
        assertThat(novo.get("itens").get(0).get("quantidade").decimalValue()).isEqualByComparingTo("6");
        assertThat(saldo(produto)).isEqualByComparingTo("37");
        // o movimento de estoque segue em unidades
        assertThat(jdbc.queryForObject("select sum(quantidade) from estoque_movimento where produto_id = ?", BigDecimal.class, produto))
                .isEqualByComparingTo("37");
    }

    @Test
    void embalagemInvalidaOuDeOutroProdutoERecusada() throws Exception {
        JsonNode a = criarProduto("A", "Produto A", "UN", "5.00");
        JsonNode b = criarProduto("B", "Produto B", "UN", "5.00");
        String pa = a.get("id").asText();
        String pb = b.get("id").asText();
        String url = "/api/v1/lojas/" + loja1 + "/produtos/" + pa + "/embalagens";

        // unidade inteira não aceita fator fracionado; fator deve ser positivo; tipo restrito a CX/PCT
        postar(gerente, url, "{\"nome\":\"Cx\",\"tipo\":\"CX\",\"fator\":2.5}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("FATOR_INVALIDO"));
        postar(gerente, url, "{\"nome\":\"Cx\",\"tipo\":\"CX\",\"fator\":0}").andExpect(status().isBadRequest());
        postar(gerente, url, "{\"nome\":\"Cx\",\"tipo\":\"UN\",\"fator\":2}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("EMBALAGEM_INVALIDA"));
        postar(gerente, url, "{\"nome\":\"Cx\",\"tipo\":\"CX\",\"fator\":6}").andExpect(status().isCreated());
        postar(gerente, url, "{\"nome\":\"cx\",\"tipo\":\"CX\",\"fator\":8}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("EMBALAGEM_DUPLICADA"));
        postar(caixa, url, "{\"nome\":\"Pct\",\"tipo\":\"PCT\",\"fator\":3}").andExpect(status().isForbidden());

        // embalagem de A não serve ao recebimento de B nem a embalagem inativa
        UUID embA = UUID.fromString(corpo(mvc.perform(get("/api/v1/lojas/{l}/produtos/{p}", loja1, pa).header("Authorization", "Bearer " + gerente)))
                .get("embalagens").get(0).get("id").asText());
        postar(gerente, "/api/v1/lojas/" + loja1 + "/estoque/recebimentos",
                "{\"chaveOperacao\":\"r-x\",\"itens\":[{\"produtoId\":\"" + pb + "\",\"quantidade\":1,\"custoUnitario\":1,\"embalagemId\":\"" + embA + "\"}]}")
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.codigo").value("EMBALAGEM_NAO_ENCONTRADA"));
        assertThat(jdbc.queryForObject("select count(*) from recebimento where loja_id = ?", Integer.class, loja1)).isZero();
        mvc.perform(put("/api/v1/lojas/{l}/produtos/{p}/embalagens/{e}", loja1, pa, embA).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"nome\":\"Cx\",\"tipo\":\"CX\",\"fator\":6,\"ativo\":false}")).andExpect(status().isOk());
        postar(gerente, "/api/v1/lojas/" + loja1 + "/estoque/recebimentos",
                "{\"chaveOperacao\":\"r-y\",\"itens\":[{\"produtoId\":\"" + pa + "\",\"quantidade\":1,\"custoUnitario\":1,\"embalagemId\":\"" + embA + "\"}]}")
                .andExpect(status().isNotFound());
    }

    // ---------- auxiliares ----------

    /** Completa o código de 12 dígitos com o dígito verificador EAN-13. */
    static String ean(String doze) {
        int soma = 0;
        for (int i = 0; i < 12; i++) {
            soma += (doze.charAt(i) - '0') * (i % 2 == 0 ? 1 : 3);
        }
        return doze + (10 - soma % 10) % 10;
    }

    String corpoPerfil(String nome, String prefixo, int codigo, int valor, String unidade, int casas) {
        return "{\"nome\":\"" + nome + "\",\"equipamento\":\"Balança modelo homologado\",\"prefixo\":\"" + prefixo + "\",\"tamanhoCodigo\":" + codigo
                + ",\"tamanhoValor\":" + valor + ",\"tipoValor\":\"PESO\",\"unidadePeso\":\"" + unidade + "\",\"casasValor\":" + casas + "}";
    }

    void perfilPeso(String nome, String prefixo, int codigo, int valor, String unidade, int casas) throws Exception {
        postar(gerente, "/api/v1/lojas/" + loja1 + "/balanca/perfis", corpoPerfil(nome, prefixo, codigo, valor, unidade, casas))
                .andExpect(status().isCreated());
    }

    void perfilTotal(String nome, String prefixo, int codigo, int valor, int casas) throws Exception {
        postar(gerente, "/api/v1/lojas/" + loja1 + "/balanca/perfis",
                "{\"nome\":\"" + nome + "\",\"equipamento\":\"Balança modelo homologado\",\"prefixo\":\"" + prefixo + "\",\"tamanhoCodigo\":" + codigo
                        + ",\"tamanhoValor\":" + valor + ",\"tipoValor\":\"TOTAL\",\"casasValor\":" + casas + "}")
                .andExpect(status().isCreated());
    }

    JsonNode produtoPesavel(String sku, String descricao, String unidade, String preco, String plu) throws Exception {
        return postarJson(gerente, "/api/v1/lojas/" + loja1 + "/produtos",
                "{\"sku\":\"" + sku + "\",\"descricao\":\"" + descricao + "\",\"unidade\":\"" + unidade + "\",\"preco\":" + preco
                        + ",\"pesavel\":true,\"codigoBalanca\":\"" + plu + "\"}", 201);
    }

    JsonNode criarProduto(String sku, String descricao, String unidade, String preco) throws Exception {
        return postarJson(gerente, "/api/v1/lojas/" + loja1 + "/produtos",
                "{\"sku\":\"" + sku + "\",\"descricao\":\"" + descricao + "\",\"unidade\":\"" + unidade + "\",\"preco\":" + preco + "}", 201);
    }

    ResultActions interpretar(String token, String codigo) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/balanca/etiquetas/interpretar", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"codigo\":\"" + codigo + "\"}"));
    }

    ResultActions postar(String token, String url, String corpo) throws Exception {
        return mvc.perform(post(url).header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    JsonNode postarJson(String token, String url, String corpo, int esperado) throws Exception {
        return corpo(postar(token, url, corpo).andExpect(status().is(esperado)));
    }

    String item(UUID produto, String qtd) {
        return "{\"produtoId\":\"" + produto + "\",\"quantidade\":" + qtd + "}";
    }

    String pagamento(String meio, String valor) {
        return "{\"meio\":\"" + meio + "\",\"valor\":" + valor + "}";
    }

    ResultActions vender(String token, String chave, String itens, String pagamentos) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"turnoId\":\"" + turno + "\",\"itens\":" + itens + ",\"pagamentos\":" + pagamentos + "}";
        return mvc.perform(post("/api/v1/lojas/{l}/vendas", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    ResultActions devolver(String vendaId, String chave, String itens, String restituicoes) throws Exception {
        String turnoGerente = abrirTurnoSeNecessario();
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"turnoId\":\"" + turnoGerente + "\",\"motivo\":\"Cliente desistiu\",\"itens\":" + itens
                + ",\"restituicoes\":" + restituicoes + "}";
        return mvc.perform(post("/api/v1/lojas/{l}/vendas/{v}/devolucoes", loja1, vendaId).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    String turnoGerenteAberto;

    String abrirTurnoSeNecessario() throws Exception {
        if (turnoGerenteAberto == null) {
            turnoGerenteAberto = abrirTurno(gerente, "PDV-2", "100.00");
        }
        return turnoGerenteAberto;
    }

    String abrirTurno(String token, String terminal, String fundo) throws Exception {
        String corpo = "{\"chaveOperacao\":\"t-" + UUID.randomUUID() + "\",\"terminal\":\"" + terminal + "\",\"fundoInicial\":" + fundo + "}";
        return corpo(mvc.perform(post("/api/v1/lojas/{l}/caixa/turnos", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isCreated())).get("id").asText();
    }

    BigDecimal saldo(UUID produto) {
        return jdbc.queryForObject("select coalesce((select quantidade from estoque_saldo where produto_id = ?), 0)", BigDecimal.class, produto);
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
