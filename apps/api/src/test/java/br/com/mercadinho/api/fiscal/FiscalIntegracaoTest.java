package br.com.mercadinho.api.fiscal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import br.com.mercadinho.api.acesso.PerfisPadrao;
import br.com.mercadinho.api.fiscal.EmissorFiscalSimulado.Cenario;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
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
 * Matriz de homologação fiscal (FISC-01) contra o emissor simulado: emissão, rejeição, retorno incerto (com consulta
 * antes de reenviar), cancelamento e reprocessamento sem duplicar documento. Dados sintéticos; PostgreSQL isolado
 * com as migrações Flyway reais.
 */
@Testcontainers
@SpringBootTest(properties = "mercadinho.fiscal.emissor=simulado")
@AutoConfigureMockMvc
class FiscalIntegracaoTest {

    static final String SENHA = "senha-de-teste-123";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired PerfisPadrao perfisPadrao;
    @Autowired ObjectMapper json;
    @Autowired EmissorFiscalSimulado emissor;

    UUID loja1;
    UUID loja2;
    String caixa;
    String gerente;
    String outraLoja;
    String turnoCaixa;
    String turnoGerente;
    UUID arroz;

    @BeforeEach
    void cenario() throws Exception {
        emissor.reiniciar();
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
        caixa = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        gerente = entrar(criarUsuario(loja1, PerfisPadrao.GERENTE), loja1);
        outraLoja = entrar(criarUsuario(loja2, PerfisPadrao.GERENTE), loja2);
        arroz = novoProduto(loja1, "10.00", "50");
        turnoCaixa = abrirTurno(caixa, "PDV-1");
        turnoGerente = abrirTurno(gerente, "PDV-2");
    }

    // ---------- emissão ----------

    @Test
    void emissaoVinculaVendaDocumentoEStatusEReprocessarNaoDuplica() throws Exception {
        String venda = novaVenda("v-1");
        emitir(caixa, venda).andExpect(status().isOk())
                .andExpect(jsonPath("$.vendaId").value(venda))
                .andExpect(jsonPath("$.situacao").value("AUTORIZADO"))
                .andExpect(jsonPath("$.numeroFiscal").value("1"))
                .andExpect(jsonPath("$.chaveAcesso").isNotEmpty())
                .andExpect(jsonPath("$.tentativas").value(1))
                .andExpect(jsonPath("$.eventos[0].tipo").value("ENVIO"));

        // reprocessamento e reenvio: mesmo documento, nenhuma chamada nova ao emissor
        String correlacao = corpo(emitir(caixa, venda).andExpect(status().isOk())).get("correlacao").asText();
        emitir(caixa, venda).andExpect(status().isOk()).andExpect(jsonPath("$.situacao").value("AUTORIZADO"));
        assertThat(emissor.chamadasEmissao()).isEqualTo(1);
        assertThat(emissor.documentosCriados()).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from fiscal_documento where venda_id = ?::uuid", Integer.class, venda)).isEqualTo(1);
        assertThat(correlacao).startsWith("MERC-");

        mvc.perform(get("/api/v1/lojas/{l}/vendas/{v}/fiscal", loja1, venda).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isOk()).andExpect(jsonPath("$.situacao").value("AUTORIZADO"));
        assertThat(auditorias("FISCAL_AUTORIZADO")).isEqualTo(1);
    }

    @Test
    void rejeicaoFicaRegistradaECorrigidaReenviaSemDuplicarDocumento() throws Exception {
        String venda = novaVenda("v-1");
        emissor.programarEmissao(Cenario.REJEITAR);
        emitir(caixa, venda).andExpect(status().isOk())
                .andExpect(jsonPath("$.situacao").value("REJEITADO"))
                .andExpect(jsonPath("$.motivo").value(org.hamcrest.Matchers.containsString("Rejeição")));
        assertThat(emissor.documentosCriados()).isZero();

        // causa corrigida: novo envio com a mesma correlação
        emitir(caixa, venda).andExpect(status().isOk())
                .andExpect(jsonPath("$.situacao").value("AUTORIZADO"))
                .andExpect(jsonPath("$.tentativas").value(2));
        assertThat(emissor.documentosCriados()).isEqualTo(1);
        assertThat(contagem("fiscal_documento")).isEqualTo(1);
        assertThat(auditorias("FISCAL_REJEITADO")).isEqualTo(1);
    }

    // ---------- retorno incerto ----------

    @Test
    void retornoPerdidoAntesDoEmissorConsultaEReenviaUmaVez() throws Exception {
        String venda = novaVenda("v-1");
        emissor.programarEmissao(Cenario.PERDER_ANTES);
        emitir(caixa, venda).andExpect(status().isAccepted()).andExpect(jsonPath("$.situacao").value("INCERTO"));

        // a consulta vem antes do reenvio: o emissor não recebeu nada, então o reenvio é seguro
        emitir(caixa, venda).andExpect(status().isOk()).andExpect(jsonPath("$.situacao").value("AUTORIZADO"));
        assertThat(emissor.chamadasEmissao()).isEqualTo(2);
        assertThat(emissor.documentosCriados()).isEqualTo(1);
        assertThat(tiposDeEvento(venda)).containsSubsequence("ENVIO", "ENVIO", "CONSULTA", "ENVIO");
    }

    @Test
    void retornoPerdidoDepoisDoEmissorReconciliaPelaConsultaSemNovoEnvio() throws Exception {
        String venda = novaVenda("v-1");
        emissor.programarEmissao(Cenario.PERDER_DEPOIS);
        emitir(caixa, venda).andExpect(status().isAccepted()).andExpect(jsonPath("$.situacao").value("INCERTO"));

        emitir(caixa, venda).andExpect(status().isOk())
                .andExpect(jsonPath("$.situacao").value("AUTORIZADO"))
                .andExpect(jsonPath("$.numeroFiscal").value("1"));
        assertThat(emissor.chamadasEmissao()).isEqualTo(1); // nenhum segundo envio
        assertThat(emissor.documentosCriados()).isEqualTo(1);
        assertThat(auditorias("FISCAL_RECONCILIADO")).isEqualTo(1);
    }

    @Test
    void consultaIndisponivelNaoReenviaEMantemOEstadoIncerto() throws Exception {
        String venda = novaVenda("v-1");
        emissor.programarEmissao(Cenario.PERDER_DEPOIS);
        emitir(caixa, venda).andExpect(status().isAccepted());

        emissor.consultaIndisponivel(true);
        emitir(caixa, venda).andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("RETORNO_INCERTO"));
        assertThat(emissor.chamadasEmissao()).isEqualTo(1);
        assertThat(situacao(venda)).isEqualTo("INCERTO");

        // consulta manual quando o emissor volta
        emissor.consultaIndisponivel(false);
        mvc.perform(post("/api/v1/lojas/{l}/vendas/{v}/fiscal/consulta", loja1, venda).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isOk()).andExpect(jsonPath("$.situacao").value("AUTORIZADO"));
        assertThat(emissor.chamadasEmissao()).isEqualTo(1);
    }

    @Test
    void envioInterrompidoPorQuedaDoProcessoEhTratadoComoIncerto() throws Exception {
        String venda = novaVenda("v-1");
        emitir(caixa, venda).andExpect(status().isOk());
        // simula queda no meio de um envio antigo: o documento ficou ENVIANDO e o emissor tem o documento
        jdbc.update("update fiscal_documento set situacao = 'ENVIANDO', ultimo_envio_em = now() - interval '10 minutes' where venda_id = ?::uuid", venda);
        emitir(caixa, venda).andExpect(status().isOk()).andExpect(jsonPath("$.situacao").value("AUTORIZADO"));
        assertThat(emissor.chamadasEmissao()).isEqualTo(1);

        // envio recente ainda em curso: não dispara outro
        jdbc.update("update fiscal_documento set situacao = 'ENVIANDO', ultimo_envio_em = now() where venda_id = ?::uuid", venda);
        emitir(caixa, venda).andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("EMISSAO_EM_ANDAMENTO"));
    }

    @Test
    void emissoesSimultaneasGeramUmUnicoDocumento() throws Exception {
        String venda = novaVenda("v-1");
        ExecutorService pool = Executors.newFixedThreadPool(6);
        CountDownLatch largada = new CountDownLatch(1);
        List<Future<Integer>> futuros = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            futuros.add(pool.submit(() -> {
                largada.await();
                return emitir(caixa, venda).andReturn().getResponse().getStatus();
            }));
        }
        largada.countDown();
        for (Future<Integer> f : futuros) {
            assertThat(f.get()).isIn(200, 409);
        }
        pool.shutdown();
        assertThat(emissor.documentosCriados()).isEqualTo(1);
        assertThat(emissor.chamadasEmissao()).isEqualTo(1);
        assertThat(contagem("fiscal_documento")).isEqualTo(1);
        assertThat(situacao(venda)).isEqualTo("AUTORIZADO");
    }

    // ---------- cancelamento ----------

    @Test
    void cancelamentoExigeVendaCanceladaEDocumentoAutorizado() throws Exception {
        String venda = novaVenda("v-1");
        cancelarFiscal(gerente, venda).andExpect(status().isNotFound()).andExpect(jsonPath("$.codigo").value("DOCUMENTO_FISCAL_NAO_ENCONTRADO"));
        emitir(caixa, venda).andExpect(status().isOk());
        cancelarFiscal(gerente, venda).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CANCELAMENTO_EXIGE_VENDA_CANCELADA"));

        cancelarVenda(venda, "c-1");
        cancelarFiscal(gerente, venda).andExpect(status().isOk()).andExpect(jsonPath("$.situacao").value("CANCELADO"));
        // repetir não chama o emissor de novo e não muda nada
        cancelarFiscal(gerente, venda).andExpect(status().isOk()).andExpect(jsonPath("$.situacao").value("CANCELADO"));
        assertThat(auditorias("FISCAL_CANCELADO")).isEqualTo(1);
        // venda cancelada não volta a ser emitida nem reprocessada como nova
        emitir(caixa, venda).andExpect(status().isOk()).andExpect(jsonPath("$.situacao").value("CANCELADO"));
        assertThat(emissor.documentosCriados()).isEqualTo(1);
    }

    @Test
    void vendaCanceladaAntesDaEmissaoNaoGeraDocumento() throws Exception {
        String venda = novaVenda("v-1");
        cancelarVenda(venda, "c-1");
        emitir(caixa, venda).andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("VENDA_CANCELADA"));
        assertThat(contagem("fiscal_documento")).isZero();
        assertThat(emissor.chamadasEmissao()).isZero();
    }

    @Test
    void devolucaoParcialNaoCancelaODocumento() throws Exception {
        String venda = novaVenda("v-1", "2", "20.00");
        emitir(caixa, venda).andExpect(status().isOk());
        String item = jdbc.queryForObject("select id::text from venda_item where venda_id = ?::uuid", String.class, venda);
        String corpo = "{\"chaveOperacao\":\"d-1\",\"turnoId\":\"" + turnoGerente + "\",\"motivo\":\"Cliente desistiu\",\"itens\":[{\"vendaItemId\":\""
                + item + "\",\"quantidade\":1,\"destino\":\"REVENDA\"}],\"restituicoes\":[{\"meio\":\"DINHEIRO\",\"valor\":10.00}]}";
        mvc.perform(post("/api/v1/lojas/{l}/vendas/{v}/devolucoes", loja1, venda).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isCreated());
        cancelarFiscal(gerente, venda).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CANCELAMENTO_EXIGE_VENDA_CANCELADA"));
        assertThat(situacao(venda)).isEqualTo("AUTORIZADO");
    }

    @Test
    void cancelamentoRejeitadoMantemODocumentoAutorizadoEPodeSerRepetido() throws Exception {
        String venda = novaVenda("v-1");
        emitir(caixa, venda).andExpect(status().isOk());
        cancelarVenda(venda, "c-1");

        emissor.programarCancelamento(Cenario.REJEITAR);
        cancelarFiscal(gerente, venda).andExpect(status().isOk()).andExpect(jsonPath("$.situacao").value("AUTORIZADO"))
                .andExpect(jsonPath("$.motivo").value(org.hamcrest.Matchers.containsString("Cancelamento recusado")));
        cancelarFiscal(gerente, venda).andExpect(status().isOk()).andExpect(jsonPath("$.situacao").value("CANCELADO"));
    }

    @Test
    void cancelamentoComRetornoPerdidoConsultaAntesDeRepetir() throws Exception {
        String venda = novaVenda("v-1");
        emitir(caixa, venda).andExpect(status().isOk());
        cancelarVenda(venda, "c-1");

        // o emissor cancelou, mas o retorno se perdeu
        emissor.programarCancelamento(Cenario.PERDER_DEPOIS);
        cancelarFiscal(gerente, venda).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.situacao").value("CANCELAMENTO_INCERTO"));
        cancelarFiscal(gerente, venda).andExpect(status().isOk()).andExpect(jsonPath("$.situacao").value("CANCELADO"));
        assertThat(emissor.documentosCriados()).isEqualTo(1);
    }

    @Test
    void cancelamentoPerdidoAntesDoEmissorReenviaDepoisDaConsulta() throws Exception {
        String venda = novaVenda("v-1");
        emitir(caixa, venda).andExpect(status().isOk());
        cancelarVenda(venda, "c-1");

        emissor.programarCancelamento(Cenario.PERDER_ANTES);
        cancelarFiscal(gerente, venda).andExpect(status().isAccepted());
        cancelarFiscal(gerente, venda).andExpect(status().isOk()).andExpect(jsonPath("$.situacao").value("CANCELADO"));
        assertThat(tiposDeEvento(venda)).contains("CONSULTA");
    }

    @Test
    void cancelarComEmissaoIncertaExigeConsultaPrimeiro() throws Exception {
        String venda = novaVenda("v-1");
        emissor.programarEmissao(Cenario.PERDER_DEPOIS);
        emitir(caixa, venda).andExpect(status().isAccepted());
        cancelarVenda(venda, "c-1");
        cancelarFiscal(gerente, venda).andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("EMISSAO_INCERTA"));
    }

    // ---------- acesso, loja e banco ----------

    @Test
    void permissaoELojaSaoValidadasNaApi() throws Exception {
        String venda = novaVenda("v-1");
        // gerente não tem PDV_OPERAR? tem; quem não pode emitir é uma sessão de outra loja
        mvc.perform(post("/api/v1/lojas/{l}/vendas/{v}/fiscal/emissao", loja1, venda).header("Authorization", "Bearer " + outraLoja))
                .andExpect(status().is4xxClientError());
        mvc.perform(post("/api/v1/lojas/{l}/vendas/{v}/fiscal/emissao", loja2, venda).header("Authorization", "Bearer " + outraLoja))
                .andExpect(status().isNotFound());
        emitir(caixa, venda).andExpect(status().isOk());
        // operador de caixa não cancela documento (ESTORNO_APROVAR)
        cancelarFiscal(caixa, venda).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/vendas/{v}/fiscal", loja1, venda)).andExpect(status().isUnauthorized());
        assertThat(contagem("fiscal_documento")).isEqualTo(1);
    }

    @Test
    void bancoProtegeDocumentosEEventos() throws Exception {
        String venda = novaVenda("v-1");
        emitir(caixa, venda).andExpect(status().isOk());
        assertThatThrownBy(() -> jdbc.update("delete from fiscal_evento where loja_id = ?", loja1)).hasMessageContaining("imutáveis");
        assertThatThrownBy(() -> jdbc.update("update fiscal_evento set resultado = 'X' where loja_id = ?", loja1)).hasMessageContaining("imutáveis");
        assertThatThrownBy(() -> jdbc.update("delete from fiscal_documento where loja_id = ?", loja1)).hasMessageContaining("não pode ser apagado");
        assertThatThrownBy(() -> jdbc.update("update fiscal_documento set correlacao = 'OUTRA' where loja_id = ?", loja1))
                .hasMessageContaining("imutáveis");
        assertThatThrownBy(() -> jdbc.update("""
                insert into fiscal_documento (id, loja_id, venda_id, correlacao, situacao)
                values (gen_random_uuid(), ?, ?::uuid, 'OUTRA', 'PENDENTE')
                """, loja1, venda)).isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
    }

    // ---------- apoio ----------

    ResultActions emitir(String token, String venda) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/vendas/{v}/fiscal/emissao", loja1, venda).header("Authorization", "Bearer " + token));
    }

    ResultActions cancelarFiscal(String token, String venda) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/vendas/{v}/fiscal/cancelamento", loja1, venda).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"motivo\":\"Venda cancelada no PDV\"}"));
    }

    String novaVenda(String chave) throws Exception {
        return novaVenda(chave, "1", "10.00");
    }

    String novaVenda(String chave, String qtd, String total) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"turnoId\":\"" + turnoCaixa + "\",\"itens\":[{\"produtoId\":\"" + arroz
                + "\",\"quantidade\":" + qtd + "}],\"pagamentos\":[{\"meio\":\"DINHEIRO\",\"valor\":" + total + "}]}";
        return corpo(mvc.perform(post("/api/v1/lojas/{l}/vendas", loja1).header("Authorization", "Bearer " + caixa)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isCreated())).get("id").asText();
    }

    void cancelarVenda(String venda, String chave) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"turnoId\":\"" + turnoGerente + "\",\"motivo\":\"Cliente desistiu\","
                + "\"restituicoes\":[{\"meio\":\"DINHEIRO\",\"valor\":10.00}]}";
        mvc.perform(post("/api/v1/lojas/{l}/vendas/{v}/cancelamento", loja1, venda).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isCreated());
    }

    String situacao(String venda) {
        return jdbc.queryForObject("select situacao from fiscal_documento where venda_id = ?::uuid", String.class, venda);
    }

    List<String> tiposDeEvento(String venda) {
        return jdbc.queryForList("""
                select e.tipo from fiscal_evento e join fiscal_documento d on d.id = e.documento_id
                where d.venda_id = ?::uuid order by e.criado_em, e.id
                """, String.class, venda);
    }

    int auditorias(String acao) {
        return jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = ?", Integer.class, loja1, acao);
    }

    int contagem(String tabela) {
        return jdbc.queryForObject("select count(*) from " + tabela + " where loja_id = ?", Integer.class, loja1);
    }

    String abrirTurno(String token, String terminal) throws Exception {
        String corpo = "{\"chaveOperacao\":\"t-" + UUID.randomUUID() + "\",\"terminal\":\"" + terminal + "\",\"fundoInicial\":100.00}";
        return corpo(mvc.perform(post("/api/v1/lojas/{l}/caixa/turnos", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isCreated())).get("id").asText();
    }

    UUID novoProduto(UUID loja, String preco, String saldo) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into produto (id, loja_id, sku, descricao, unidade, preco_atual) values (?,?,?,?,?,?)",
                id, loja, "SKU-" + id, "Produto " + id, "UN", new BigDecimal(preco));
        jdbc.update("insert into estoque_saldo (produto_id, loja_id, quantidade) values (?,?,?)", id, loja, new BigDecimal(saldo));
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
