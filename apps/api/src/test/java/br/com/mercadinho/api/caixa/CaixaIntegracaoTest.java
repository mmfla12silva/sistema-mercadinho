package br.com.mercadinho.api.caixa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import br.com.mercadinho.api.acesso.PerfisPadrao;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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

/** Dados sintéticos; PostgreSQL isolado com as migrações Flyway reais. Limite de sangria sem autorização: R$ 200,00. */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class CaixaIntegracaoTest {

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
    String caixa1;
    String caixa2;
    UUID caixa1Id;
    String gerente;
    UUID gerenteId;
    String gerenteOutraLoja;
    String estoquista;

    @BeforeEach
    void cenario() throws Exception {
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
        String e1 = criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA);
        caixa1 = entrar(e1, loja1);
        caixa1Id = idDe(e1);
        caixa2 = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        String eg = criarUsuario(loja1, PerfisPadrao.GERENTE);
        gerente = entrar(eg, loja1);
        gerenteId = idDe(eg);
        gerenteOutraLoja = entrar(criarUsuario(loja2, PerfisPadrao.GERENTE), loja2);
        estoquista = entrar(criarUsuario(loja1, PerfisPadrao.ESTOQUISTA), loja1);
    }

    // ---------- abertura e regra de turno ----------

    @Test
    void abreTurnoComFundoInicialEMovimentoDoFundo() throws Exception {
        JsonNode t = corpo(abrir(caixa1, loja1, "ab-1", "PDV-1", "150.00").andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ABERTO")).andExpect(jsonPath("$.terminal").value("PDV-1"))
                .andExpect(jsonPath("$.fundoInicial").value(150.00)).andExpect(jsonPath("$.saldo").value(150.00)));
        assertThat(t.get("operadorId").asText()).isEqualTo(caixa1Id.toString());
        assertThat(jdbc.queryForObject("select count(*) from caixa_movimento where turno_id = ?::uuid and tipo = 'FUNDO_INICIAL' and status = 'CONFIRMADO'",
                Integer.class, t.get("id").asText())).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'CAIXA_TURNO_ABERTO'",
                Integer.class, loja1)).isEqualTo(1);
    }

    @Test
    void reenvioDaAberturaDevolveOTurnoOriginal() throws Exception {
        String id = corpo(abrir(caixa1, loja1, "ab-2", "PDV-1", "50.00").andExpect(status().isCreated())).get("id").asText();
        abrir(caixa1, loja1, "ab-2", "PDV-1", "50.00").andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id));
        abrir(caixa1, loja1, "ab-2", "PDV-1", "60.00").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CHAVE_OPERACAO_REUTILIZADA"));
        assertThat(jdbc.queryForObject("select count(*) from turno_caixa where loja_id = ?", Integer.class, loja1)).isEqualTo(1);
    }

    @Test
    void turnoAbertoNoTerminalBloqueiaOutraAberturaMasOutroTerminalPode() throws Exception {
        abrir(caixa1, loja1, "ab-3", "PDV-1", "10.00").andExpect(status().isCreated());
        abrir(caixa2, loja1, "ab-4", "pdv-1", "10.00").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("TERMINAL_COM_TURNO_ABERTO"));
        abrir(caixa2, loja1, "ab-5", "PDV-2", "10.00").andExpect(status().isCreated());
    }

    @Test
    void operadorComTurnoAbertoNaoAbreOutro() throws Exception {
        abrir(caixa1, loja1, "ab-6", "PDV-1", "10.00").andExpect(status().isCreated());
        abrir(caixa1, loja1, "ab-7", "PDV-2", "10.00").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("OPERADOR_COM_TURNO_ABERTO"));
    }

    @Test
    void aberturasSimultaneasNoMesmoTerminalGeramUmSoTurno() throws Exception {
        int n = 6;
        List<String> tokens = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            tokens.add(entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1));
        }
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch largada = new CountDownLatch(1);
        List<Future<Integer>> futuros = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String token = tokens.get(i);
            String chave = "sim-" + i;
            Callable<Integer> c = () -> {
                largada.await();
                return abrir(token, loja1, chave, "PDV-9", "20.00").andReturn().getResponse().getStatus();
            };
            futuros.add(pool.submit(c));
        }
        largada.countDown();
        List<Integer> codigos = new ArrayList<>();
        for (Future<Integer> f : futuros) {
            codigos.add(f.get());
        }
        pool.shutdown();
        assertThat(codigos.stream().filter(s -> s == 201).count()).isEqualTo(1);
        assertThat(codigos.stream().filter(s -> s == 409).count()).isEqualTo(n - 1);
        assertThat(jdbc.queryForObject("select count(*) from turno_caixa where loja_id = ? and status = 'ABERTO'", Integer.class, loja1))
                .isEqualTo(1);
    }

    @Test
    void abrirExigePermissaoDeCaixaFundoValidoEMesmaLoja() throws Exception {
        abrir(estoquista, loja1, "ab-8", "PDV-1", "10.00").andExpect(status().isForbidden());
        abrir(caixa1, loja2, "ab-9", "PDV-1", "10.00").andExpect(status().isForbidden());
        abrir(caixa1, loja1, "ab-10", "PDV-1", "-1.00").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("VALOR_INVALIDO"));
        abrir(caixa1, loja1, "ab-11", "PDV-1", "10.005").andExpect(status().isBadRequest());
        abrir(caixa1, loja1, "ab-12", "PDV-1", "0.00").andExpect(status().isCreated());
    }

    // ---------- suprimento e sangria ----------

    @Test
    void suprimentoSomaEReenvioNaoDuplica() throws Exception {
        String turno = abrirTurno(caixa1, "PDV-1", "100.00");
        movimentar(caixa1, turno, "suprimentos", "sup-1", "50.00", "Troco extra").andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("CONFIRMADO")).andExpect(jsonPath("$.saldoAntes").value(100.00))
                .andExpect(jsonPath("$.saldoDepois").value(150.00));
        movimentar(caixa1, turno, "suprimentos", "sup-1", "50.00", "Troco extra").andExpect(status().isOk());
        movimentar(caixa1, turno, "suprimentos", "sup-1", "70.00", "Troco extra").andExpect(status().isConflict());
        mvc.perform(get(url(loja1) + "/turnos/" + turno).header("Authorization", "Bearer " + caixa1))
                .andExpect(jsonPath("$.saldo").value(150.00)).andExpect(jsonPath("$.totalSuprimentos").value(50.00));
    }

    @Test
    void sangriaAteOLimiteELancadaComOperadorEImpactoNoSaldo() throws Exception {
        String turno = abrirTurno(caixa1, "PDV-1", "300.00");
        JsonNode m = corpo(movimentar(caixa1, turno, "sangrias", "san-1", "200.00", "Recolhimento ao cofre")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("CONFIRMADO"))
                .andExpect(jsonPath("$.exigiuAutorizacao").value(false)).andExpect(jsonPath("$.saldoAntes").value(300.00))
                .andExpect(jsonPath("$.saldoDepois").value(100.00)));
        assertThat(m.get("operadorId").asText()).isEqualTo(caixa1Id.toString());
        assertThat(m.get("autorizadorId").isNull()).isTrue();
        mvc.perform(get(url(loja1) + "/turnos/" + turno).header("Authorization", "Bearer " + caixa1))
                .andExpect(jsonPath("$.saldo").value(100.00)).andExpect(jsonPath("$.totalSangrias").value(200.00));
    }

    @Test
    void sangriaAcimaDoLimiteFicaPendenteSemMexerNoSaldoAteAutorizar() throws Exception {
        String turno = abrirTurno(caixa1, "PDV-1", "500.00");
        String id = corpo(movimentar(caixa1, turno, "sangrias", "san-2", "250.00", "Recolhimento ao cofre")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("PENDENTE"))
                .andExpect(jsonPath("$.exigiuAutorizacao").value(true)).andExpect(jsonPath("$.saldoDepois").isEmpty()))
                .get("id").asText();
        mvc.perform(get(url(loja1) + "/turnos/" + turno).header("Authorization", "Bearer " + caixa1))
                .andExpect(jsonPath("$.saldo").value(500.00)).andExpect(jsonPath("$.sangriasPendentes").value(1));

        // operador não autoriza a própria sangria
        decidir(caixa1, loja1, id, "autorizar").andExpect(status().isForbidden());
        decidir(estoquista, loja1, id, "autorizar").andExpect(status().isForbidden());
        decidir(gerenteOutraLoja, loja1, id, "autorizar").andExpect(status().isForbidden());

        JsonNode aut = corpo(decidir(gerente, loja1, id, "autorizar").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFIRMADO")).andExpect(jsonPath("$.saldoAntes").value(500.00))
                .andExpect(jsonPath("$.saldoDepois").value(250.00)));
        assertThat(aut.get("autorizadorId").asText()).isEqualTo(gerenteId.toString());
        assertThat(aut.get("operadorId").asText()).isEqualTo(caixa1Id.toString());
        assertThat(aut.get("decididoEm").isNull()).isFalse();
        mvc.perform(get(url(loja1) + "/turnos/" + turno).header("Authorization", "Bearer " + caixa1))
                .andExpect(jsonPath("$.saldo").value(250.00)).andExpect(jsonPath("$.sangriasPendentes").value(0));
        assertThat(jdbc.queryForObject("select detalhe from auditoria where acao = 'CAIXA_SANGRIA_AUTORIZADA' and loja_id = ?",
                String.class, loja1)).contains("saldoAntes=500.00").contains("saldoDepois=250.00");

        // reenvio não lança de novo
        decidir(gerente, loja1, id, "autorizar").andExpect(status().isOk()).andExpect(jsonPath("$.saldoDepois").value(250.00));
        mvc.perform(get(url(loja1) + "/turnos/" + turno).header("Authorization", "Bearer " + caixa1))
                .andExpect(jsonPath("$.saldo").value(250.00));
        rejeitar(gerente, id, "Mudei de ideia").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("SANGRIA_JA_AUTORIZADA"));
    }

    @Test
    void rejeicaoNaoAlteraSaldoERegistraQuemDecidiu() throws Exception {
        String turno = abrirTurno(caixa1, "PDV-1", "500.00");
        String id = corpo(movimentar(caixa1, turno, "sangrias", "san-3", "300.00", "Pagamento fornecedor"))
                .get("id").asText();
        rejeitar(gerente, id, "x").andExpect(status().isBadRequest());
        rejeitar(gerente, id, "Sem comprovante").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REJEITADO"))
                .andExpect(jsonPath("$.autorizadorId").value(gerenteId.toString()))
                .andExpect(jsonPath("$.decisaoMotivo").value("Sem comprovante"));
        mvc.perform(get(url(loja1) + "/turnos/" + turno).header("Authorization", "Bearer " + caixa1))
                .andExpect(jsonPath("$.saldo").value(500.00)).andExpect(jsonPath("$.sangriasPendentes").value(0));
        decidir(gerente, loja1, id, "autorizar").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("SANGRIA_JA_REJEITADA"));
    }

    @Test
    void sangriaMaiorQueOSaldoERecusadaNoLancamentoENaAutorizacao() throws Exception {
        String turno = abrirTurno(caixa1, "PDV-1", "100.00");
        movimentar(caixa1, turno, "sangrias", "san-4", "150.00", "Cofre").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("SALDO_CAIXA_INSUFICIENTE"));

        // duas pendentes que juntas passam do saldo: a segunda autorização é recusada e continua pendente
        movimentar(caixa1, turno, "suprimentos", "sup-2", "200.00", "Reforço").andExpect(status().isCreated());
        String a = corpo(movimentar(caixa1, turno, "sangrias", "san-5", "250.00", "Cofre 1")).get("id").asText();
        String b = corpo(movimentar(caixa1, turno, "sangrias", "san-6", "250.00", "Cofre 2")).get("id").asText();
        decidir(gerente, loja1, a, "autorizar").andExpect(status().isOk());
        decidir(gerente, loja1, b, "autorizar").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("SALDO_CAIXA_INSUFICIENTE"));
        mvc.perform(get(url(loja1) + "/movimentos/" + b).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.status").value("PENDENTE"));
    }

    @Test
    void autorizacoesSimultaneasDaMesmaSangriaLancamUmaVezSo() throws Exception {
        String turno = abrirTurno(caixa1, "PDV-1", "1000.00");
        String id = corpo(movimentar(caixa1, turno, "sangrias", "san-7", "400.00", "Cofre")).get("id").asText();
        int n = 5;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch largada = new CountDownLatch(1);
        List<Future<Integer>> futuros = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            futuros.add(pool.submit(() -> {
                largada.await();
                return decidir(gerente, loja1, id, "autorizar").andReturn().getResponse().getStatus();
            }));
        }
        largada.countDown();
        for (Future<Integer> f : futuros) {
            assertThat(f.get()).isEqualTo(200);
        }
        pool.shutdown();
        mvc.perform(get(url(loja1) + "/turnos/" + turno).header("Authorization", "Bearer " + caixa1))
                .andExpect(jsonPath("$.saldo").value(600.00));
        assertThat(jdbc.queryForObject("select count(*) from auditoria where acao = 'CAIXA_SANGRIA_AUTORIZADA' and loja_id = ?",
                Integer.class, loja1)).isEqualTo(1);
    }

    @Test
    void soOOperadorDoTurnoMovimentaEOutraLojaNaoEnxerga() throws Exception {
        String turno = abrirTurno(caixa1, "PDV-1", "100.00");
        movimentar(caixa2, turno, "suprimentos", "sup-3", "10.00", "Troco").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("TURNO_DE_OUTRO_OPERADOR"));
        movimentar(estoquista, turno, "suprimentos", "sup-4", "10.00", "Troco").andExpect(status().isForbidden());
        mvc.perform(get(url(loja1) + "/turnos/" + turno).header("Authorization", "Bearer " + gerenteOutraLoja))
                .andExpect(status().isForbidden());
        mvc.perform(get(url(loja2) + "/turnos/" + turno).header("Authorization", "Bearer " + gerenteOutraLoja))
                .andExpect(status().isNotFound());
        movimentar(caixa1, turno, "suprimentos", "sup-5", "0.00", "Troco").andExpect(status().isBadRequest());
        movimentar(caixa1, turno, "suprimentos", "sup-6", "10.00", " ").andExpect(status().isBadRequest());
    }

    @Test
    void turnoFechadoNaoRecebeMovimentoENaoAutorizaPendente() throws Exception {
        String turno = abrirTurno(caixa1, "PDV-1", "500.00");
        String id = corpo(movimentar(caixa1, turno, "sangrias", "san-8", "300.00", "Cofre")).get("id").asText();
        jdbc.update("update turno_caixa set status = 'FECHADO', fechado_em = now() where id = ?::uuid", turno);
        movimentar(caixa1, turno, "suprimentos", "sup-7", "10.00", "Troco").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("TURNO_FECHADO"));
        decidir(gerente, loja1, id, "autorizar").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("TURNO_FECHADO"));
    }

    @Test
    void listaMovimentosPendentesParaOGerenteEBancoProtegeOHistorico() throws Exception {
        String turno = abrirTurno(caixa1, "PDV-1", "500.00");
        movimentar(caixa1, turno, "sangrias", "san-9", "300.00", "Cofre").andExpect(status().isCreated());
        movimentar(caixa1, turno, "sangrias", "san-10", "50.00", "Cofre").andExpect(status().isCreated());
        mvc.perform(get(url(loja1) + "/movimentos?status=PENDENTE").header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)));
        mvc.perform(get(url(loja1) + "/movimentos?turnoId=" + turno).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$", hasSize(3)));
        mvc.perform(get(url(loja1) + "/movimentos?status=XYZ").header("Authorization", "Bearer " + gerente))
                .andExpect(status().isBadRequest());
        mvc.perform(get(url(loja1) + "/politica").header("Authorization", "Bearer " + caixa1))
                .andExpect(jsonPath("$.limiteSangriaSemAutorizacao").value(200.00));

        org.junit.jupiter.api.Assertions.assertThrows(Exception.class,
                () -> jdbc.update("delete from caixa_movimento where turno_id = ?::uuid", turno));
        org.junit.jupiter.api.Assertions.assertThrows(Exception.class,
                () -> jdbc.update("update caixa_movimento set valor = 1 where turno_id = ?::uuid and tipo = 'SANGRIA'", turno));
        org.junit.jupiter.api.Assertions.assertThrows(Exception.class,
                () -> jdbc.update("update turno_caixa set fundo_inicial = 1 where id = ?::uuid", turno));
    }

    @Test
    void gerenteEAdministradorTemAPermissaoDeAutorizarEOperadorNao() {
        assertThat(jdbc.queryForList("""
                select p.nome from perfil p join perfil_permissao pp on pp.perfil_id = p.id
                where p.loja_id = ? and pp.permissao = 'CAIXA_AUTORIZAR' order by p.nome
                """, String.class, loja1)).containsExactly("Administrador", "Gerente");
    }

    // ---------- apoio ----------

    String url(UUID loja) {
        return "/api/v1/lojas/" + loja + "/caixa";
    }

    ResultActions abrir(String token, UUID loja, String chave, String terminal, String fundo) throws Exception {
        return mvc.perform(post(url(loja) + "/turnos").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"chaveOperacao\":\"" + chave + "\",\"terminal\":\"" + terminal + "\",\"fundoInicial\":" + fundo + "}"));
    }

    String abrirTurno(String token, String terminal, String fundo) throws Exception {
        return corpo(abrir(token, loja1, "t-" + UUID.randomUUID(), terminal, fundo).andExpect(status().isCreated())).get("id").asText();
    }

    ResultActions movimentar(String token, String turno, String rota, String chave, String valor, String motivo) throws Exception {
        return mvc.perform(post(url(loja1) + "/turnos/" + turno + "/" + rota).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"chaveOperacao\":\"" + chave + "\",\"valor\":" + valor + ",\"motivo\":\"" + motivo + "\"}"));
    }

    ResultActions decidir(String token, UUID loja, String movimento, String acao) throws Exception {
        return mvc.perform(post(url(loja) + "/movimentos/" + movimento + "/" + acao).header("Authorization", "Bearer " + token));
    }

    ResultActions rejeitar(String token, String movimento, String motivo) throws Exception {
        return mvc.perform(post(url(loja1) + "/movimentos/" + movimento + "/rejeitar").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"motivo\":\"" + motivo + "\"}"));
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

    UUID idDe(String email) {
        return jdbc.queryForObject("select id from usuario where email = ?", UUID.class, email);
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
