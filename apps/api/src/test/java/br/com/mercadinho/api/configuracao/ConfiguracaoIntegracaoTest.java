package br.com.mercadinho.api.configuracao;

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

/** CFG-01. Dados sintéticos; PostgreSQL isolado com as migrações Flyway reais. Padrão: sangria sem autorização até R$ 200,00. */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class ConfiguracaoIntegracaoTest {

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
    String caixa2;
    String gerente;
    String admin;
    String gerenteOutraLoja;
    String estoquista;
    UUID gerenteId;

    @BeforeEach
    void cenario() throws Exception {
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
        caixa = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        caixa2 = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        String eg = criarUsuario(loja1, PerfisPadrao.GERENTE);
        gerente = entrar(eg, loja1);
        gerenteId = jdbc.queryForObject("select id from usuario where email = ?", UUID.class, eg);
        admin = entrar(criarUsuario(loja1, PerfisPadrao.ADMINISTRADOR), loja1);
        gerenteOutraLoja = entrar(criarUsuario(loja2, PerfisPadrao.GERENTE), loja2);
        estoquista = entrar(criarUsuario(loja1, PerfisPadrao.ESTOQUISTA), loja1);
    }

    // ---------- leitura e permissão ----------

    @Test
    void lojaSemConfiguracaoGravadaUsaOPadrao() throws Exception {
        mvc.perform(get(url(loja1)).header("Authorization", "Bearer " + gerente)).andExpect(status().isOk())
                .andExpect(jsonPath("$.loja.nome").value("Loja 1"))
                .andExpect(jsonPath("$.politica.versao").value(0))
                .andExpect(jsonPath("$.politica.descontoLimitePercentual").value(0))
                .andExpect(jsonPath("$.politica.sangriaLimite").value(200.00))
                .andExpect(jsonPath("$.politica.estornoLimite").doesNotExist())
                .andExpect(jsonPath("$.politica.fiadoPrazoDias").value(15))
                .andExpect(jsonPath("$.politica.exigirTerminalCadastrado").value(false))
                .andExpect(jsonPath("$.meiosPagamento.length()").value(4))
                .andExpect(jsonPath("$.meiosPagamento[?(@.ativo == false)]").isEmpty())
                .andExpect(jsonPath("$.terminais").isEmpty());
        // o operador de caixa consulta as regras vigentes; quem não opera nada da loja não vê
        mvc.perform(get(url(loja1)).header("Authorization", "Bearer " + caixa)).andExpect(status().isOk());
    }

    @Test
    void soQuemTemPermissaoEDaLojaConfigura() throws Exception {
        String corpo = politica(0, "10", "300", null, null, 15, false);
        mvc.perform(put(url(loja1) + "/politica").header("Authorization", "Bearer " + caixa)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isForbidden());
        mvc.perform(put(url(loja1) + "/politica").header("Authorization", "Bearer " + estoquista)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isForbidden());
        // gerente de outra loja nem lê nem grava na loja 1
        mvc.perform(put(url(loja1) + "/politica").header("Authorization", "Bearer " + gerenteOutraLoja)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isForbidden());
        mvc.perform(get(url(loja1)).header("Authorization", "Bearer " + gerenteOutraLoja)).andExpect(status().isForbidden());
        mvc.perform(get(url(loja1))).andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("select count(*) from loja_politica where loja_id = ?", Integer.class, loja1)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'ACESSO_NEGADO'",
                Integer.class, loja1)).isGreaterThanOrEqualTo(2);
    }

    // ---------- política: gravação, versão, auditoria, histórico ----------

    @Test
    void gerenteGravaAPoliticaDaPropriaLojaComVersaoAuditoriaEHistorico() throws Exception {
        gravar(gerente, 0, "10", "300", "100", "50", 30, false).andExpect(status().isOk())
                .andExpect(jsonPath("$.versao").value(1)).andExpect(jsonPath("$.fiadoPrazoDias").value(30))
                .andExpect(jsonPath("$.descontoLimitePercentual").value(10.00))
                .andExpect(jsonPath("$.sangriaLimite").value(300.00)).andExpect(jsonPath("$.estornoLimite").value(100.00))
                .andExpect(jsonPath("$.ajusteLimite").value(50.00))
                .andExpect(jsonPath("$.atualizadaPor").value(gerenteId.toString()));
        // a outra loja segue no padrão
        mvc.perform(get(url(loja2)).header("Authorization", "Bearer " + gerenteOutraLoja))
                .andExpect(jsonPath("$.politica.versao").value(0)).andExpect(jsonPath("$.politica.fiadoPrazoDias").value(15));
        // versão velha: 409, nada muda
        gravar(gerente, 0, "20", "300", null, null, 15, false).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("VERSAO_DESATUALIZADA"));
        gravar(gerente, 1, "20", "300", null, null, 15, false).andExpect(status().isOk())
                .andExpect(jsonPath("$.versao").value(2)).andExpect(jsonPath("$.estornoLimite").doesNotExist());

        assertThat(jdbc.queryForObject("select count(*) from loja_politica_historico where loja_id = ?", Integer.class, loja1)).isEqualTo(2);
        String detalhe = jdbc.queryForObject("""
                select detalhe from auditoria where loja_id = ? and acao = 'LOJA_POLITICA_ALTERADA' order by criada_em desc limit 1
                """, String.class, loja1);
        assertThat(detalhe).contains("v1->v2").contains("descontoLimitePercentual: 10.00 -> 20.00")
                .contains("estornoLimite: 100.00 -> sem limite").contains("fiadoPrazoDias: 30 -> 15");
        assertThat(jdbc.queryForObject("select operador_id from auditoria where loja_id = ? and acao = 'LOJA_POLITICA_ALTERADA' limit 1",
                UUID.class, loja1)).isEqualTo(gerenteId);
        // histórico imutável
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> jdbc.update("update loja_politica_historico set sangria_limite = 1 where loja_id = ?", loja1))
                .hasMessageContaining("imutável");
    }

    @Test
    void rejeitaValoresInvalidos() throws Exception {
        gravar(gerente, 0, "10", "300", null, null, 20, false).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("PRAZO_FIADO_INVALIDO"));
        gravar(gerente, 0, "101", "300", null, null, 15, false).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("PERCENTUAL_INVALIDO"));
        gravar(gerente, 0, "10", "-1", null, null, 15, false).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("VALOR_INVALIDO"));
        gravar(gerente, 0, "10", "300.123", null, null, 15, false).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("VALOR_INVALIDO"));
        assertThat(jdbc.queryForObject("select count(*) from loja_politica where loja_id = ?", Integer.class, loja1)).isZero();
    }

    @Test
    void renomearLojaEhAuditadoEIsolado() throws Exception {
        mvc.perform(put(url(loja1) + "/loja").header("Authorization", "Bearer " + gerente).contentType(MediaType.APPLICATION_JSON)
                .content("{\"nome\":\"Mercadinho Central\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.nome").value("Mercadinho Central"));
        assertThat(jdbc.queryForObject("select nome from loja where id = ?", String.class, loja2)).isEqualTo("Loja 2");
        assertThat(jdbc.queryForObject("select detalhe from auditoria where loja_id = ? and acao = 'LOJA_NOME_ALTERADO'",
                String.class, loja1)).contains("'Loja 1' -> 'Mercadinho Central'");
        mvc.perform(put(url(loja1) + "/loja").header("Authorization", "Bearer " + caixa).contentType(MediaType.APPLICATION_JSON)
                .content("{\"nome\":\"Invasor\"}")).andExpect(status().isForbidden());
    }

    // ---------- alçada de sangria (caixa) ----------

    @Test
    void sangriaSegueOLimiteDaLojaEPendenteMantemARegraDoRegistro() throws Exception {
        gravar(gerente, 0, "0", "50", null, null, 15, false).andExpect(status().isOk());
        String turno = abrirTurno(caixa, "PDV-1", "1000.00");
        // 100 passa do limite de 50: fica pendente
        String pendente = corpo(sangria(caixa, turno, "s-1", "100.00").andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDENTE"))).get("id").asText();
        // limite sobe para 500: sangria nova de 100 é lançada na hora; a pendente continua dependendo de autorização
        gravar(gerente, 1, "0", "500", null, null, 15, false).andExpect(status().isOk());
        sangria(caixa, turno, "s-2", "100.00").andExpect(jsonPath("$.status").value("CONFIRMADO"));
        assertThat(jdbc.queryForObject("select status from caixa_movimento where id = ?::uuid", String.class, pendente)).isEqualTo("PENDENTE");
        mvc.perform(post("/api/v1/lojas/{l}/caixa/movimentos/{m}/autorizar", loja1, pendente).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk());
        // a rota de política do caixa reflete o limite vigente
        mvc.perform(get("/api/v1/lojas/{l}/caixa/politica", loja1).header("Authorization", "Bearer " + caixa))
                .andExpect(jsonPath("$.limiteSangriaSemAutorizacao").value(500.00));
    }

    // ---------- alçada de desconto (PDV) ----------

    @Test
    void descontoDentroDaAlcadaDispensaOGerenteEAcimaExige() throws Exception {
        gravar(gerente, 0, "10", "200", null, null, 15, false).andExpect(status().isOk());
        UUID produto = novoProduto(loja1, "20.00", "50");
        String turno = abrirTurno(caixa, "PDV-1", "100.00");
        // 5% (R$ 1,00 de R$ 20,00): dentro da alçada, aprovado pelo próprio operador
        JsonNode v = corpo(vender(caixa, "v-1", turno, produto, "1.00", "DINHEIRO", null).andExpect(status().isCreated()));
        assertThat(v.get("descontoAprovadorId").asText()).isEqualTo(v.get("operadorId").asText());
        // exatamente 10%: ainda dentro
        vender(caixa, "v-2", turno, produto, "2.00", "DINHEIRO", null).andExpect(status().isCreated());
        // 15%: acima da alçada, exige o gerente
        vender(caixa, "v-3", turno, produto, "3.00", "DINHEIRO", null).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("DESCONTO_NAO_AUTORIZADO"));
        // sem alçada configurada (0%), todo desconto volta a exigir o gerente
        gravar(gerente, 1, "0", "200", null, null, 15, false).andExpect(status().isOk());
        vender(caixa, "v-4", turno, produto, "1.00", "DINHEIRO", null).andExpect(status().isForbidden());
    }

    // ---------- meios de pagamento ----------

    @Test
    void meioDesabilitadoNaoVendeEAlojaMantemAoMenosUm() throws Exception {
        UUID produto = novoProduto(loja1, "20.00", "50");
        String turno = abrirTurno(caixa, "PDV-1", "100.00");
        mvc.perform(put(url(loja1) + "/meios-pagamento/PIX").header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"ativo\":false}")).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.meio == 'PIX')].ativo").value(false));
        vender(caixa, "v-pix", turno, produto, null, "PIX", "TX-1").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("MEIO_PAGAMENTO_INATIVO"));
        assertThat(jdbc.queryForObject("select count(*) from venda where loja_id = ?", Integer.class, loja1)).isZero();
        vender(caixa, "v-din", turno, produto, null, "DINHEIRO", null).andExpect(status().isCreated());
        // loja 2 não foi afetada
        assertThat(jdbc.queryForObject("select count(*) from loja_meio_pagamento where loja_id = ?", Integer.class, loja2)).isZero();
        // operador não altera meios
        mvc.perform(put(url(loja1) + "/meios-pagamento/PIX").header("Authorization", "Bearer " + caixa)
                .contentType(MediaType.APPLICATION_JSON).content("{\"ativo\":true}")).andExpect(status().isForbidden());
        // desabilita tudo menos o dinheiro; o último meio ativo não pode ser desabilitado
        for (String m : new String[] {"CARTAO_DEBITO", "CARTAO_CREDITO"}) {
            mvc.perform(put(url(loja1) + "/meios-pagamento/" + m).header("Authorization", "Bearer " + gerente)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"ativo\":false}")).andExpect(status().isOk());
        }
        mvc.perform(put(url(loja1) + "/meios-pagamento/DINHEIRO").header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"ativo\":false}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("ULTIMO_MEIO_ATIVO"));
        mvc.perform(put(url(loja1) + "/meios-pagamento/BOLETO").header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"ativo\":false}")).andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'LOJA_MEIO_PAGAMENTO_ALTERADO'",
                Integer.class, loja1)).isEqualTo(3);
    }

    @Test
    void reenvioDeVendaJaConcluidaIgnoraMeioDesabilitadoDepois() throws Exception {
        UUID produto = novoProduto(loja1, "20.00", "50");
        String turno = abrirTurno(caixa, "PDV-1", "100.00");
        String id = corpo(vender(caixa, "v-reenvio", turno, produto, null, "PIX", "TX-9").andExpect(status().isCreated())).get("id").asText();
        mvc.perform(put(url(loja1) + "/meios-pagamento/PIX").header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"ativo\":false}")).andExpect(status().isOk());
        vender(caixa, "v-reenvio", turno, produto, null, "PIX", "TX-9").andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id));
    }

    // ---------- terminais ----------

    @Test
    void terminalCadastradoEAtivoQuandoAPoliticaExige() throws Exception {
        mvc.perform(post(url(loja1) + "/terminais").header("Authorization", "Bearer " + gerente).contentType(MediaType.APPLICATION_JSON)
                .content("{\"codigo\":\"PDV-9\",\"nome\":\"Caixa da frente\"}")).andExpect(status().isCreated())
                .andExpect(jsonPath("$.codigo").value("PDV-9")).andExpect(jsonPath("$.ativo").value(true));
        mvc.perform(post(url(loja1) + "/terminais").header("Authorization", "Bearer " + gerente).contentType(MediaType.APPLICATION_JSON)
                .content("{\"codigo\":\"pdv-9\",\"nome\":\"Repetido\"}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("TERMINAL_DUPLICADO"));
        // o mesmo código pode existir em outra loja
        mvc.perform(post(url(loja2) + "/terminais").header("Authorization", "Bearer " + gerenteOutraLoja).contentType(MediaType.APPLICATION_JSON)
                .content("{\"codigo\":\"PDV-9\",\"nome\":\"Outra loja\"}")).andExpect(status().isCreated());
        mvc.perform(post(url(loja1) + "/terminais").header("Authorization", "Bearer " + caixa).contentType(MediaType.APPLICATION_JSON)
                .content("{\"codigo\":\"PDV-8\",\"nome\":\"X\"}")).andExpect(status().isForbidden());

        // sem a exigência, terminal livre abre turno
        abrir(caixa, "t-livre", "QUALQUER", "10.00").andExpect(status().isCreated());
        gravar(gerente, 0, "0", "200", null, null, 15, true).andExpect(status().isOk());
        abrir(caixa2, "t-nao", "PDV-X", "10.00").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("TERMINAL_NAO_CADASTRADO"));
        assertThat(jdbc.queryForObject("select count(*) from turno_caixa where loja_id = ?", Integer.class, loja1)).isEqualTo(1);
        String turno = corpo(abrir(caixa2, "t-ok", "pdv-9", "10.00").andExpect(status().isCreated())).get("id").asText();

        // desativar o terminal não encerra o turno aberto, mas impede nova abertura
        String terminalId = jdbc.queryForObject("select id from terminal where loja_id = ? and codigo = 'PDV-9'", String.class, loja1);
        mvc.perform(put(url(loja1) + "/terminais/" + terminalId).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"nome\":\"Caixa da frente\",\"ativo\":false}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ativo").value(false));
        assertThat(jdbc.queryForObject("select status from turno_caixa where id = ?::uuid", String.class, turno)).isEqualTo("ABERTO");
        sangria(caixa2, turno, "s-t", "5.00").andExpect(status().isCreated());
        // terminal de outra loja não é alterável por esta
        mvc.perform(put(url(loja2) + "/terminais/" + terminalId).header("Authorization", "Bearer " + gerenteOutraLoja)
                .contentType(MediaType.APPLICATION_JSON).content("{\"nome\":\"X\",\"ativo\":true}")).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao like 'LOJA_TERMINAL%'",
                Integer.class, loja1)).isEqualTo(2);
    }

    // ---------- alçada superior: estorno e ajuste ----------

    @Test
    void estornoAcimaDaAlcadaExigeAlcadaSuperior() throws Exception {
        gravar(gerente, 0, "0", "200", "10", null, 15, false).andExpect(status().isOk());
        UUID produto = novoProduto(loja1, "20.00", "50");
        String turnoCaixa = abrirTurno(caixa, "PDV-1", "100.00");
        JsonNode venda = corpo(vender(caixa, "v-e", turnoCaixa, produto, null, "DINHEIRO", null).andExpect(status().isCreated()));
        String vendaId = venda.get("id").asText();
        String item = venda.get("itens").get(0).get("id").asText();
        String turnoGerente = corpo(abrir(gerente, "t-g", "PDV-2", "100.00").andExpect(status().isCreated())).get("id").asText();
        String turnoAdmin = corpo(abrir(admin, "t-a", "PDV-3", "100.00").andExpect(status().isCreated())).get("id").asText();
        // devolução de R$ 20,00 > alçada de R$ 10,00: o gerente é barrado, o administrador aprova
        devolver(gerente, vendaId, "d-1", turnoGerente, item, "20.00").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("ALCADA_SUPERIOR_NECESSARIA"));
        assertThat(jdbc.queryForObject("select count(*) from venda_devolucao where loja_id = ?", Integer.class, loja1)).isZero();
        devolver(admin, vendaId, "d-1", turnoAdmin, item, "20.00").andExpect(status().isCreated());
        // sem alçada (nulo), o gerente aprova qualquer valor
        gravar(gerente, 1, "0", "200", null, null, 15, false).andExpect(status().isOk());
        JsonNode v2 = corpo(vender(caixa, "v-e2", turnoCaixa, produto, null, "DINHEIRO", null).andExpect(status().isCreated()));
        devolver(gerente, v2.get("id").asText(), "d-2", turnoGerente, v2.get("itens").get(0).get("id").asText(), "20.00")
                .andExpect(status().isCreated());
    }

    @Test
    void ajusteAcimaDaAlcadaGuardaARegraDoRegistroAteADecisao() throws Exception {
        UUID produto = novoProduto(loja1, "4.00", "100");
        gravar(gerente, 0, "0", "200", null, "10", 15, false).andExpect(status().isOk());
        // 5 un x R$ 4,00 = R$ 20,00 > R$ 10,00: exige alçada superior; 2 un = R$ 8,00 não exige
        String grande = corpo(ajuste(estoquista, "a-1", produto, "-5").andExpect(status().isCreated())
                .andExpect(jsonPath("$.exigeAlcadaSuperior").value(true))).get("id").asText();
        String pequeno = corpo(ajuste(estoquista, "a-2", produto, "-2").andExpect(status().isCreated())
                .andExpect(jsonPath("$.exigeAlcadaSuperior").value(false))).get("id").asText();
        // a alçada é removida depois: o pedido já registrado mantém a regra do seu registro
        gravar(gerente, 1, "0", "200", null, null, 15, false).andExpect(status().isOk());
        decidir(gerente, grande, "aprovar").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("ALCADA_SUPERIOR_NECESSARIA"));
        assertThat(jdbc.queryForObject("select count(*) from estoque_movimento where origem_id = ?::uuid", Integer.class, grande)).isZero();
        decidir(gerente, pequeno, "aprovar").andExpect(status().isOk());
        decidir(admin, grande, "aprovar").andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select quantidade from estoque_saldo where produto_id = ?", BigDecimal.class, produto))
                .isEqualByComparingTo("93");
        // o pedido registrado não pode ter a exigência reescrita
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> jdbc.update("update ajuste_estoque set exige_alcada_superior = false where id = ?::uuid", grande));
    }

    // ---------- apoio ----------

    String url(UUID loja) {
        return "/api/v1/lojas/" + loja + "/configuracao";
    }

    String politica(int versao, String desconto, String sangria, String estorno, String ajuste, int prazo, boolean terminal) {
        return "{\"versao\":" + versao + ",\"descontoLimitePercentual\":" + desconto + ",\"sangriaLimite\":" + sangria
                + ",\"estornoLimite\":" + estorno + ",\"ajusteLimite\":" + ajuste + ",\"fiadoPrazoDias\":" + prazo
                + ",\"exigirTerminalCadastrado\":" + terminal + "}";
    }

    ResultActions gravar(String token, int versao, String desconto, String sangria, String estorno, String ajuste, int prazo,
                         boolean terminal) throws Exception {
        return mvc.perform(put(url(loja1) + "/politica").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(politica(versao, desconto, sangria, estorno, ajuste, prazo, terminal)));
    }

    ResultActions abrir(String token, String chave, String terminal, String fundo) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/caixa/turnos", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"chaveOperacao\":\"" + chave + "\",\"terminal\":\"" + terminal + "\",\"fundoInicial\":" + fundo + "}"));
    }

    String abrirTurno(String token, String terminal, String fundo) throws Exception {
        return corpo(abrir(token, "t-" + UUID.randomUUID(), terminal, fundo).andExpect(status().isCreated())).get("id").asText();
    }

    ResultActions sangria(String token, String turno, String chave, String valor) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/caixa/turnos/{t}/sangrias", loja1, turno).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"chaveOperacao\":\"" + chave + "\",\"valor\":" + valor + ",\"motivo\":\"Recolhimento\"}"));
    }

    /** Venda de 1 unidade (R$ 20,00) com o desconto e o meio informados. */
    ResultActions vender(String token, String chave, String turno, UUID produto, String desconto, String meio, String ref) throws Exception {
        BigDecimal liquido = new BigDecimal("20.00").subtract(desconto == null ? BigDecimal.ZERO : new BigDecimal(desconto));
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"turnoId\":\"" + turno + "\",\"itens\":[{\"produtoId\":\"" + produto
                + "\",\"quantidade\":1" + (desconto == null ? "" : ",\"desconto\":" + desconto) + "}],\"pagamentos\":[{\"meio\":\""
                + meio + "\",\"valor\":" + liquido.toPlainString() + (ref == null ? "" : ",\"referenciaExterna\":\"" + ref + "\"")
                + "}]}";
        return mvc.perform(post("/api/v1/lojas/{l}/vendas", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    ResultActions devolver(String token, String vendaId, String chave, String turno, String item, String valor) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"turnoId\":\"" + turno + "\",\"motivo\":\"Cliente desistiu\","
                + "\"itens\":[{\"vendaItemId\":\"" + item + "\",\"quantidade\":1,\"destino\":\"REVENDA\"}],"
                + "\"restituicoes\":[{\"meio\":\"DINHEIRO\",\"valor\":" + valor + "}]}";
        return mvc.perform(post("/api/v1/lojas/{l}/vendas/{v}/devolucoes", loja1, vendaId).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    ResultActions ajuste(String token, String chave, UUID produto, String quantidade) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/estoque/ajustes", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"chaveOperacao\":\"" + chave + "\",\"tipo\":\"AJUSTE\",\"produtoId\":\""
                        + produto + "\",\"quantidade\":" + quantidade + ",\"motivo\":\"Quebra no transporte\"}"));
    }

    ResultActions decidir(String token, String ajusteId, String acao) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/estoque/ajustes/{a}/" + acao, loja1, ajusteId).header("Authorization", "Bearer " + token));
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
