package br.com.mercadinho.api.privacidade;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import br.com.mercadinho.api.acesso.PerfisPadrao;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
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

/** SEC-01: solicitações de titulares, anonimização, exportação, retenção, logs e suporte. Dados sintéticos. */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class PrivacidadeIntegracaoTest {

    static final String SENHA = "senha-de-teste-123";
    static final String CPF = "529.982.247-25";
    static final String CPF_DIGITOS = "52998224725";
    static final String NOME = "Maria Privacidade Teste";
    static final String EMAIL = "maria.privacidade@exemplo.test";
    static final String TELEFONE = "11988887777";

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
    String admin;
    String gerente;
    String caixa;
    String adminOutraLoja;
    UUID produto;
    String turno;

    @BeforeEach
    void cenario() throws Exception {
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
        admin = entrar(criarUsuario(loja1, PerfisPadrao.ADMINISTRADOR), loja1);
        gerente = entrar(criarUsuario(loja1, PerfisPadrao.GERENTE), loja1);
        caixa = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        adminOutraLoja = entrar(criarUsuario(loja2, PerfisPadrao.ADMINISTRADOR), loja2);
        produto = novoProduto(loja1);
        turno = abrirTurno(caixa, loja1);
    }

    // ---------- permissões ----------

    @Test
    void soAdministradorAtendeSolicitacoesEOutraLojaNaoEnxerga() throws Exception {
        String cliente = cadastrar(gerente);
        // o gerente gerencia clientes: registra e acompanha, mas não resolve, exporta nem descarta
        String sol = abrir(gerente, cliente, "ANONIMIZACAO").andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ABERTA")).andReturn().getResponse().getContentAsString();
        String id = json.readTree(sol).get("id").asText();
        mvc.perform(get("/api/v1/lojas/{l}/privacidade/solicitacoes", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(id));
        resolver(gerente, id, "ATENDIDA", "Titular confirmou o pedido").andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/privacidade/clientes/{c}/dados-titular", loja1, cliente)
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/lojas/{l}/privacidade/descarte", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isForbidden());
        // o operador de caixa não registra nem lista
        abrir(caixa, cliente, "ACESSO").andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/privacidade/solicitacoes", loja1).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isForbidden());

        // administrador de outra loja não vê, não resolve e não exporta
        mvc.perform(get("/api/v1/lojas/{l}/privacidade/solicitacoes", loja1).header("Authorization", "Bearer " + adminOutraLoja))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/privacidade/solicitacoes", loja2).header("Authorization", "Bearer " + adminOutraLoja))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        resolverEm(loja2, adminOutraLoja, id, "ATENDIDA", "Tentativa de outra loja").andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/lojas/{l}/privacidade/clientes/{c}/dados-titular", loja2, cliente)
                .header("Authorization", "Bearer " + adminOutraLoja)).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("select status from solicitacao_titular where id = ?::uuid", String.class, id)).isEqualTo("ABERTA");
    }

    // ---------- anonimização ----------

    @Test
    void anonimizarRemoveDadosPessoaisMantemVendasRecusaFiadoEAudita() throws Exception {
        String cliente = cadastrar(gerente);
        vender(caixa, "v-1", cliente, null, "[" + pagamento("DINHEIRO", "10.00") + "]").andExpect(status().isCreated());

        String sol = idDe(abrir(gerente, cliente, "ANONIMIZACAO").andExpect(status().isCreated()));
        resolver(admin, sol, "ATENDIDA", "Titular pediu a exclusão do cadastro").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ATENDIDA"));

        var linha = jdbc.queryForMap("select nome, documento, telefone, email, ativo, anonimizado_em from cliente where id = ?::uuid", cliente);
        assertThat(linha.get("nome")).isEqualTo("Cliente anonimizado");
        assertThat(linha.get("documento")).isNull();
        assertThat(linha.get("telefone")).isNull();
        assertThat(linha.get("email")).isNull();
        assertThat(linha.get("ativo")).isEqualTo(false);
        assertThat(linha.get("anonimizado_em")).isNotNull();
        // a venda e os valores continuam, ligados a um cadastro que já não identifica ninguém
        assertThat(jdbc.queryForObject("select count(*) from venda where cliente_id = ?::uuid and total = 10.00", Integer.class, cliente)).isEqualTo(1);
        // sem reutilizar o cadastro: não altera nem identifica nova venda
        mvc.perform(put("/api/v1/lojas/{l}/clientes/{c}", loja1, cliente).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"nome\":\"Outro Nome\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("CLIENTE_ANONIMIZADO"));
        vender(caixa, "v-2", cliente, null, "[" + pagamento("DINHEIRO", "10.00") + "]").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CLIENTE_INATIVO"));
        // o mesmo documento pode ser cadastrado de novo (o titular voltou) sem conflito com o anonimizado
        cadastrar(gerente);
        // resolver outra vez é recusado
        resolver(admin, sol, "ATENDIDA", "Repetida").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("SOLICITACAO_JA_RESOLVIDA"));

        // a auditoria registra quem, onde e por qual solicitação, sem nenhum dado pessoal
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'CLIENTE_ANONIMIZADO' and detalhe = ?",
                Integer.class, loja1, "solicitacao=" + sol)).isEqualTo(1);
        semDadosPessoais(jdbc.queryForList("select coalesce(detalhe, '') from auditoria where loja_id = ?", String.class, loja1));
    }

    @Test
    void anonimizarComFiadoEmAbertoEhRecusadoENadaMuda() throws Exception {
        String cliente = cadastrar(gerente);
        vender(caixa, "f-1", cliente, "{\"valor\":10.00}", "[]").andExpect(status().isCreated());
        String sol = idDe(abrir(gerente, cliente, "ANONIMIZACAO").andExpect(status().isCreated()));

        resolver(admin, sol, "ATENDIDA", "Titular pediu a exclusão").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CLIENTE_COM_FIADO_ABERTO"));
        assertThat(jdbc.queryForObject("select status from solicitacao_titular where id = ?::uuid", String.class, sol)).isEqualTo("ABERTA");
        assertThat(jdbc.queryForObject("select nome from cliente where id = ?::uuid", String.class, cliente)).isEqualTo(NOME);
        // a loja pode negar com a justificativa
        resolver(admin, sol, "NEGADA", "Há fiado em aberto; atendimento após a quitação").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("NEGADA"));
        resolver(admin, idDe(abrir(gerente, cliente, "ACESSO").andExpect(status().isCreated())), "TALVEZ", "xxxxxx")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("DECISAO_INVALIDA"));
        abrir(gerente, cliente, "OUTRO").andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("TIPO_INVALIDO"));
    }

    // ---------- exportação do titular ----------

    @Test
    void exportaOsDadosDoTitularSemCacheEAuditaSemRepetirOsDados() throws Exception {
        String cliente = cadastrar(gerente);
        vender(caixa, "e-1", cliente, "{\"valor\":10.00}", "[]").andExpect(status().isCreated());

        mvc.perform(get("/api/v1/lojas/{l}/privacidade/clientes/{c}/dados-titular", loja1, cliente)
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.nome").value(NOME)).andExpect(jsonPath("$.documento").value(CPF_DIGITOS))
                .andExpect(jsonPath("$.telefone").value(TELEFONE)).andExpect(jsonPath("$.email").value(EMAIL))
                .andExpect(jsonPath("$.historico.vendas.length()").value(1))
                .andExpect(jsonPath("$.historico.titulos.length()").value(1));
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'DADOS_TITULAR_EXPORTADOS'",
                Integer.class, loja1)).isEqualTo(1);
        semDadosPessoais(jdbc.queryForList("select coalesce(detalhe, '') from auditoria where loja_id = ?", String.class, loja1));
    }

    // ---------- retenção e descarte ----------

    @Test
    void descarteSimulaPorPadraoApagaSessoesVencidasDaLojaEAnonimizaSoOsSemMovimento() throws Exception {
        // sessões vencidas há mais da retenção (30 dias), nas duas lojas, e uma recente e uma ativa
        UUID usuario1 = usuarioDe(loja1);
        UUID usuario2 = usuarioDe(loja2);
        sessaoAntiga(usuario1, loja1, 40);
        sessaoAntiga(usuario1, loja1, 35);
        sessaoAntiga(usuario2, loja2, 40);
        int ativasLoja1 = contar("sessao where loja_id = ? and expira_em > now()", loja1);

        UUID velho = clienteAntigo(loja1, "Cliente Antigo Teste", "39053344705", 70);
        UUID recente = UUID.fromString(cadastrar(gerente));

        mvc.perform(post("/api/v1/lojas/{l}/privacidade/descarte", loja1).header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.simulado").value(true))
                .andExpect(jsonPath("$.sessoesVencidas").value(2)).andExpect(jsonPath("$.clientesElegiveis").value(1));
        assertThat(contar("sessao where loja_id = ? and expira_em < now()", loja1)).isEqualTo(2); // nada foi apagado

        // sem anonimizar clientes: só as sessões da loja 1
        mvc.perform(post("/api/v1/lojas/{l}/privacidade/descarte", loja1).param("simular", "false")
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.sessoesVencidas").value(2))
                .andExpect(jsonPath("$.clientesAnonimizados").value(0));
        assertThat(contar("sessao where loja_id = ? and expira_em < now()", loja1)).isZero();
        assertThat(contar("sessao where loja_id = ? and expira_em > now()", loja1)).isEqualTo(ativasLoja1);
        assertThat(contar("sessao where loja_id = ? and expira_em < now()", loja2)).isEqualTo(1); // outra loja intacta
        assertThat(jdbc.queryForObject("select anonimizado_em is null from cliente where id = ?", Boolean.class, velho)).isTrue();

        // com anonimizarClientes: só o cliente sem movimento além do prazo
        mvc.perform(post("/api/v1/lojas/{l}/privacidade/descarte", loja1).param("simular", "false")
                        .param("anonimizarClientes", "true").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.clientesAnonimizados").value(1));
        assertThat(jdbc.queryForObject("select anonimizado_em is not null from cliente where id = ?", Boolean.class, velho)).isTrue();
        assertThat(jdbc.queryForObject("select anonimizado_em is null from cliente where id = ?", Boolean.class, recente)).isTrue();
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'DESCARTE_RETENCAO_EXECUTADO'",
                Integer.class, loja1)).isEqualTo(2);
    }

    // ---------- política da loja (prazos, aviso e encarregado) ----------

    static String politicaJson(int versao, int solicitacaoDias, int sessaoDias, int clienteMeses, int operadorMeses, String aviso) {
        return "{\"versao\":" + versao + ",\"prazoSolicitacaoDias\":" + solicitacaoDias + ",\"sessaoRetencaoDias\":" + sessaoDias
                + ",\"clienteSemMovimentoMeses\":" + clienteMeses + ",\"operadorRevogadoMeses\":" + operadorMeses
                + ",\"encarregadoNome\":\"Encarregado de Teste\",\"encarregadoContato\":\"dados@loja.test\",\"avisoPrivacidade\":"
                + (aviso == null ? "null" : "\"" + aviso + "\"") + "}";
    }

    ResultActions salvarPolitica(UUID loja, String token, String corpo) throws Exception {
        return mvc.perform(put("/api/v1/lojas/{l}/privacidade/politica", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    @Test
    void politicaDaLojaComecaNosPadroesEhVersionadaValidadaEIsoladaPorLoja() throws Exception {
        mvc.perform(get("/api/v1/lojas/{l}/privacidade/politica", loja1).header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.versao").value(0))
                .andExpect(jsonPath("$.prazoSolicitacaoDias").value(15)).andExpect(jsonPath("$.sessaoRetencaoDias").value(30))
                .andExpect(jsonPath("$.clienteSemMovimentoMeses").value(60)).andExpect(jsonPath("$.operadorRevogadoMeses").value(12));
        // só o administrador lê e altera a política; o gerente e outra loja não
        mvc.perform(get("/api/v1/lojas/{l}/privacidade/politica", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isForbidden());
        salvarPolitica(loja1, gerente, politicaJson(0, 10, 30, 60, 12, null)).andExpect(status().isForbidden());
        salvarPolitica(loja1, adminOutraLoja, politicaJson(0, 10, 30, 60, 12, null)).andExpect(status().isForbidden());
        // limites: prazo que apagaria cedo demais ou nunca venceria é recusado
        salvarPolitica(loja1, admin, politicaJson(0, 0, 30, 60, 12, null)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("PRAZO_INVALIDO"));
        salvarPolitica(loja1, admin, politicaJson(0, 15, 30, 6, 12, null)).andExpect(status().isBadRequest());
        salvarPolitica(loja1, admin, politicaJson(0, 15, 400, 60, 12, null)).andExpect(status().isBadRequest());

        salvarPolitica(loja1, admin, politicaJson(0, 5, 100, 36, 6, "Usamos seus dados só para a venda a prazo."))
                .andExpect(status().isOk()).andExpect(jsonPath("$.versao").value(1)).andExpect(jsonPath("$.prazoSolicitacaoDias").value(5));
        // versão desatualizada: outra pessoa já alterou
        salvarPolitica(loja1, admin, politicaJson(0, 20, 30, 60, 12, null)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("POLITICA_DESATUALIZADA"));
        salvarPolitica(loja1, admin, politicaJson(1, 7, 100, 36, 6, "Usamos seus dados só para a venda a prazo."))
                .andExpect(status().isOk()).andExpect(jsonPath("$.versao").value(2));
        // outra loja segue nos padrões
        mvc.perform(get("/api/v1/lojas/{l}/privacidade/politica", loja2).header("Authorization", "Bearer " + adminOutraLoja))
                .andExpect(status().isOk()).andExpect(jsonPath("$.versao").value(0)).andExpect(jsonPath("$.prazoSolicitacaoDias").value(15));
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'POLITICA_PRIVACIDADE_ALTERADA'",
                Integer.class, loja1)).isEqualTo(2);
        // a auditoria registra os prazos e só o tamanho do aviso, nunca o texto
        assertThat(jdbc.queryForObject("select count(*) from auditoria where acao = 'POLITICA_PRIVACIDADE_ALTERADA' and detalhe like '%venda a prazo%'",
                Integer.class)).isZero();
    }

    @Test
    void politicaValeParaPrazoDaSolicitacaoRetencaoDeSessaoAvisoESuporte() throws Exception {
        salvarPolitica(loja1, admin, politicaJson(0, 5, 100, 36, 6, "Aviso de teste.")).andExpect(status().isOk());
        // o prazo da solicitação vem da política da loja
        String cliente = cadastrar(gerente);
        mvc.perform(post("/api/v1/lojas/{l}/privacidade/solicitacoes", loja1).header("Authorization", "Bearer " + gerente)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"clienteId\":\"" + cliente + "\",\"tipo\":\"ACESSO\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.prazoAte").value(java.time.LocalDate.now(java.time.ZoneId.of("America/Sao_Paulo")).plusDays(5).toString()));
        // sessão vencida há 40 dias não é apagada com retenção de 100; a de 120 dias é
        UUID usuario = usuarioDe(loja1);
        sessaoAntiga(usuario, loja1, 40);
        sessaoAntiga(usuario, loja1, 120);
        mvc.perform(post("/api/v1/lojas/{l}/privacidade/descarte", loja1).param("simular", "false").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.retencaoSessaoDias").value(100))
                .andExpect(jsonPath("$.sessoesVencidas").value(1));
        // cliente com 40 meses sem movimento é elegível com 36 e não com 60
        UUID velho = clienteAntigo(loja1, "Cliente Antigo Politica", "39053344705", 40);
        mvc.perform(post("/api/v1/lojas/{l}/privacidade/descarte", loja1).header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.clienteSemMovimentoMeses").value(36))
                .andExpect(jsonPath("$.clientesElegiveis").value(1));
        // o operador de caixa lê o aviso para informar o titular; quem não cadastra clientes não lê
        mvc.perform(get("/api/v1/lojas/{l}/privacidade/aviso", loja1).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isOk()).andExpect(jsonPath("$.avisoPrivacidade").value("Aviso de teste."))
                .andExpect(jsonPath("$.encarregadoNome").value("Encarregado de Teste"));
        mvc.perform(get("/api/v1/lojas/{l}/privacidade/aviso", loja1).header("Authorization", "Bearer " + adminOutraLoja))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/privacidade/suporte", loja1).header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.retencaoSessaoDias").value(100))
                .andExpect(jsonPath("$.politicaVersao").value(1));
        assertThat(velho).isNotNull();
    }

    // ---------- dados de operadores ----------

    @Test
    void anonimizarOperadorExigeAcessoRevogadoEmTodasAsLojasNaoLogaMaisEAudita() throws Exception {
        String emailA = criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA);
        UUID operador = jdbc.queryForObject("select id from usuario where email = ?", UUID.class, emailA);
        // com acesso ativo: não aparece na lista de revogados e a anonimização é recusada (nada vincula revogado)
        mvc.perform(post("/api/v1/lojas/{l}/privacidade/operadores/{u}/anonimizar", loja1, operador)
                        .header("Authorization", "Bearer " + admin).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"motivo\":\"Pedido do operador\"}"))
                .andExpect(status().isNotFound());
        // revoga na loja 1, mas ele ainda tem acesso ativo na loja 2
        UUID perfil2 = jdbc.queryForObject("select id from perfil where loja_id = ? and nome = ?", UUID.class, loja2, PerfisPadrao.OPERADOR_CAIXA);
        jdbc.update("insert into vinculo_loja (id, usuario_id, loja_id, perfil_id) values (?,?,?,?)", UUID.randomUUID(), operador, loja2, perfil2);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/v1/lojas/{l}/usuarios/{u}", loja1, operador)
                .header("Authorization", "Bearer " + admin)).andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/lojas/{l}/privacidade/operadores", loja1).header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(operador.toString()))
                .andExpect(jsonPath("$[0].elegivel").value(false)).andExpect(jsonPath("$[0].alemDoPrazo").value(false));
        mvc.perform(post("/api/v1/lojas/{l}/privacidade/operadores/{u}/anonimizar", loja1, operador)
                        .header("Authorization", "Bearer " + admin).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"motivo\":\"Pedido do operador\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("OPERADOR_COM_ACESSO_ATIVO"));
        assertThat(jdbc.queryForObject("select anonimizado_em is null from usuario where id = ?", Boolean.class, operador)).isTrue();
        // gerente e administrador de outra loja não anonimizam nem listam
        mvc.perform(post("/api/v1/lojas/{l}/privacidade/operadores/{u}/anonimizar", loja1, operador)
                        .header("Authorization", "Bearer " + gerente).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"motivo\":\"Tentativa indevida\"}")).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/privacidade/operadores", loja1).header("Authorization", "Bearer " + adminOutraLoja))
                .andExpect(status().isForbidden());

        // sem acesso em nenhuma loja: anonimiza, exige motivo, é idempotente e o login deixa de funcionar
        jdbc.update("update vinculo_loja set ativo = false, revogado_em = now() where usuario_id = ?", operador);
        mvc.perform(post("/api/v1/lojas/{l}/privacidade/operadores/{u}/anonimizar", loja1, operador)
                        .header("Authorization", "Bearer " + admin).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"motivo\":\"x\"}")).andExpect(status().isBadRequest());
        for (int i = 0; i < 2; i++) {
            mvc.perform(post("/api/v1/lojas/{l}/privacidade/operadores/{u}/anonimizar", loja1, operador)
                            .header("Authorization", "Bearer " + admin).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"motivo\":\"Pedido do operador\"}")).andExpect(status().isNoContent());
        }
        var linha = jdbc.queryForMap("select nome, email, ativo, anonimizado_em from usuario where id = ?", operador);
        assertThat(linha.get("nome")).isEqualTo("Operador anonimizado");
        assertThat((String) linha.get("email")).doesNotContain(emailA).endsWith("@anonimo.invalid");
        assertThat(linha.get("ativo")).isEqualTo(false);
        assertThat(linha.get("anonimizado_em")).isNotNull();
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + emailA + "\",\"senha\":\"" + SENHA + "\",\"lojaId\":\"" + loja1 + "\"}"))
                .andExpect(status().is4xxClientError());
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'OPERADOR_ANONIMIZADO'",
                Integer.class, loja1)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from auditoria where detalhe like ?", Integer.class, "%" + emailA + "%")).isZero();
    }

    @Test
    void descarteAnonimizaOperadoresRevogadosAlemDoPrazoSoQuandoPedido() throws Exception {
        String velho = criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA);
        String recente = criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA);
        UUID idVelho = jdbc.queryForObject("select id from usuario where email = ?", UUID.class, velho);
        UUID idRecente = jdbc.queryForObject("select id from usuario where email = ?", UUID.class, recente);
        jdbc.update("update vinculo_loja set ativo = false, revogado_em = now() - interval '14 months' where usuario_id = ?", idVelho);
        jdbc.update("update vinculo_loja set ativo = false, revogado_em = now() - interval '2 months' where usuario_id = ?", idRecente);

        mvc.perform(post("/api/v1/lojas/{l}/privacidade/descarte", loja1).header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.operadorRevogadoMeses").value(12))
                .andExpect(jsonPath("$.operadoresElegiveis").value(1)).andExpect(jsonPath("$.operadoresAnonimizados").value(0));
        mvc.perform(post("/api/v1/lojas/{l}/privacidade/descarte", loja1).param("simular", "false").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.operadoresAnonimizados").value(0));
        assertThat(jdbc.queryForObject("select anonimizado_em is null from usuario where id = ?", Boolean.class, idVelho)).isTrue();
        mvc.perform(post("/api/v1/lojas/{l}/privacidade/descarte", loja1).param("simular", "false")
                        .param("anonimizarOperadores", "true").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.operadoresAnonimizados").value(1));
        assertThat(jdbc.queryForObject("select anonimizado_em is not null from usuario where id = ?", Boolean.class, idVelho)).isTrue();
        assertThat(jdbc.queryForObject("select anonimizado_em is null from usuario where id = ?", Boolean.class, idRecente)).isTrue();
    }

    @Test
    void parametroObrigatorioAusenteOuInvalidoEh400ENaoOFalso401DeSessao() throws Exception {
        mvc.perform(get("/api/v1/lojas/{l}/dashboard", loja1).header("Authorization", "Bearer " + admin))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("REQUISICAO_INVALIDA"));
        mvc.perform(get("/api/v1/lojas/{l}/dashboard", loja1).param("de", "nao-e-data").param("ate", "2026-01-01")
                .header("Authorization", "Bearer " + admin)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/lojas/{l}/dashboard", loja1)).andExpect(status().isUnauthorized());
    }

    // ---------- suporte e logs ----------

    @Test
    void diagnosticoDeSuporteTrazSoContagensEConfiguracao() throws Exception {
        String cliente = cadastrar(gerente);
        abrir(gerente, cliente, "ACESSO").andExpect(status().isCreated());

        String corpo = mvc.perform(get("/api/v1/lojas/{l}/privacidade/suporte", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk()).andExpect(jsonPath("$.clientes").value(1))
                .andExpect(jsonPath("$.solicitacoesAbertas").value(1)).andExpect(jsonPath("$.retencaoSessaoDias").value(30))
                .andReturn().getResponse().getContentAsString();
        assertThat(corpo).doesNotContain(NOME, CPF_DIGITOS, EMAIL, TELEFONE, admin, gerente, caixa, "@teste.local", "Teste");
        mvc.perform(get("/api/v1/lojas/{l}/privacidade/suporte", loja1).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/privacidade/suporte", loja2).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isForbidden());
    }

    @Test
    void logsDeAcessoNaoRegistramDocumentoNemDadosDoCliente() throws Exception {
        Logger acesso = (Logger) LoggerFactory.getLogger("mercadinho.acesso");
        ListAppender<ILoggingEvent> eventos = new ListAppender<>();
        eventos.start();
        acesso.addAppender(eventos);
        Level anterior = acesso.getLevel();
        acesso.setLevel(Level.INFO);
        try {
            String cliente = cadastrar(gerente);
            mvc.perform(get("/api/v1/lojas/{l}/clientes/documento/{d}", loja1, CPF_DIGITOS).header("Authorization", "Bearer " + gerente))
                    .andExpect(status().isOk());
            mvc.perform(get("/api/v1/lojas/{l}/clientes/documento/{d}", loja1, CPF).header("Authorization", "Bearer " + gerente))
                    .andExpect(status().isOk());
            mvc.perform(get("/api/v1/lojas/{l}/clientes", loja1).param("q", NOME).header("Authorization", "Bearer " + gerente))
                    .andExpect(status().isOk());
            mvc.perform(get("/api/v1/lojas/{l}/clientes/{c}", loja1, cliente).header("Authorization", "Bearer " + gerente))
                    .andExpect(status().isOk());

            assertThat(eventos.list).isNotEmpty();
            String todos = String.join("\n", eventos.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
            assertThat(todos).contains("/clientes/documento/***");
            assertThat(todos).doesNotContain(CPF_DIGITOS, CPF, NOME, EMAIL, TELEFONE, "Bearer", gerente);
        } finally {
            acesso.detachAppender(eventos);
            acesso.setLevel(anterior);
        }
    }

    // ---------- apoio ----------

    void semDadosPessoais(java.util.List<String> textos) {
        String todos = String.join("\n", textos);
        assertThat(todos).doesNotContain(NOME, CPF_DIGITOS, CPF, EMAIL, TELEFONE);
    }

    String cadastrar(String token) throws Exception {
        String corpo = "{\"nome\":\"" + NOME + "\",\"documento\":\"" + CPF + "\",\"telefone\":\"" + TELEFONE + "\",\"email\":\"" + EMAIL + "\"}";
        String r = mvc.perform(post("/api/v1/lojas/{l}/clientes", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(r).get("id").asText();
    }

    ResultActions abrir(String token, String cliente, String tipo) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/privacidade/solicitacoes", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"clienteId\":\"" + cliente + "\",\"tipo\":\"" + tipo + "\",\"descricao\":\"Pedido feito no balcão\"}"));
    }

    ResultActions resolver(String token, String id, String decisao, String resolucao) throws Exception {
        return resolverEm(loja1, token, id, decisao, resolucao);
    }

    ResultActions resolverEm(UUID loja, String token, String id, String decisao, String resolucao) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/privacidade/solicitacoes/{s}/resolver", loja, id)
                .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"decisao\":\"" + decisao + "\",\"resolucao\":\"" + resolucao + "\"}"));
    }

    String idDe(ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString()).get("id").asText();
    }

    ResultActions vender(String token, String chave, String cliente, String fiado, String pagamentos) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"turnoId\":\"" + turno + "\",\"itens\":[{\"produtoId\":\""
                + produto + "\",\"quantidade\":1}],\"pagamentos\":" + pagamentos + ",\"clienteId\":\"" + cliente + "\""
                + (fiado == null ? "" : ",\"fiado\":" + fiado) + "}";
        return mvc.perform(post("/api/v1/lojas/{l}/vendas", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    String pagamento(String meio, String valor) {
        return "{\"meio\":\"" + meio + "\",\"valor\":" + valor + "}";
    }

    String abrirTurno(String token, UUID loja) throws Exception {
        String corpo = "{\"chaveOperacao\":\"t-" + UUID.randomUUID() + "\",\"terminal\":\"PDV-1\",\"fundoInicial\":100.00}";
        JsonNode n = json.readTree(mvc.perform(post("/api/v1/lojas/{l}/caixa/turnos", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString());
        return n.get("id").asText();
    }

    UUID novoProduto(UUID loja) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into produto (id, loja_id, sku, descricao, unidade, preco_atual) values (?,?,?,?,?,?)",
                id, loja, "SKU-" + id, "Produto " + id, "UN", new BigDecimal("10.00"));
        jdbc.update("insert into estoque_saldo (produto_id, loja_id, quantidade) values (?,?,?)", id, loja, new BigDecimal("100"));
        return id;
    }

    UUID usuarioDe(UUID loja) {
        return jdbc.queryForObject("select usuario_id from vinculo_loja where loja_id = ? limit 1", UUID.class, loja);
    }

    void sessaoAntiga(UUID usuario, UUID loja, int diasAtras) {
        jdbc.update("insert into sessao (id, token_hash, usuario_id, loja_id, criada_em, expira_em) values (?,?,?,?, now() - ? * interval '1 day', now() - ? * interval '1 day')",
                UUID.randomUUID(), UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", ""),
                usuario, loja, diasAtras + 1, diasAtras);
    }

    UUID clienteAntigo(UUID loja, String nome, String documento, int mesesAtras) {
        UUID id = UUID.randomUUID();
        UUID criador = usuarioDe(loja);
        jdbc.update("insert into cliente (id, loja_id, nome, nome_normalizado, documento, criado_por, criado_em) values (?,?,?,?,?,?, now() - ? * interval '1 month')",
                id, loja, nome, nome.toLowerCase(), documento, criador, mesesAtras);
        return id;
    }

    int contar(String origem, Object... args) {
        return jdbc.queryForObject("select count(*) from " + origem, Integer.class, args);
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
}
