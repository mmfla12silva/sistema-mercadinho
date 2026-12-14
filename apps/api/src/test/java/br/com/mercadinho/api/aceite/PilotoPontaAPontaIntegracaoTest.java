package br.com.mercadinho.api.aceite;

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
 * Aceite do piloto (QA-02, #32), lado API: a loja simula do pedido de compra ao fechamento do caixa. Cobre o que um
 * teste automatizado consegue provar: recebimento parcial, obrigação a pagar com baixa e estorno, vendas e
 * reenvios simultâneos, devolução e fechamento com diferença zero, e as invariantes entre estoque, caixa e auditoria.
 * Falha de periférico, reconexão no aparelho e aceite das pessoas não são código: ficam em
 * {@code docs/aceite-producao.md}. Dados sintéticos; PostgreSQL isolado com as migrações Flyway reais.
 */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class PilotoPontaAPontaIntegracaoTest {

    static final String SENHA = "senha-de-teste-123";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired PerfisPadrao perfisPadrao;
    @Autowired ObjectMapper json;

    UUID loja;
    UUID outraLoja;
    String gerente;
    String estoquista;
    String caixa;
    String gerenteOutraLoja;
    UUID fornecedor;
    UUID arroz; // UN, R$ 10,00, custo do pedido R$ 6,00

    @BeforeEach
    void cenario() throws Exception {
        loja = novaLoja("Loja piloto");
        outraLoja = novaLoja("Outra loja");
        gerente = entrar(criarUsuario(loja, PerfisPadrao.GERENTE), loja);
        estoquista = entrar(criarUsuario(loja, PerfisPadrao.ESTOQUISTA), loja);
        caixa = entrar(criarUsuario(loja, PerfisPadrao.OPERADOR_CAIXA), loja);
        gerenteOutraLoja = entrar(criarUsuario(outraLoja, PerfisPadrao.GERENTE), outraLoja);
        fornecedor = UUID.fromString(corpo(mvc.perform(post("/api/v1/lojas/{l}/fornecedores", loja)
                .header("Authorization", "Bearer " + gerente).contentType(MediaType.APPLICATION_JSON)
                .content("{\"nome\":\"Atacado QA\",\"documento\":\"12345678000190\"}")).andExpect(status().isCreated())).get("id").asText());
        arroz = UUID.randomUUID();
        jdbc.update("insert into produto (id, loja_id, sku, descricao, unidade, preco_atual) values (?,?,?,?,?,?)",
                arroz, loja, "SKU-" + arroz, "Arroz 5kg", "UN", new BigDecimal("10.00"));
    }

    @Test
    void doPedidoDeCompraAoFechamentoDoCaixaAsInvariantesFecham() throws Exception {
        // 1. pedido de 100 un: o estoquista cria, não aprova; o gerente aprova
        JsonNode rascunho = corpo(mvc.perform(post("/api/v1/lojas/{l}/compras/pedidos", loja)
                .header("Authorization", "Bearer " + estoquista).contentType(MediaType.APPLICATION_JSON)
                .content("{\"fornecedorId\":\"" + fornecedor + "\",\"itens\":[{\"produtoId\":\"" + arroz
                        + "\",\"quantidade\":100,\"custoUnitario\":6.00}]}")).andExpect(status().isCreated()));
        String pedidoUrl = "/api/v1/lojas/" + loja + "/compras/pedidos/" + rascunho.get("id").asText();
        mvc.perform(post(pedidoUrl + "/aprovar").header("Authorization", "Bearer " + estoquista)).andExpect(status().isForbidden());
        JsonNode pedido = corpo(mvc.perform(post(pedidoUrl + "/aprovar").header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk()));
        String pedidoItem = pedido.get("itens").get(0).get("id").asText();

        // 2. entrega parcial de 60, reenviada: um único movimento; o saldo pendente segue em 40
        String entrega = "{\"chaveOperacao\":\"ent-1\",\"documentoRef\":\"NF 1\",\"itens\":[{\"pedidoItemId\":\"" + pedidoItem
                + "\",\"quantidade\":60,\"custoUnitario\":6.00}]}";
        mvc.perform(post(pedidoUrl + "/recebimentos").header("Authorization", "Bearer " + estoquista)
                .contentType(MediaType.APPLICATION_JSON).content(entrega)).andExpect(status().isCreated());
        mvc.perform(post(pedidoUrl + "/recebimentos").header("Authorization", "Bearer " + estoquista)
                .contentType(MediaType.APPLICATION_JSON).content(entrega)).andExpect(status().isOk());
        assertThat(saldo()).isEqualByComparingTo("60");
        mvc.perform(get(pedidoUrl).header("Authorization", "Bearer " + gerente)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PARCIAL")).andExpect(jsonPath("$.itens[0].quantidadePendente").value(40));

        // 3. obrigação a pagar do pedido, paga em parte e estornada; a obrigação nasce uma única vez
        LocalDate hoje = FusoDeTeste.hoje();
        String conta = "{\"pedidoId\":\"" + pedido.get("id").asText() + "\",\"chaveOperacao\":\"ob-1\",\"parcelas\":[{\"vencimento\":\""
                + hoje.plusDays(15) + "\",\"valor\":300.00},{\"vencimento\":\"" + hoje.plusDays(30) + "\",\"valor\":300.00}]}";
        JsonNode obrigacao = corpo(financeiro(gerente, "/contas-pagar/compras", conta).andExpect(status().isCreated()));
        financeiro(gerente, "/contas-pagar/compras", conta).andExpect(status().isOk());
        financeiro(gerente, "/contas-pagar/compras", conta.replace("ob-1", "ob-2")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("OBRIGACAO_JA_GERADA"));
        String contaUrl = "/api/v1/lojas/" + loja + "/financeiro/contas-pagar/" + obrigacao.get("id").asText();
        String parcela1 = obrigacao.get("parcelas").get(0).get("id").asText();
        JsonNode baixa = corpo(mvc.perform(post(contaUrl + "/parcelas/" + parcela1 + "/baixas").header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"chaveOperacao\":\"pg-1\",\"valor\":100.00,\"meio\":\"PIX\"}"))
                .andExpect(status().isCreated()));
        mvc.perform(post(contaUrl + "/baixas/" + baixa.get("baixa").get("id").asText() + "/estornos")
                .header("Authorization", "Bearer " + gerente).contentType(MediaType.APPLICATION_JSON)
                .content("{\"chaveOperacao\":\"es-1\",\"motivo\":\"Pagamento lançado na parcela errada\"}")).andExpect(status().isCreated());
        mvc.perform(get(contaUrl).header("Authorization", "Bearer " + gerente)).andExpect(status().isOk())
                .andExpect(jsonPath("$.saldo").value(600.00)).andExpect(jsonPath("$.situacao").value("ABERTA"));

        // 4. turno do caixa e vendas; o reenvio simultâneo da mesma venda vira uma só
        String turno = abrirTurno(caixa, "PDV-1", "100.00");
        String vendaUm = venda("v-1", turno, "2", "20.00");
        List<Integer> reenvios = emParalelo(6, i -> mvc.perform(post("/api/v1/lojas/{l}/vendas", loja)
                .header("Authorization", "Bearer " + caixa).contentType(MediaType.APPLICATION_JSON).content(vendaUm))
                .andReturn().getResponse().getStatus());
        assertThat(reenvios).allMatch(c -> c == 200 || c == 201).filteredOn(c -> c == 201).hasSize(1);
        assertThat(contagem("venda")).isEqualTo(1);
        assertThat(saldo()).isEqualByComparingTo("58");

        // 5. oito vendas diferentes ao mesmo tempo no mesmo produto: nenhuma baixa se perde
        List<Integer> simultaneas = emParalelo(8, i -> mvc.perform(post("/api/v1/lojas/{l}/vendas", loja)
                .header("Authorization", "Bearer " + caixa).contentType(MediaType.APPLICATION_JSON)
                .content(venda("sim-" + i, turno, "1", "10.00"))).andReturn().getResponse().getStatus());
        assertThat(simultaneas).allMatch(c -> c == 201);
        assertThat(saldo()).isEqualByComparingTo("50");

        // 6. devolução parcial da primeira venda pelo gerente (turno próprio), com dinheiro devolvido
        String turnoGerente = abrirTurno(gerente, "PDV-2", "50.00");
        JsonNode primeira = corpo(mvc.perform(get("/api/v1/lojas/{l}/vendas", loja).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk()));
        String vendaId = idDaVendaComTotal(primeira, "20.00");
        String itemId = corpo(mvc.perform(get("/api/v1/lojas/{l}/vendas/{v}", loja, vendaId).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk())).get("itens").get(0).get("id").asText();
        String devolucao = "{\"chaveOperacao\":\"dev-1\",\"turnoId\":\"" + turnoGerente + "\",\"motivo\":\"Embalagem rasgada\","
                + "\"itens\":[{\"vendaItemId\":\"" + itemId + "\",\"quantidade\":1,\"destino\":\"REVENDA\"}],"
                + "\"restituicoes\":[{\"meio\":\"DINHEIRO\",\"valor\":10.00}]}";
        mvc.perform(post("/api/v1/lojas/{l}/vendas/{v}/devolucoes", loja, vendaId).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content(devolucao)).andExpect(status().isCreated());
        mvc.perform(post("/api/v1/lojas/{l}/vendas/{v}/devolucoes", loja, vendaId).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content(devolucao)).andExpect(status().isOk());
        assertThat(saldo()).isEqualByComparingTo("51");

        // 7. fechamento: esperado = fundo + dinheiro das vendas; diferença zero; venda em turno fechado é recusada
        // o turno do caixa recebeu 20,00 + 8 x 10,00 = 100,00 em dinheiro; a devolução saiu do turno do gerente
        mvc.perform(get("/api/v1/lojas/{l}/caixa/turnos/{t}/conciliacao", loja, turno).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isOk()).andExpect(jsonPath("$.esperado").value(200.00));
        String fecha = "{\"chaveOperacao\":\"fecha-1\",\"valorContado\":200.00,\"justificativa\":\"Conferência do aceite\"}";
        mvc.perform(post("/api/v1/lojas/{l}/caixa/turnos/{t}/fechar", loja, turno).header("Authorization", "Bearer " + caixa)
                .contentType(MediaType.APPLICATION_JSON).content(fecha)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.diferenca").value(0));
        mvc.perform(post("/api/v1/lojas/{l}/caixa/turnos/{t}/fechar", loja, turno).header("Authorization", "Bearer " + caixa)
                .contentType(MediaType.APPLICATION_JSON).content(fecha)).andExpect(status().isOk());
        mvc.perform(post("/api/v1/lojas/{l}/vendas", loja).header("Authorization", "Bearer " + caixa)
                .contentType(MediaType.APPLICATION_JSON).content(venda("tarde", turno, "1", "10.00")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("TURNO_FECHADO"));

        // 8. invariantes: saldo = soma dos movimentos; nada vazou para a outra loja; as ações sensíveis foram auditadas
        assertThat(jdbc.queryForObject("select coalesce(sum(quantidade), 0) from estoque_movimento where produto_id = ?",
                BigDecimal.class, arroz)).isEqualByComparingTo(saldo());
        mvc.perform(get("/api/v1/lojas/{l}/vendas/{v}", loja, vendaId).header("Authorization", "Bearer " + gerenteOutraLoja))
                .andExpect(status().isForbidden());
        mvc.perform(get(pedidoUrl).header("Authorization", "Bearer " + gerenteOutraLoja)).andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'VENDA_DEVOLVIDA'",
                Integer.class, loja)).isEqualTo(1);
    }

    @Test
    void acessoRevogadoDerrubaASessaoNaHoraEOperadorNaoAcessaOQueNaoLheCabe() throws Exception {
        mvc.perform(get("/api/v1/lojas/{l}/financeiro/contas-pagar", loja).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/compras/pedidos", loja).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/auditoria", loja).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/auth/sessao").header("Authorization", "Bearer " + caixa)).andExpect(status().isOk());
        jdbc.update("delete from vinculo_loja where loja_id = ? and perfil_id = (select id from perfil where loja_id = ? and nome = ?)",
                loja, loja, PerfisPadrao.OPERADOR_CAIXA);
        mvc.perform(get("/api/v1/auth/sessao").header("Authorization", "Bearer " + caixa)).andExpect(status().isUnauthorized());
    }

    // ---------- apoio ----------

    interface Tarefa {
        int executar(int i) throws Exception;
    }

    List<Integer> emParalelo(int n, Tarefa tarefa) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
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
            return codigos;
        } finally {
            pool.shutdown();
        }
    }

    String venda(String chave, String turno, String qtd, String dinheiro) {
        return "{\"chaveOperacao\":\"" + chave + "\",\"turnoId\":\"" + turno + "\",\"itens\":[{\"produtoId\":\"" + arroz
                + "\",\"quantidade\":" + qtd + ",\"precoEsperado\":10.00}],\"pagamentos\":[{\"meio\":\"DINHEIRO\",\"valor\":"
                + dinheiro + "}]}";
    }

    String idDaVendaComTotal(JsonNode lista, String total) {
        JsonNode itens = lista.isArray() ? lista : lista.get("itens");
        for (JsonNode v : itens) {
            if (v.get("total").decimalValue().compareTo(new BigDecimal(total)) == 0) {
                return v.get("id").asText();
            }
        }
        throw new AssertionError("venda de " + total + " não encontrada");
    }

    ResultActions financeiro(String token, String caminho, String corpo) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/financeiro" + caminho, loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    String abrirTurno(String token, String terminal, String fundo) throws Exception {
        String corpo = "{\"chaveOperacao\":\"t-" + UUID.randomUUID() + "\",\"terminal\":\"" + terminal + "\",\"fundoInicial\":" + fundo + "}";
        return corpo(mvc.perform(post("/api/v1/lojas/{l}/caixa/turnos", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isCreated())).get("id").asText();
    }

    BigDecimal saldo() {
        return jdbc.query("select quantidade from estoque_saldo where produto_id = ?",
                rs -> rs.next() ? rs.getBigDecimal(1) : BigDecimal.ZERO, arroz);
    }

    int contagem(String tabela) {
        return jdbc.queryForObject("select count(*) from " + tabela + " where loja_id = ?", Integer.class, loja);
    }

    UUID novaLoja(String nome) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into loja (id, nome) values (?, ?)", id, nome);
        perfisPadrao.garantir(id);
        return id;
    }

    String criarUsuario(UUID lojaId, String perfil) {
        UUID perfilId = jdbc.queryForObject("select id from perfil where loja_id = ? and nome = ?", UUID.class, lojaId, perfil);
        UUID id = UUID.randomUUID();
        String email = id + "@teste.local";
        jdbc.update("insert into usuario (id, nome, email, senha_hash) values (?,?,?,?)", id, "Teste", email, encoder.encode(SENHA));
        jdbc.update("insert into vinculo_loja (id, usuario_id, loja_id, perfil_id) values (?,?,?,?)", UUID.randomUUID(), id, lojaId, perfilId);
        return email;
    }

    String entrar(String email, UUID lojaId) throws Exception {
        String corpo = "{\"email\":\"" + email + "\",\"senha\":\"" + SENHA + "\",\"lojaId\":\"" + lojaId + "\"}";
        String resp = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content(corpo))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(resp).get("token").asText();
    }

    JsonNode corpo(ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString());
    }
}
