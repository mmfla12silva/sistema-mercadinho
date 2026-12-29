package br.com.mercadinho.api.acesso;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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

/** Dados sintéticos; PostgreSQL isolado com as migrações Flyway reais. */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class AcessoIntegracaoTest {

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

    @BeforeEach
    void cenario() {
        jdbc.update("update usuario set bloqueado_ate = null, tentativas_falhas = 0");
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
    }

    // ---------- critério de aceite: operador com função permitida, negado em ajuste e em outra loja ----------

    @Test
    void operadorAcessaFuncoesPermitidasMasNaoAprovaAjusteNemAcessaOutraLoja() throws Exception {
        criarUsuario("op@teste.local", loja1, PerfisPadrao.OPERADOR_CAIXA);
        criarUsuario("admin2@teste.local", loja2, PerfisPadrao.ADMINISTRADOR);
        String token = entrar("op@teste.local", loja1);

        mvc.perform(get("/api/v1/auth/sessao").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.perfil.nome").value("Operador de Caixa"))
                .andExpect(jsonPath("$.permissoes", hasItem("PDV_OPERAR")))
                .andExpect(jsonPath("$.loja.id").value(loja1.toString()));

        UUID ajuste = UUID.randomUUID();
        mvc.perform(post("/api/v1/lojas/{l}/estoque/ajustes/{a}/aprovar", loja1, ajuste).header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("ACESSO_NEGADO"));
        mvc.perform(get("/api/v1/lojas/{l}/usuarios", loja2).header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/lojas/{l}/estoque/ajustes/{a}/aprovar", loja2, ajuste).header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());

        // as negativas ficam na auditoria da loja do operador
        Integer negadas = jdbc.queryForObject(
                "select count(*) from auditoria where loja_id = ? and acao in ('ACESSO_NEGADO','ACESSO_OUTRA_LOJA')", Integer.class, loja1);
        assertThat(negadas).isGreaterThanOrEqualTo(3);
    }

    @Test
    void gerenteAprovaAjusteNaPropriaLojaMasNaoEmOutra() throws Exception {
        criarUsuario("ger@teste.local", loja1, PerfisPadrao.GERENTE);
        String token = entrar("ger@teste.local", loja1);
        UUID ajuste = UUID.randomUUID();
        // autorizado: chega ao domínio, que não encontra o ajuste (404, e não 403)
        mvc.perform(post("/api/v1/lojas/{l}/estoque/ajustes/{a}/aprovar", loja1, ajuste).header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.codigo").value("AJUSTE_NAO_ENCONTRADO"));
        mvc.perform(post("/api/v1/lojas/{l}/estoque/ajustes/{a}/aprovar", loja2, ajuste).header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
    }

    @Test
    void requisicoesSemSessaoOuComTokenInvalidoSaoRecusadas() throws Exception {
        mvc.perform(get("/api/v1/auth/sessao")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/auth/sessao").header("Authorization", "Bearer invalido")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/lojas/{l}/usuarios", loja1)).andExpect(status().isUnauthorized());
    }

    // ---------- administração: criar perfil, vincular, revogar, auditar ----------

    @Test
    void administradorConfiguraPerfilVinculaERevogaComAuditoria() throws Exception {
        criarUsuario("adm@teste.local", loja1, PerfisPadrao.ADMINISTRADOR);
        String adm = entrar("adm@teste.local", loja1);

        JsonNode perfil = corpo(mvc.perform(post("/api/v1/lojas/{l}/perfis", loja1).header("Authorization", "Bearer " + adm)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nome\":\"Fiscal de Caixa\",\"permissoes\":[\"PDV_OPERAR\",\"RELATORIO_CONSULTAR\"]}"))
                .andExpect(status().isCreated()));

        JsonNode usuario = corpo(mvc.perform(post("/api/v1/lojas/{l}/usuarios", loja1).header("Authorization", "Bearer " + adm)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nome\":\"Fulana\",\"email\":\"Fulana@Teste.local\",\"senhaInicial\":\"" + SENHA + "\",\"perfilId\":\""
                                + perfil.get("id").asText() + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.perfilNome").value("Fiscal de Caixa")));

        String tokenFulana = entrar("fulana@teste.local", loja1);
        mvc.perform(get("/api/v1/auth/sessao").header("Authorization", "Bearer " + tokenFulana)).andExpect(status().isOk());

        // alterar permissões do perfil vale imediatamente na sessão já aberta
        mvc.perform(put("/api/v1/lojas/{l}/perfis/{p}", loja1, perfil.get("id").asText()).header("Authorization", "Bearer " + adm)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nome\":\"Fiscal de Caixa\",\"permissoes\":[\"CAIXA_OPERAR\"]}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/auth/sessao").header("Authorization", "Bearer " + tokenFulana))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.permissoes[0]").value("CAIXA_OPERAR"))
                .andExpect(jsonPath("$.permissoes.length()").value(1));

        // revogar o acesso encerra a sessão e impede novo login
        mvc.perform(delete("/api/v1/lojas/{l}/usuarios/{u}", loja1, usuario.get("id").asText()).header("Authorization", "Bearer " + adm))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/auth/sessao").header("Authorization", "Bearer " + tokenFulana)).andExpect(status().isUnauthorized());
        tentarLogin("fulana@teste.local", SENHA, loja1).andExpect(status().isForbidden());

        // trilha de auditoria
        mvc.perform(get("/api/v1/lojas/{l}/auditoria", loja1).header("Authorization", "Bearer " + adm))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].acao", hasItem("PERFIL_CRIADO")))
                .andExpect(jsonPath("$[*].acao", hasItem("USUARIO_VINCULADO")))
                .andExpect(jsonPath("$[*].acao", hasItem("PERFIL_ALTERADO")))
                .andExpect(jsonPath("$[*].acao", hasItem("ACESSO_REVOGADO")))
                .andExpect(jsonPath("$[*].acao", hasItem("LOGIN_SUCESSO")));
        // nada sensível na trilha
        Integer vazamentos = jdbc.queryForObject(
                "select count(*) from auditoria where detalhe ilike '%' || ? || '%' or detalhe ilike '%$2a$%'", Integer.class, SENHA);
        assertThat(vazamentos).isZero();
    }

    @Test
    void adminDeUmaLojaNaoGerenciaOutraNemUsaPerfilDeOutraLoja() throws Exception {
        criarUsuario("adm1@teste.local", loja1, PerfisPadrao.ADMINISTRADOR);
        criarUsuario("adm2@teste.local", loja2, PerfisPadrao.ADMINISTRADOR);
        UUID perfilLoja2 = perfilId(loja2, PerfisPadrao.OPERADOR_CAIXA);
        UUID usuarioLoja2 = jdbc.queryForObject("select id from usuario where email = 'adm2@teste.local'", UUID.class);
        String adm1 = entrar("adm1@teste.local", loja1);

        // rota de outra loja
        mvc.perform(get("/api/v1/lojas/{l}/perfis", loja2).header("Authorization", "Bearer " + adm1)).andExpect(status().isForbidden());
        mvc.perform(delete("/api/v1/lojas/{l}/usuarios/{u}", loja2, usuarioLoja2).header("Authorization", "Bearer " + adm1))
                .andExpect(status().isForbidden());
        // rota da própria loja, mas referenciando perfil e usuário de outra
        mvc.perform(post("/api/v1/lojas/{l}/usuarios", loja1).header("Authorization", "Bearer " + adm1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nome\":\"X\",\"email\":\"x@teste.local\",\"senhaInicial\":\"" + SENHA + "\",\"perfilId\":\"" + perfilLoja2 + "\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/v1/lojas/{l}/usuarios/{u}", loja1, usuarioLoja2).header("Authorization", "Bearer " + adm1))
                .andExpect(status().isNotFound());
        mvc.perform(put("/api/v1/lojas/{l}/perfis/{p}", loja1, perfilLoja2).header("Authorization", "Bearer " + adm1)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"nome\":\"Y\",\"permissoes\":[]}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void bancoRecusaVinculoComPerfilDeOutraLoja() {
        UUID usuario = criarUsuario("solto@teste.local", loja1, PerfisPadrao.OPERADOR_CAIXA);
        UUID perfilLoja2 = perfilId(loja2, PerfisPadrao.OPERADOR_CAIXA);
        assertThatThrownBy(() -> jdbc.update(
                "insert into vinculo_loja (id, usuario_id, loja_id, perfil_id) values (?, ?, ?, ?)",
                UUID.randomUUID(), usuario, loja2, perfilId(loja1, PerfisPadrao.OPERADOR_CAIXA)))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(perfilLoja2).isNotNull();
    }

    // ---------- proteções ----------

    @Test
    void naoRemoveNemRebaixaOUltimoAdministrador() throws Exception {
        UUID adminId = criarUsuario("unico@teste.local", loja1, PerfisPadrao.ADMINISTRADOR);
        String adm = entrar("unico@teste.local", loja1);
        mvc.perform(delete("/api/v1/lojas/{l}/usuarios/{u}", loja1, adminId).header("Authorization", "Bearer " + adm))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("ULTIMO_ADMINISTRADOR"));
        mvc.perform(put("/api/v1/lojas/{l}/usuarios/{u}/perfil", loja1, adminId).header("Authorization", "Bearer " + adm)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"perfilId\":\"" + perfilId(loja1, PerfisPadrao.OPERADOR_CAIXA) + "\"}"))
                .andExpect(status().isConflict());
        mvc.perform(put("/api/v1/lojas/{l}/perfis/{p}", loja1, perfilId(loja1, PerfisPadrao.ADMINISTRADOR)).header("Authorization", "Bearer " + adm)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"nome\":\"Administrador\",\"permissoes\":[]}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("PERFIL_PROTEGIDO"));
        // a tentativa desfeita não deixa alteração
        mvc.perform(get("/api/v1/auth/sessao").header("Authorization", "Bearer " + adm))
                .andExpect(status().isOk()).andExpect(jsonPath("$.perfil.nome").value("Administrador"));
    }

    @Test
    void ninguemConcedePermissaoQueNaoPossui() throws Exception {
        // perfil com gestão de perfis, mas sem aprovar ajuste
        criarUsuario("adm-perfis@teste.local", loja1, PerfisPadrao.ADMINISTRADOR);
        String adm = entrar("adm-perfis@teste.local", loja1);
        JsonNode perfil = corpo(mvc.perform(post("/api/v1/lojas/{l}/perfis", loja1).header("Authorization", "Bearer " + adm)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nome\":\"Coordenador\",\"permissoes\":[\"PERFIL_GERENCIAR\"]}"))
                .andExpect(status().isCreated()));
        criarUsuarioComPerfil("coord@teste.local", loja1, UUID.fromString(perfil.get("id").asText()));
        String coord = entrar("coord@teste.local", loja1);

        mvc.perform(post("/api/v1/lojas/{l}/perfis", loja1).header("Authorization", "Bearer " + coord)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nome\":\"Poderoso\",\"permissoes\":[\"AJUSTE_APROVAR\"]}"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/lojas/{l}/perfis/{p}", loja1, perfil.get("id").asText()).header("Authorization", "Bearer " + coord)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nome\":\"Coordenador\",\"permissoes\":[\"PERFIL_GERENCIAR\",\"USUARIO_GERENCIAR\"]}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void loginRecusaSenhaErradaEBloqueiaAposVariasFalhas() throws Exception {
        criarUsuario("bloq@teste.local", loja1, PerfisPadrao.OPERADOR_CAIXA);
        for (int i = 0; i < LoginService.MAX_FALHAS; i++) {
            tentarLogin("bloq@teste.local", "errada-errada", loja1).andExpect(status().isUnauthorized());
        }
        // mesmo com a senha certa, a conta fica bloqueada por um tempo
        tentarLogin("bloq@teste.local", SENHA, loja1).andExpect(status().isUnauthorized());
        tentarLogin("naoexiste@teste.local", SENHA, null).andExpect(status().isUnauthorized());
    }

    @Test
    void logoutRevogaASessaoESenhaNaoApareceNasRespostas() throws Exception {
        criarUsuario("sai@teste.local", loja1, PerfisPadrao.ESTOQUISTA);
        String corpoLogin = tentarLogin("sai@teste.local", SENHA, null).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(corpoLogin).doesNotContain("senha").doesNotContain("$2a$");
        String token = json.readTree(corpoLogin).get("token").asText();
        mvc.perform(post("/api/v1/auth/logout").header("Authorization", "Bearer " + token)).andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/auth/sessao").header("Authorization", "Bearer " + token)).andExpect(status().isUnauthorized());
        // só o hash do token é guardado
        Integer cru = jdbc.queryForObject("select count(*) from sessao where token_hash = ?", Integer.class, token);
        assertThat(cru).isZero();
    }

    @Test
    void usuarioComVariasLojasPrecisaInformarALoja() throws Exception {
        UUID u = criarUsuario("multi@teste.local", loja1, PerfisPadrao.OPERADOR_CAIXA);
        jdbc.update("insert into vinculo_loja (id, usuario_id, loja_id, perfil_id) values (?,?,?,?)",
                UUID.randomUUID(), u, loja2, perfilId(loja2, PerfisPadrao.OPERADOR_CAIXA));
        tentarLogin("multi@teste.local", SENHA, null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("LOJA_OBRIGATORIA"))
                .andExpect(jsonPath("$.lojas.length()").value(2))
                .andExpect(jsonPath("$.lojas[?(@.id=='" + loja2 + "')].nome").isNotEmpty());
        // senha errada nunca revela as lojas do usuário
        tentarLogin("multi@teste.local", "senha-errada-xx", null).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.lojas").doesNotExist());
        tentarLogin("multi@teste.local", SENHA, UUID.randomUUID()).andExpect(status().isForbidden());
        tentarLogin("multi@teste.local", SENHA, loja2).andExpect(status().isOk());
    }

    @Test
    void auditoriaNaoPodeSerAlteradaNemApagada() {
        criarUsuario("aud@teste.local", loja1, PerfisPadrao.GERENTE);
        assertThatThrownBy(() -> jdbc.update("update auditoria set acao = 'X'")).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> jdbc.update("delete from auditoria")).isInstanceOf(Exception.class);
    }

    // ---------- troca e redefinição de senha (AUTH-03) ----------

    static final String NOVA = "outra-senha-456";

    @Test
    void trocaAPropriaSenhaEncerraAsOutrasSessoesEAudita() throws Exception {
        UUID id = criarUsuario("troca@teste.local", loja1, PerfisPadrao.OPERADOR_CAIXA);
        String atual = entrar("troca@teste.local", loja1);
        String outra = entrar("troca@teste.local", loja1);

        trocarSenha(atual, SENHA, NOVA).andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/auth/sessao").header("Authorization", "Bearer " + atual)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/auth/sessao").header("Authorization", "Bearer " + outra)).andExpect(status().isUnauthorized());
        tentarLogin("troca@teste.local", SENHA, loja1).andExpect(status().isUnauthorized());
        tentarLogin("troca@teste.local", NOVA, loja1).andExpect(status().isOk());
        assertThat(auditorias(id, "SENHA_ALTERADA")).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from auditoria where detalhe like ? or detalhe like ?",
                Integer.class, "%" + NOVA + "%", "%" + SENHA + "%")).isZero();
    }

    @Test
    void trocaRecusaSenhaAtualErradaFracaOuIgualEBloqueiaAposCincoErros() throws Exception {
        UUID id = criarUsuario("erra@teste.local", loja1, PerfisPadrao.OPERADOR_CAIXA);
        String token = entrar("erra@teste.local", loja1);

        trocarSenha(token, SENHA, "curta").andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("SENHA_INVALIDA"));
        trocarSenha(token, SENHA, "ç".repeat(40)).andExpect(jsonPath("$.codigo").value("SENHA_INVALIDA"));
        trocarSenha(token, SENHA, SENHA).andExpect(jsonPath("$.codigo").value("SENHA_IGUAL"));
        for (int i = 0; i < 5; i++) {
            trocarSenha(token, "senha-errada-000", NOVA).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.codigo").value("SENHA_ATUAL_INCORRETA"));
        }
        trocarSenha(token, SENHA, NOVA).andExpect(jsonPath("$.codigo").value("SENHA_ATUAL_INCORRETA"));
        tentarLogin("erra@teste.local", SENHA, loja1).andExpect(status().isUnauthorized());
        assertThat(auditorias(id, "SENHA_TROCA_NEGADA")).isEqualTo(6);
        assertThat(auditorias(id, "SENHA_ALTERADA")).isZero();
    }

    @Test
    void administradorRedefineSenhaDesbloqueiaEEncerraSessoes() throws Exception {
        criarUsuario("adm-senha@teste.local", loja1, PerfisPadrao.ADMINISTRADOR);
        UUID op = criarUsuario("esqueceu@teste.local", loja1, PerfisPadrao.OPERADOR_CAIXA);
        String adm = entrar("adm-senha@teste.local", loja1);
        String sessaoDoOperador = entrar("esqueceu@teste.local", loja1);
        jdbc.update("update usuario set bloqueado_ate = now() + interval '10 minutes' where id = ?", op);

        redefinir(adm, loja1, op, NOVA).andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/auth/sessao").header("Authorization", "Bearer " + sessaoDoOperador))
                .andExpect(status().isUnauthorized());
        tentarLogin("esqueceu@teste.local", NOVA, loja1).andExpect(status().isOk());
        assertThat(auditorias(op, "SENHA_REDEFINIDA")).isZero(); // o operador da ação é o administrador
        assertThat(jdbc.queryForObject("select count(*) from auditoria where acao = 'SENHA_REDEFINIDA' and alvo_id = ?",
                Integer.class, op.toString())).isEqualTo(1);
    }

    @Test
    void redefinicaoRespeitaPermissaoLojaEAlcada() throws Exception {
        UUID adm = criarUsuario("alvo-adm@teste.local", loja1, PerfisPadrao.ADMINISTRADOR);
        UUID op = criarUsuario("alvo-op@teste.local", loja1, PerfisPadrao.OPERADOR_CAIXA);
        UUID perfilRh = UUID.randomUUID();
        jdbc.update("insert into perfil (id, loja_id, nome) values (?, ?, 'Só usuários')", perfilRh, loja1);
        jdbc.update("insert into perfil_permissao (perfil_id, permissao) values (?, 'USUARIO_GERENCIAR')", perfilRh);
        criarUsuarioComPerfil("rh@teste.local", loja1, perfilRh);
        String rh = entrar("rh@teste.local", loja1);
        String admin = entrar("alvo-adm@teste.local", loja1);
        String operador = entrar("alvo-op@teste.local", loja1);

        redefinir(operador, loja1, adm, NOVA).andExpect(status().isForbidden());
        redefinir(rh, loja1, adm, NOVA).andExpect(status().isForbidden());
        redefinir(admin, loja2, op, NOVA).andExpect(status().isForbidden());
        redefinir(admin, loja1, adm, NOVA).andExpect(jsonPath("$.codigo").value("USE_TROCA_DE_SENHA"));
        redefinir(admin, loja1, UUID.randomUUID(), NOVA).andExpect(status().isNotFound());
        redefinir(admin, loja1, op, "curta").andExpect(jsonPath("$.codigo").value("SENHA_INVALIDA"));
        jdbc.update("insert into vinculo_loja (id, usuario_id, loja_id, perfil_id) values (?, ?, ?, ?)",
                UUID.randomUUID(), op, loja2, perfilId(loja2, PerfisPadrao.OPERADOR_CAIXA));
        redefinir(admin, loja1, op, NOVA).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("USUARIO_EM_OUTRA_LOJA"));
        tentarLogin("alvo-op@teste.local", SENHA, loja1).andExpect(status().isOk());
    }

    ResultActions trocarSenha(String token, String atual, String nova) throws Exception {
        return mvc.perform(post("/api/v1/auth/senha").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"senhaAtual\":\"" + atual + "\",\"novaSenha\":\"" + nova + "\"}"));
    }

    ResultActions redefinir(String token, UUID loja, UUID usuario, String nova) throws Exception {
        return mvc.perform(put("/api/v1/lojas/{l}/usuarios/{u}/senha", loja, usuario).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"novaSenha\":\"" + nova + "\"}"));
    }

    int auditorias(UUID usuarioId, String acao) {
        return jdbc.queryForObject("select count(*) from auditoria where operador_id = ? and acao = ?", Integer.class, usuarioId, acao);
    }

    // ---------- apoio ----------

    UUID novaLoja(String nome) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into loja (id, nome) values (?, ?)", id, nome);
        perfisPadrao.garantir(id);
        return id;
    }

    UUID perfilId(UUID loja, String nome) {
        return jdbc.queryForObject("select id from perfil where loja_id = ? and nome = ?", UUID.class, loja, nome);
    }

    UUID criarUsuario(String email, UUID loja, String perfil) {
        return criarUsuarioComPerfil(email, loja, perfilId(loja, perfil));
    }

    UUID criarUsuarioComPerfil(String email, UUID loja, UUID perfilId) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into usuario (id, nome, email, senha_hash) values (?,?,?,?)", id, "Teste", email, encoder.encode(SENHA));
        jdbc.update("insert into vinculo_loja (id, usuario_id, loja_id, perfil_id) values (?,?,?,?)", UUID.randomUUID(), id, loja, perfilId);
        return id;
    }

    ResultActions tentarLogin(String email, String senha, UUID loja) throws Exception {
        String corpo = "{\"email\":\"" + email + "\",\"senha\":\"" + senha + "\"" + (loja == null ? "" : ",\"lojaId\":\"" + loja + "\"") + "}";
        return mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    String entrar(String email, UUID loja) throws Exception {
        String corpo = tentarLogin(email, SENHA, loja).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(corpo).get("token").asText();
    }

    JsonNode corpo(ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString());
    }
}
