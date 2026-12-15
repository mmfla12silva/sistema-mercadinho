package br.com.mercadinho.api.maquininha;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import br.com.mercadinho.api.acesso.PerfisPadrao;
import br.com.mercadinho.api.maquininha.MaquininhaSimulada.Cenario;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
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

/** PDV-05 (#92). Terminal simulado; dados sintéticos; PostgreSQL isolado com as migrações Flyway reais. */
@Testcontainers
@SpringBootTest(properties = {"mercadinho.maquininha.provedor=simulado", "mercadinho.maquininha.parcelas-maximas=12"})
@AutoConfigureMockMvc
class MaquininhaIntegracaoTest {

    static final String SENHA = "senha-de-teste-123";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired PerfisPadrao perfisPadrao;
    @Autowired ObjectMapper json;
    @Autowired MaquininhaSimulada terminal;

    UUID loja1;
    UUID loja2;
    String caixa;
    String gerente;
    String gerenteOutraLoja;
    String turno;
    String turnoGerente;
    UUID arroz;

    @BeforeEach
    void cenario() throws Exception {
        terminal.reiniciar();
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
        caixa = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        gerente = entrar(criarUsuario(loja1, PerfisPadrao.GERENTE), loja1);
        gerenteOutraLoja = entrar(criarUsuario(loja2, PerfisPadrao.GERENTE), loja2);
        arroz = novoProduto(loja1, "10.00", "100");
        turno = abrirTurno(caixa, loja1, "PDV-1", "100.00");
        turnoGerente = abrirTurno(gerente, loja1, "PDV-2", "100.00");
    }

    // ---------- critério 1: valor exato, vínculo à venda e desfechos ----------

    @Test
    void aprovacaoEnviaOValorExatoEFicaVinculadaAUmaUnicaVenda() throws Exception {
        JsonNode t = ler(cobrar(caixa, turno, "c-1", "CARTAO_DEBITO", "10.00", null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("APROVADA")).andExpect(jsonPath("$.valor").value(10.00))
                .andExpect(jsonPath("$.terminal").value("PDV-1")).andExpect(jsonPath("$.provedor").value("simulado"))
                .andExpect(jsonPath("$.ultimosDigitos").value("0000")).andExpect(jsonPath("$.vendaId").doesNotExist())
                .andReturn().getResponse().getContentAsString());
        String ref = t.get("referenciaProvedor").asText();

        JsonNode venda = ler(vender(caixa, turno, "v-1", "1", "CARTAO_DEBITO", "10.00", ref).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString());
        assertThat(jdbc.queryForObject("select venda_id from cartao_transacao where id = ?::uuid", UUID.class,
                t.get("id").asText())).isEqualTo(UUID.fromString(venda.get("id").asText()));
        assertThat(jdbc.queryForObject("select count(*) from venda_pagamento where referencia_externa = ?", Integer.class, ref))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'CARTAO_VINCULADO_VENDA'",
                Integer.class, loja1)).isEqualTo(1);

        // uma aprovação, uma venda: outra venda com a mesma referência é recusada
        vender(caixa, turno, "v-2", "1", "CARTAO_DEBITO", "10.00", ref).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("REFERENCIA_PAGAMENTO_JA_REGISTRADA"));
        // o reenvio da mesma venda devolve a original, sem nova cobrança nem novo vínculo
        vender(caixa, turno, "v-1", "1", "CARTAO_DEBITO", "10.00", ref).andExpect(status().isOk());
        assertThat(terminal.aprovadasNoTerminal()).isEqualTo(1);
    }

    @Test
    void valorDaVendaPrecisaSerOExatoDaAprovacao() throws Exception {
        JsonNode t = ler(cobrar(caixa, turno, "c-1", "CARTAO_CREDITO", "10.00", null).andReturn().getResponse().getContentAsString());
        // venda de 20,00 pagando 20,00 com uma transação de 10,00
        vender(caixa, turno, "v-1", "2", "CARTAO_CREDITO", "20.00", t.get("referenciaProvedor").asText())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("VALOR_DIVERGE_DA_TRANSACAO_CARTAO"));
        assertThat(contagem("venda")).isZero();
        assertThat(jdbc.queryForObject("select venda_id from cartao_transacao where id = ?::uuid", UUID.class,
                t.get("id").asText())).isNull();
    }

    @Test
    void recusaEDesistenciaNaoViramPagamentoELiberamOTerminal() throws Exception {
        terminal.programar(Cenario.RECUSAR, Cenario.DESISTIR);
        cobrar(caixa, turno, "c-1", "CARTAO_DEBITO", "10.00", null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("RECUSADA")).andExpect(jsonPath("$.referenciaProvedor").doesNotExist())
                .andExpect(jsonPath("$.motivo").value("Transação negada pelo emissor"));
        cobrar(caixa, turno, "c-2", "CARTAO_DEBITO", "10.00", null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("CANCELADA"));
        cobrar(caixa, turno, "c-3", "CARTAO_DEBITO", "10.00", null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("APROVADA"));
        assertThat(contagem("cartao_transacao")).isEqualTo(3);
    }

    @Test
    void debitoECreditoParceladoSeguemAsRegrasDoPiloto() throws Exception {
        cobrar(caixa, turno, "c-1", "CARTAO_CREDITO", "10.00", 3).andExpect(status().isCreated())
                .andExpect(jsonPath("$.parcelas").value(3)).andExpect(jsonPath("$.status").value("APROVADA"));
        cobrar(caixa, turno, "c-2", "CARTAO_DEBITO", "10.00", 2).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("PARCELAS_INVALIDAS"));
        cobrar(caixa, turno, "c-3", "CARTAO_CREDITO", "10.00", 13).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("PARCELAS_INVALIDAS"));
        cobrar(caixa, turno, "c-4", "PIX", "10.00", null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("MEIO_INVALIDO"));
        cobrar(caixa, turno, "c-5", "CARTAO_DEBITO", "10.005", null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("VALOR_INVALIDO"));
        cobrar(caixa, turno, "c-6", "CARTAO_DEBITO", "0", null).andExpect(status().isBadRequest());
        assertThat(contagem("cartao_transacao")).isEqualTo(1);
    }

    // ---------- critério 2: timeout, reinício e retorno duplicado ----------

    @Test
    void retornoPerdidoEhEsclarecidoPelaTentativaOriginalSemCobrarDeNovo() throws Exception {
        terminal.programar(Cenario.PERDER_DEPOIS);
        JsonNode t = ler(cobrar(caixa, turno, "c-1", "CARTAO_DEBITO", "10.00", null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("APROVADA")).andReturn().getResponse().getContentAsString());
        assertThat(terminal.aprovadasNoTerminal()).isEqualTo(1);
        assertThat(terminal.chamadasIniciar()).isEqualTo(1);

        // o cliente repete a chamada (retorno duplicado): devolve a original, sem nova chamada ao terminal
        cobrar(caixa, turno, "c-1", "CARTAO_DEBITO", "10.00", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(t.get("id").asText())).andExpect(jsonPath("$.status").value("APROVADA"));
        assertThat(terminal.chamadasIniciar()).isEqualTo(1);
        assertThat(terminal.aprovadasNoTerminal()).isEqualTo(1);
        assertThat(contagem("cartao_transacao")).isEqualTo(1);

        // a mesma chave com outro valor é conflito
        cobrar(caixa, turno, "c-1", "CARTAO_DEBITO", "11.00", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CHAVE_OPERACAO_REUTILIZADA"));

        // uma aprovação gera um único pagamento e uma única venda
        vender(caixa, turno, "v-1", "1", "CARTAO_DEBITO", "10.00", t.get("referenciaProvedor").asText())
                .andExpect(status().isCreated());
        assertThat(jdbc.queryForObject("select count(*) from venda_pagamento where loja_id = ? and meio = 'CARTAO_DEBITO'",
                Integer.class, loja1)).isEqualTo(1);
    }

    @Test
    void semRetornoEmNenhumaViaFicaPendenteVisivelEBloqueiaNovaCobrancaNoTerminal() throws Exception {
        terminal.programar(Cenario.PERDER_DEPOIS);
        terminal.consultaIndisponivel(true);
        JsonNode t = ler(cobrar(caixa, turno, "c-1", "CARTAO_DEBITO", "10.00", null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDENTE")).andReturn().getResponse().getContentAsString());

        // não cobra de novo: nova chave no mesmo terminal é recusada enquanto a tentativa estiver em aberto
        cobrar(caixa, turno, "c-2", "CARTAO_DEBITO", "10.00", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("TRANSACAO_CARTAO_PENDENTE"));
        assertThat(terminal.chamadasIniciar()).isEqualTo(1);
        // reenvio da mesma chave: continua pendente, sem nova chamada de cobrança
        cobrar(caixa, turno, "c-1", "CARTAO_DEBITO", "10.00", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDENTE"));
        assertThat(terminal.chamadasIniciar()).isEqualTo(1);

        // visível para a conciliação (#29): lista de pendências e resumo
        mvc.perform(get("/api/v1/lojas/{l}/maquininha/transacoes?apenasEmAberto=true", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(t.get("id").asText()));
        mvc.perform(get("/api/v1/lojas/{l}/conciliacao/resumo", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk()).andExpect(jsonPath("$.tentativasCartaoPendentes.length()").value(1))
                .andExpect(jsonPath("$.tentativasCartaoPendentes[0].status").value("PENDENTE"))
                .andExpect(jsonPath("$.tentativasCartaoPendentes[0].valor").value(10.00));

        // o terminal volta: a consulta esclarece a original e libera o terminal
        terminal.consultaIndisponivel(false);
        mvc.perform(post("/api/v1/lojas/{l}/maquininha/transacoes/{id}/consulta", loja1, t.get("id").asText())
                .header("Authorization", "Bearer " + caixa)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APROVADA"));
        assertThat(terminal.aprovadasNoTerminal()).isEqualTo(1);
        cobrar(caixa, turno, "c-2", "CARTAO_DEBITO", "10.00", null).andExpect(status().isCreated());
        mvc.perform(get("/api/v1/lojas/{l}/conciliacao/resumo", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.tentativasCartaoPendentes.length()").value(0));
    }

    @Test
    void chamadaPerdidaAntesDeChegarAoTerminalNaoCobraENaoDeixaPendencia() throws Exception {
        terminal.programar(Cenario.PERDER_ANTES);
        cobrar(caixa, turno, "c-1", "CARTAO_DEBITO", "10.00", null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("CANCELADA"))
                .andExpect(jsonPath("$.motivo").value(org.hamcrest.Matchers.containsString("nada foi cobrado")));
        assertThat(terminal.aprovadasNoTerminal()).isZero();
        cobrar(caixa, turno, "c-2", "CARTAO_DEBITO", "10.00", null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("APROVADA"));
    }

    @Test
    void tentativaInterrompidaPorReinicioEhConsultadaNoReenvio() throws Exception {
        // Reinício da API entre gravar a tentativa e chamar o terminal: a linha INICIADA sobrevive e o reenvio consulta.
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into cartao_transacao (id, loja_id, turno_id, terminal, operador_id, chave_operacao, impressao,
                                              correlacao, provedor, meio, valor, parcelas, status)
                select ?, ?, t.id, t.terminal, t.operador_id, 'c-reinicio', ?, ?, 'simulado', 'CARTAO_DEBITO', 10.00, 1, 'INICIADA'
                from turno_caixa t where t.id = ?::uuid
                """, id, loja1, turno + "|CARTAO_DEBITO|10.00|1", "MQ-" + id, turno);
        cobrar(caixa, turno, "c-novo", "CARTAO_DEBITO", "10.00", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("TRANSACAO_CARTAO_PENDENTE"));
        cobrar(caixa, turno, "c-reinicio", "CARTAO_DEBITO", "10.00", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id.toString())).andExpect(jsonPath("$.status").value("CANCELADA"));
        assertThat(terminal.chamadasIniciar()).isZero();
    }

    // ---------- critério 3: cancelamento, estorno, permissões, auditoria ----------

    @Test
    void cancelarTentativaEmAbertoExigeApenasOperarEDesfazerAprovacaoExigeEstorno() throws Exception {
        terminal.programar(Cenario.PERDER_DEPOIS);
        terminal.consultaIndisponivel(true);
        JsonNode pendente = ler(cobrar(caixa, turno, "c-1", "CARTAO_DEBITO", "10.00", null).andReturn().getResponse().getContentAsString());
        terminal.consultaIndisponivel(false);
        String id = pendente.get("id").asText();
        // a aprovação existe no terminal: o cancelamento descobre isso, mantém a aprovação e avisa
        cancelar(caixa, id, "cliente desistiu da compra").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("TRANSACAO_JA_APROVADA"));
        assertThat(situacao(id)).isEqualTo("APROVADA");

        // aprovada e sem venda: o operador sem ESTORNO_APROVAR não desfaz; o gerente sim
        cancelar(caixa, id, "cliente desistiu da compra").andExpect(status().isForbidden());
        cancelar(gerente, id, "cliente desistiu da compra").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELADA"));
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'CARTAO_COBRANCA_CANCELADA'",
                Integer.class, loja1)).isEqualTo(1);
        // cancelada não se cancela de novo
        cancelar(gerente, id, "tentando de novo").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("TRANSACAO_ENCERRADA"));
        cancelar(gerente, id, "x").andExpect(status().isBadRequest());
    }

    @Test
    void estornoLigadoATransacaoOriginalComPermissaoAuditoriaEReenvioSeguro() throws Exception {
        JsonNode t = ler(cobrar(caixa, turno, "c-1", "CARTAO_CREDITO", "10.00", 2).andReturn().getResponse().getContentAsString());
        String id = t.get("id").asText();
        // antes da venda, estornar não cabe: cancelar
        estornar(gerente, id, "e-0", null, "devolução do cliente").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("TRANSACAO_NAO_ESTORNAVEL"));
        vender(caixa, turno, "v-1", "1", "CARTAO_CREDITO", "10.00", t.get("referenciaProvedor").asText()).andExpect(status().isCreated());
        // aprovada e vinculada: só o estorno desfaz
        cancelar(gerente, id, "cliente desistiu da compra").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("TRANSACAO_VINCULADA_A_VENDA"));

        estornar(caixa, id, "e-1", null, "devolução do cliente").andExpect(status().isForbidden());
        assertThat(terminal.estornosNoTerminal()).isZero();

        // estorno parcial, depois o restante; mais que o restante é recusado
        JsonNode e1 = ler(estornar(gerente, id, "e-1", "4.00", "devolução parcial").andExpect(status().isCreated())
                .andExpect(jsonPath("$.transacao.status").value("APROVADA"))
                .andExpect(jsonPath("$.transacao.valorEstornado").value(4.00)).andReturn().getResponse().getContentAsString());
        assertThat(e1.get("referenciaEstorno").asText()).isNotBlank();
        // reenvio com a mesma chave: 200, mesma referência, nenhum estorno novo no terminal
        estornar(gerente, id, "e-1", "4.00", "devolução parcial").andExpect(status().isOk())
                .andExpect(jsonPath("$.referenciaEstorno").value(e1.get("referenciaEstorno").asText()));
        estornar(gerente, id, "e-1", "5.00", "devolução parcial").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CHAVE_OPERACAO_REUTILIZADA"));
        assertThat(terminal.estornosNoTerminal()).isEqualTo(1);
        estornar(gerente, id, "e-2", "7.00", "excede o restante").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("ESTORNO_MAIOR_QUE_O_COBRADO"));
        estornar(gerente, id, "e-3", null, "restante da devolução").andExpect(status().isCreated())
                .andExpect(jsonPath("$.transacao.status").value("ESTORNADA"))
                .andExpect(jsonPath("$.transacao.valorEstornado").value(10.00));
        assertThat(terminal.estornosNoTerminal()).isEqualTo(2);

        // auditoria e trilha imutável, ligadas à transação original e ao operador
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'CARTAO_ESTORNADO' and alvo_id = ?",
                Integer.class, loja1, id)).isEqualTo(2);
        mvc.perform(get("/api/v1/lojas/{l}/maquininha/transacoes/{id}", loja1, id).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk()).andExpect(jsonPath("$.eventos[?(@.tipo=='ESTORNO')]").value(org.hamcrest.Matchers.hasSize(2)))
                .andExpect(jsonPath("$.eventos[?(@.tipo=='VINCULO_VENDA')]").value(org.hamcrest.Matchers.hasSize(1)));
        Assertions.assertThrows(Exception.class,
                () -> jdbc.update("update cartao_transacao_evento set detalhe = 'x' where transacao_id = ?::uuid", id));
    }

    // ---------- critério 4: registro manual autorizado (#30) ----------

    @Test
    void registroManualExigeAutorizacaoEConciliarATentativaPendenteAntes() throws Exception {
        // gerente cobra no PDV-2 e o retorno se perde (terminal fora do ar)
        terminal.programar(Cenario.PERDER_DEPOIS);
        terminal.consultaIndisponivel(true);
        JsonNode pendente = ler(cobrar(gerente, turnoGerente, "c-1", "CARTAO_DEBITO", "10.00", null).andReturn().getResponse().getContentAsString());
        assertThat(pendente.get("status").asText()).isEqualTo("PENDENTE");
        String id = pendente.get("id").asText();

        // operador sem autorização não registra cartão manualmente (referência que não veio da maquininha)
        vender(caixa, turno, "v-m1", "1", "CARTAO_DEBITO", "10.00", "COMPROVANTE-9").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("REGISTRO_MANUAL_NAO_AUTORIZADO"));
        // quem autoriza, no terminal com tentativa pendente, precisa conciliar antes
        vender(gerente, turnoGerente, "v-m2", "1", "CARTAO_DEBITO", "10.00", "COMPROVANTE-9").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("TRANSACAO_CARTAO_PENDENTE_CONCILIAR"));
        assertThat(contagem("venda")).isZero();

        // só quem tem CAIXA_AUTORIZAR resolve manualmente; o motivo e a referência são obrigatórios
        resolver(caixa, id, "NAO_COBRADA", null, "terminal sem rede").andExpect(status().isForbidden());
        resolver(gerente, id, "NAO_COBRADA", null, "x").andExpect(status().isBadRequest());
        resolver(gerente, id, "COBRADA", null, "comprovante do terminal").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("REFERENCIA_OBRIGATORIA"));
        // a consulta ao terminal continua indisponível: vale o registro manual, auditado
        resolver(gerente, id, "NAO_COBRADA", null, "terminal sem rede, nada cobrado no comprovante")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELADA"))
                .andExpect(jsonPath("$.resolucaoManual").value(true));
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'CARTAO_RESOLUCAO_MANUAL'",
                Integer.class, loja1)).isEqualTo(1);

        // conciliada a pendência, o registro manual autorizado passa e fica auditado
        vender(gerente, turnoGerente, "v-m2", "1", "CARTAO_DEBITO", "10.00", "COMPROVANTE-9").andExpect(status().isCreated());
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'CARTAO_REGISTRO_MANUAL'",
                Integer.class, loja1)).isEqualTo(1);
    }

    @Test
    void resolucaoManualComoCobradaLigaAReferenciaDoComprovanteAVenda() throws Exception {
        terminal.programar(Cenario.PERDER_DEPOIS);
        terminal.consultaIndisponivel(true);
        JsonNode pendente = ler(cobrar(caixa, turno, "c-1", "CARTAO_DEBITO", "10.00", null).andReturn().getResponse().getContentAsString());
        String id = pendente.get("id").asText();
        resolver(gerente, id, "COBRADA", "NSU-COMPROVANTE-1", "comprovante impresso no terminal")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APROVADA"))
                .andExpect(jsonPath("$.referenciaProvedor").value("NSU-COMPROVANTE-1"));
        vender(caixa, turno, "v-1", "1", "CARTAO_DEBITO", "10.00", "NSU-COMPROVANTE-1").andExpect(status().isCreated());
        assertThat(jdbc.queryForObject("select venda_id is not null from cartao_transacao where id = ?::uuid", Boolean.class, id))
                .isTrue();
        // já encerrada: não se resolve de novo
        resolver(gerente, id, "NAO_COBRADA", null, "tentando de novo").andExpect(status().isConflict());
    }

    @Test
    void quandoOTerminalJaSabeODesfechoElePrevaleceSobreORegistroManual() throws Exception {
        terminal.programar(Cenario.PERDER_DEPOIS);
        terminal.consultaIndisponivel(true);
        JsonNode pendente = ler(cobrar(caixa, turno, "c-1", "CARTAO_DEBITO", "10.00", null).andReturn().getResponse().getContentAsString());
        terminal.consultaIndisponivel(false);
        resolver(gerente, pendente.get("id").asText(), "NAO_COBRADA", null, "achei que não cobrou").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APROVADA")).andExpect(jsonPath("$.resolucaoManual").value(false));
    }

    // ---------- segurança, isolamento e configuração ----------

    @Test
    void naoGuardaPanCompletoNemSegredosEMascaraDigitosNoMotivo() {
        var r = new MaquininhaProvedor.Resposta(MaquininhaProvedor.Situacao.RECUSADA, "R1", "VISA", "4111 1111 1111 1111",
                "Cartão 4111111111111111 negado");
        assertThat(r.ultimosDigitos()).isEqualTo("1111");
        assertThat(r.motivo()).doesNotContain("4111111111111111").contains("***");
        assertThat(new MaquininhaProvedor.Resposta(MaquininhaProvedor.Situacao.APROVADA, "R", null, "12", null).ultimosDigitos()).isNull();
        // o banco só aceita quatro dígitos nessa coluna
        Assertions.assertThrows(Exception.class, () -> jdbc.update(
                "insert into cartao_transacao (id, loja_id, turno_id, terminal, operador_id, chave_operacao, impressao, correlacao, "
                        + "provedor, meio, valor, status, ultimos_digitos) select gen_random_uuid(), ?, t.id, 'X', t.operador_id, 'k', 'i', "
                        + "'c-pan', 'p', 'CARTAO_DEBITO', 1, 'RECUSADA', '4111111111111111' from turno_caixa t limit 1", loja1));
    }

    @Test
    void transacoesSaoDaLojaDaSessao() throws Exception {
        JsonNode t = ler(cobrar(caixa, turno, "c-1", "CARTAO_DEBITO", "10.00", null).andReturn().getResponse().getContentAsString());
        mvc.perform(get("/api/v1/lojas/{l}/maquininha/transacoes/{id}", loja2, t.get("id").asText())
                .header("Authorization", "Bearer " + gerenteOutraLoja)).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/lojas/{l}/maquininha/transacoes/{id}", loja1, t.get("id").asText())
                .header("Authorization", "Bearer " + gerenteOutraLoja)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/maquininha/transacoes", loja2).header("Authorization", "Bearer " + gerenteOutraLoja))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(post("/api/v1/lojas/{l}/maquininha/transacoes/{id}/consulta", loja1, t.get("id").asText()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void soOOperadorDoTurnoAbertoCobra() throws Exception {
        cobrar(caixa, turnoGerente, "c-1", "CARTAO_DEBITO", "10.00", null).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("TURNO_DE_OUTRO_OPERADOR"));
        assertThat(contagem("cartao_transacao")).isZero();
    }

    // ---------- helpers ----------

    ResultActions cobrar(String token, String turnoId, String chave, String meio, String valor, Integer parcelas) throws Exception {
        Map<String, Object> corpo = new LinkedHashMap<>();
        corpo.put("chaveOperacao", chave);
        corpo.put("turnoId", turnoId);
        corpo.put("meio", meio);
        corpo.put("valor", new BigDecimal(valor));
        if (parcelas != null) {
            corpo.put("parcelas", parcelas);
        }
        return mvc.perform(post("/api/v1/lojas/{l}/maquininha/transacoes", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(corpo)));
    }

    ResultActions cancelar(String token, String id, String motivo) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/maquininha/transacoes/{id}/cancelamento", loja1, id)
                .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("motivo", motivo))));
    }

    ResultActions estornar(String token, String id, String chave, String valor, String motivo) throws Exception {
        Map<String, Object> corpo = new LinkedHashMap<>();
        corpo.put("chaveOperacao", chave);
        if (valor != null) {
            corpo.put("valor", new BigDecimal(valor));
        }
        corpo.put("motivo", motivo);
        return mvc.perform(post("/api/v1/lojas/{l}/maquininha/transacoes/{id}/estorno", loja1, id)
                .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(corpo)));
    }

    ResultActions resolver(String token, String id, String acao, String referencia, String motivo) throws Exception {
        Map<String, Object> corpo = new LinkedHashMap<>();
        corpo.put("acao", acao);
        if (referencia != null) {
            corpo.put("referencia", referencia);
        }
        corpo.put("motivo", motivo);
        return mvc.perform(post("/api/v1/lojas/{l}/maquininha/transacoes/{id}/resolucao-manual", loja1, id)
                .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(corpo)));
    }

    ResultActions vender(String token, String turnoId, String chave, String qtd, String meio, String valor, String referencia) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"turnoId\":\"" + turnoId + "\",\"itens\":[{\"produtoId\":\"" + arroz
                + "\",\"quantidade\":" + qtd + "}],\"pagamentos\":[{\"meio\":\"" + meio + "\",\"valor\":" + valor
                + ",\"referenciaExterna\":\"" + referencia + "\"}]}";
        return mvc.perform(post("/api/v1/lojas/{l}/vendas", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    String situacao(String transacaoId) {
        return jdbc.queryForObject("select status from cartao_transacao where id = ?::uuid", String.class, transacaoId);
    }

    JsonNode ler(String corpo) {
        try {
            return json.readTree(corpo);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    String abrirTurno(String token, UUID loja, String terminalNome, String fundo) throws Exception {
        String corpo = "{\"chaveOperacao\":\"t-" + UUID.randomUUID() + "\",\"terminal\":\"" + terminalNome + "\",\"fundoInicial\":" + fundo + "}";
        return ler(mvc.perform(post("/api/v1/lojas/{l}/caixa/turnos", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString()).get("id").asText();
    }

    int contagem(String tabela) {
        return jdbc.queryForObject("select count(*) from " + tabela + " where loja_id = ?", Integer.class, loja1);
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
}
