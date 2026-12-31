package br.com.mercadinho.api.conciliacao;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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

/** FIN-02. Dados sintéticos; PostgreSQL isolado com as migrações Flyway reais. */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class ConciliacaoIntegracaoTest {

    static final String SENHA = "senha-de-teste-123";
    static final String CABECALHO = "tipo;meio;referencia;data;data_credito;bruto;taxa;liquido\n";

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
    String gerente;
    String gerenteOutraLoja;
    String turno;
    String turnoGerente;
    UUID arroz;

    @BeforeEach
    void cenario() throws Exception {
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
        caixa = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        gerente = entrar(criarUsuario(loja1, PerfisPadrao.GERENTE), loja1);
        gerenteOutraLoja = entrar(criarUsuario(loja2, PerfisPadrao.GERENTE), loja2);
        arroz = novoProduto(loja1, "10.00", "100");
        turno = abrirTurno(caixa, loja1, "PDV-1", "100.00");
        turnoGerente = abrirTurno(gerente, loja1, "PDV-2", "100.00");
    }

    // ---------- importação idempotente, taxas e líquido ----------

    @Test
    void importarOMesmoArquivoDuasVezesNaoDuplicaLancamentos() throws Exception {
        vender("v-1", "1", "PIX", "10.00", "TX-1");
        vender("v-2", "2", "CARTAO_CREDITO", "20.00", "NSU-2");
        String csv = CABECALHO
                + "VENDA;PIX;TX-1;2026-12-01;2026-12-01;10,00;0,05;9,95\n"
                + "VENDA;CARTAO_CREDITO;NSU-2;2026-12-01;2026-12-31;20,00;0,80;19,20\n";

        JsonNode primeiro = corpo(importar(gerente, "Adq X", "extrato.csv", csv).andExpect(status().isCreated())
                .andExpect(jsonPath("$.repetido").value(false)).andExpect(jsonPath("$.conciliadas").value(2))
                .andExpect(jsonPath("$.pendentes").value(0)));
        int transacoes = contagem("conciliacao_transacao");
        assertThat(transacoes).isEqualTo(2);

        // mesmo conteúdo, com outro nome e quebras de linha do Windows: devolve o original, nada novo
        JsonNode segundo = corpo(importar(gerente, "Adq X", "extrato-copia.csv", csv.replace("\n", "\r\n"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.repetido").value(true)));
        assertThat(segundo.get("id").asText()).isEqualTo(primeiro.get("id").asText());
        assertThat(contagem("conciliacao_transacao")).isEqualTo(transacoes);
        assertThat(contagem("conciliacao_arquivo")).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'CONCILIACAO_IMPORTADA'",
                Integer.class, loja1)).isEqualTo(1);

        // recebimento líquido, taxas e totais por meio
        mvc.perform(get("/api/v1/lojas/{l}/conciliacao/resumo", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bruto").value(30.00))
                .andExpect(jsonPath("$.taxas").value(0.85))
                .andExpect(jsonPath("$.recebimentoLiquido").value(29.15))
                .andExpect(jsonPath("$.conciliadas").value(2))
                .andExpect(jsonPath("$.pagamentosSemRetorno.length()").value(0));
        mvc.perform(get("/api/v1/lojas/{l}/conciliacao/transacoes", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[?(@.referenciaExterna=='NSU-2')].taxa").value(0.80))
                .andExpect(jsonPath("$[?(@.referenciaExterna=='NSU-2')].valorLiquido").value(19.20));
    }

    @Test
    void arquivosQueSeSobrepoemNaoDuplicamETransacaoComValorDiferenteVoltaComoConflito() throws Exception {
        vender("v-1", "1", "PIX", "10.00", "TX-1");
        importar(gerente, "Adq X", "a.csv", CABECALHO + "VENDA;PIX;TX-1;2026-12-01;;10,00;0,05;9,95\n")
                .andExpect(status().isCreated());
        // outro arquivo repete TX-1 (mesmo valor) e TX-9 (nova)
        importar(gerente, "Adq X", "b.csv", CABECALHO + "VENDA;PIX;tx-1;2026-12-01;;10,00;0,05;9,95\n"
                + "VENDA;PIX;TX-9;2026-12-02;;5,00;0,02;4,98\n")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.ignoradas").value(1))
                .andExpect(jsonPath("$.referenciasConflitantes.length()").value(0));
        // outro ainda repete TX-1 com valor diferente: ignorada e sinalizada
        importar(gerente, "Adq X", "c.csv", CABECALHO + "VENDA;PIX;TX-1;2026-12-01;;11,00;0,05;10,95\n"
                + "VENDA;PIX;TX-8;2026-12-02;;1,00;0,00;1,00\n")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.ignoradas").value(1))
                .andExpect(jsonPath("$.referenciasConflitantes[0]").value("TX-1"));
        assertThat(contagem("conciliacao_transacao")).isEqualTo(3);
    }

    @Test
    void arquivoInvalidoEhRecusadoInteiroSemGravarNada() throws Exception {
        importar(gerente, "Adq X", "ruim.csv", CABECALHO
                + "VENDA;PIX;TX-1;2026-12-01;;10,00;0,05;9,95\n"
                + "VENDA;PIX;TX-2;2026-12-01;;10,00;0,05;9,00\n"   // líquido incoerente
                + "VENDA;BOLETO;TX-3;2026-12-01;;10,00;0,05;9,95\n"
                + "VENDA;PIX;TX-1;2026-12-01;;10,00;0,05;9,95\n")  // repetida
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("ARQUIVO_INVALIDO"))
                .andExpect(jsonPath("$.mensagem").value(org.hamcrest.Matchers.containsString("linha 3")))
                .andExpect(jsonPath("$.mensagem").value(org.hamcrest.Matchers.containsString("linha 4")))
                .andExpect(jsonPath("$.mensagem").value(org.hamcrest.Matchers.containsString("linha 5")));
        assertThat(contagem("conciliacao_arquivo")).isZero();
        assertThat(contagem("conciliacao_transacao")).isZero();
        importar(gerente, "Adq X", "sem-cab.csv", "VENDA;PIX;TX-1\n").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("CABECALHO_INVALIDO"));
    }

    // ---------- divergências e resolução auditada ----------

    @Test
    void divergenciasPorTransacaoEResolucaoAuditada() throws Exception {
        vender("v-1", "1", "PIX", "10.00", "TX-OK");
        vender("v-2", "2", "CARTAO_DEBITO", "20.00", "NSU-VAL");
        vender("v-3", "1", "CARTAO_CREDITO", "10.00", "NSU-SEM-RETORNO");
        String csv = CABECALHO
                + "VENDA;PIX;TX-OK;2026-12-01;;10,00;0,05;9,95\n"
                + "VENDA;CARTAO_DEBITO;NSU-VAL;2026-12-01;;25,00;0,50;24,50\n"      // PDV tem 20,00
                + "VENDA;PIX;TX-FORA;2026-12-01;;15,00;0,07;14,93\n"                // sem venda no PDV
                + "ESTORNO;PIX;TX-EST;2026-12-02;;10,00;0,00;10,00\n";              // sem estorno no PDV
        importar(gerente, "Adq X", "div.csv", csv).andExpect(status().isCreated())
                .andExpect(jsonPath("$.conciliadas").value(1)).andExpect(jsonPath("$.pendentes").value(3));

        JsonNode pendentes = corpo(mvc.perform(get("/api/v1/lojas/{l}/conciliacao/transacoes?status=PENDENTE", loja1)
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
        assertThat(pendentes).hasSize(3);
        JsonNode valor = achar(pendentes, "NSU-VAL");
        assertThat(valor.get("divergencia").asText()).isEqualTo("VALOR_DIFERENTE");
        assertThat(valor.get("valorSistema").decimalValue()).isEqualByComparingTo("20.00");
        assertThat(achar(pendentes, "TX-FORA").get("divergencia").asText()).isEqualTo("SEM_REGISTRO");

        // pagamento do PDV que o extrato não trouxe
        mvc.perform(get("/api/v1/lojas/{l}/conciliacao/resumo", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.pendentes").value(3))
                .andExpect(jsonPath("$.pagamentosSemRetorno.length()").value(1))
                .andExpect(jsonPath("$.pagamentosSemRetorno[0].referenciaExterna").value("NSU-SEM-RETORNO"))
                .andExpect(jsonPath("$.estornos").value(10.00));

        // resolução exige motivo, ação compatível e só vale uma vez
        String idValor = valor.get("id").asText();
        resolver(gerente, idValor, "ESTORNADA_EXTERNAMENTE", "Cliente pagou a diferença").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("ACAO_INCOMPATIVEL"));
        resolver(gerente, idValor, "ACEITAR_DIVERGENCIA", "ab").andExpect(status().isBadRequest());
        resolver(gerente, idValor, "ACEITAR_DIVERGENCIA", "Gorjeta incluída na maquininha").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RESOLVIDA"))
                .andExpect(jsonPath("$.resolucaoAcao").value("ACEITAR_DIVERGENCIA"))
                .andExpect(jsonPath("$.resolucaoMotivo").value("Gorjeta incluída na maquininha"));
        resolver(gerente, idValor, "ACEITAR_DIVERGENCIA", "Outra tentativa").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("TRANSACAO_NAO_PENDENTE"));
        assertThat(contagem("conciliacao_resolucao")).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'CONCILIACAO_DIVERGENCIA_RESOLVIDA' and operador_id is not null",
                Integer.class, loja1)).isEqualTo(1);

        // a resolução é registro imutável
        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.dao.DataAccessException.class,
                () -> jdbc.update("update conciliacao_resolucao set motivo = 'adulterado'"));
        mvc.perform(get("/api/v1/lojas/{l}/conciliacao/resumo", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.pendentes").value(2)).andExpect(jsonPath("$.resolvidas").value(1));
    }

    @Test
    void estornoDoExtratoConciliaComAReferenciaDaRestituicaoDoPdv() throws Exception {
        String vendaId = vender("v-1", "2", "PIX", "20.00", "TX-V").get("id").asText();
        mvc.perform(post("/api/v1/lojas/{l}/vendas/{v}/cancelamento", loja1, vendaId)
                .header("Authorization", "Bearer " + gerente).contentType(MediaType.APPLICATION_JSON)
                .content("{\"chaveOperacao\":\"c-1\",\"turnoId\":\"" + turnoGerente + "\",\"motivo\":\"Cliente desistiu\","
                        + "\"restituicoes\":[{\"meio\":\"PIX\",\"valor\":20.00,\"referenciaExterna\":\"TX-E\"}]}"))
                .andExpect(status().isCreated());
        importar(gerente, "PSP Y", "pix.csv", CABECALHO
                + "VENDA;PIX;TX-V;2026-12-01;;20,00;0,10;19,90\n"
                + "ESTORNO;PIX;TX-E;2026-12-02;;20,00;0,00;20,00\n")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.conciliadas").value(2));
        mvc.perform(get("/api/v1/lojas/{l}/conciliacao/resumo", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.recebimentoLiquido").value(-0.10)).andExpect(jsonPath("$.estornos").value(20.00));
    }

    // ---------- venda em estado incerto após timeout ----------

    @Test
    void pagamentoConfirmadoForaAposTimeoutFicaPendenteEConciliaSemCobrancaOuBaixaDuplicada() throws Exception {
        // o PSP confirmou o Pix, mas a venda não foi registrada (timeout): a consulta pela referência vem vazia
        mvc.perform(get("/api/v1/lojas/{l}/vendas?referenciaPagamento=TX-TIMEOUT", loja1).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        JsonNode arquivo = corpo(importar(gerente, "PSP Y", "dia.csv", CABECALHO
                + "VENDA;PIX;TX-TIMEOUT;2026-12-01;;10,00;0,05;9,95\n").andExpect(status().isCreated())
                .andExpect(jsonPath("$.pendentes").value(1)));
        // pendência visível, sem nenhum efeito no PDV
        mvc.perform(get("/api/v1/lojas/{l}/conciliacao/transacoes?status=PENDENTE", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].divergencia").value("SEM_REGISTRO"));
        assertThat(contagem("venda")).isZero();
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("100");

        // reprocessar sem venda não muda nada nem cria venda
        mvc.perform(post("/api/v1/lojas/{l}/conciliacao/reprocessamento", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.avaliadas").value(1)).andExpect(jsonPath("$.conciliadas").value(0))
                .andExpect(jsonPath("$.pendentes").value(1));
        assertThat(contagem("venda")).isZero();

        // o PDV registra a venda com a chave original e a referência (finalização idempotente)
        vender("v-timeout", "1", "PIX", "10.00", "TX-TIMEOUT");
        mvc.perform(post("/api/v1/lojas/{l}/conciliacao/reprocessamento", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.conciliadas").value(1)).andExpect(jsonPath("$.pendentes").value(0));
        // reprocessar de novo é inócuo
        mvc.perform(post("/api/v1/lojas/{l}/conciliacao/reprocessamento", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.avaliadas").value(0));

        // reenvio da mesma venda e nova tentativa com a mesma referência não cobram nem baixam de novo
        vender("v-timeout", "1", "PIX", "10.00", "TX-TIMEOUT", status().isOk());
        vender("v-timeout-2", "1", "PIX", "10.00", "TX-TIMEOUT", status().isConflict());
        assertThat(contagem("venda")).isEqualTo(1);
        assertThat(contagem("venda_pagamento")).isEqualTo(1);
        assertThat(saldoEstoque(arroz)).isEqualByComparingTo("99");
        assertThat(jdbc.queryForObject("select count(*) from estoque_movimento where tipo = 'VENDA' and loja_id = ?", Integer.class, loja1))
                .isEqualTo(1);

        // importar o mesmo arquivo depois não recria a pendência
        importar(gerente, "PSP Y", "dia.csv", CABECALHO + "VENDA;PIX;TX-TIMEOUT;2026-12-01;;10,00;0,05;9,95\n")
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/lojas/{l}/conciliacao/arquivos/{a}", loja1, arquivo.get("id").asText())
                .header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.conciliadas").value(1)).andExpect(jsonPath("$.pendentes").value(0));
    }

    @Test
    void transacaoConfirmadaForaEDevolvidaAoClientePodeSerResolvidaComMotivo() throws Exception {
        importar(gerente, "PSP Y", "dia.csv", CABECALHO + "VENDA;PIX;TX-SOLTA;2026-12-01;;10,00;0,05;9,95\n")
                .andExpect(status().isCreated());
        String id = jdbc.queryForObject("select id::text from conciliacao_transacao where loja_id = ?", String.class, loja1);
        resolver(gerente, id, "ESTORNADA_EXTERNAMENTE", "Devolvido ao cliente pelo app do PSP").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RESOLVIDA"));
        // resolvida não volta a ser avaliada pelo reprocessamento
        mvc.perform(post("/api/v1/lojas/{l}/conciliacao/reprocessamento", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.avaliadas").value(0));
    }

    // ---------- permissões e loja ----------

    @Test
    void permissoesELojaSaoValidadasNaApi() throws Exception {
        String csv = CABECALHO + "VENDA;PIX;TX-1;2026-12-01;;10,00;0,05;9,95\n";
        importar(caixa, "Adq X", "a.csv", csv).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/lojas/{l}/conciliacao/resumo", loja1).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isForbidden());
        // gerente de outra loja não opera nesta
        mvc.perform(post("/api/v1/lojas/{l}/conciliacao/arquivos", loja1).header("Authorization", "Bearer " + gerenteOutraLoja)
                .contentType(MediaType.APPLICATION_JSON).content(corpoImportacao("Adq X", "a.csv", csv)))
                .andExpect(status().isForbidden());

        importar(gerente, "Adq X", "a.csv", csv).andExpect(status().isCreated());
        String id = jdbc.queryForObject("select id::text from conciliacao_transacao where loja_id = ?", String.class, loja1);
        // dados de uma loja não aparecem na outra
        mvc.perform(get("/api/v1/lojas/{l}/conciliacao/transacoes", loja2).header("Authorization", "Bearer " + gerenteOutraLoja))
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/v1/lojas/{l}/conciliacao/transacoes/{t}", loja2, id).header("Authorization", "Bearer " + gerenteOutraLoja))
                .andExpect(status().isNotFound());
        resolver(caixa, id, "ACEITAR_DIVERGENCIA", "Sem permissão").andExpect(status().isForbidden());
        // a mesma referência em outra loja é independente
        mvc.perform(post("/api/v1/lojas/{l}/conciliacao/arquivos", loja2).header("Authorization", "Bearer " + gerenteOutraLoja)
                .contentType(MediaType.APPLICATION_JSON).content(corpoImportacao("Adq X", "a.csv", csv)))
                .andExpect(status().isCreated());
    }

    @Test
    void transacoesDeUmaVendaSaoAchadasMesmoForaDaPrimeiraPagina() throws Exception {
        String venda = vender("v-1", "1", "PIX", "10.00", "TX-ANTIGA").get("id").asText();
        vender("v-2", "1", "PIX", "10.00", "TX-NOVA");
        importar(gerente, "Adq X", "a.csv", CABECALHO
                + "VENDA;PIX;TX-ANTIGA;2026-12-01;;10,00;0,05;9,95\n"
                + "VENDA;PIX;TX-NOVA;2026-12-02;;10,00;0,05;9,95\n").andExpect(status().isCreated());
        // a mais recente ocupa a única posição; o filtro por venda acha a antiga assim mesmo
        String url = "/api/v1/lojas/{l}/conciliacao/transacoes?status=CONCILIADA&limite=1";
        mvc.perform(get(url, loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$[0].referenciaExterna").value("TX-NOVA"));
        mvc.perform(get(url + "&vendaId=" + venda, loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].referenciaExterna").value("TX-ANTIGA"));
        // venda de outra loja não aparece nem informando o id
        mvc.perform(get(url + "&vendaId=" + venda, loja2).header("Authorization", "Bearer " + gerenteOutraLoja))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
    }

    // ---------- apoio ----------

    JsonNode achar(JsonNode lista, String referencia) {
        for (JsonNode n : lista) {
            if (referencia.equals(n.get("referenciaExterna").asText())) {
                return n;
            }
        }
        throw new AssertionError("transação não encontrada: " + referencia);
    }

    String corpoImportacao(String adquirente, String nome, String csv) throws Exception {
        return json.writeValueAsString(java.util.Map.of("adquirente", adquirente, "nomeArquivo", nome, "csv", csv));
    }

    ResultActions importar(String token, String adquirente, String nome, String csv) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/conciliacao/arquivos", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpoImportacao(adquirente, nome, csv)));
    }

    ResultActions resolver(String token, String transacaoId, String acao, String motivo) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/conciliacao/transacoes/{t}/resolucao", loja1, transacaoId)
                .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(java.util.Map.of("acao", acao, "motivo", motivo))));
    }

    JsonNode vender(String chave, String qtd, String meio, String valor, String referencia) throws Exception {
        return corpo(vender(chave, qtd, meio, valor, referencia, status().isCreated()));
    }

    ResultActions vender(String chave, String qtd, String meio, String valor, String referencia,
                         org.springframework.test.web.servlet.ResultMatcher esperado) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"turnoId\":\"" + turno + "\",\"itens\":[{\"produtoId\":\"" + arroz
                + "\",\"quantidade\":" + qtd + "}],\"pagamentos\":[{\"meio\":\"" + meio + "\",\"valor\":" + valor
                + ",\"referenciaExterna\":\"" + referencia + "\"}]}";
        return mvc.perform(post("/api/v1/lojas/{l}/vendas", loja1).header("Authorization", "Bearer " + caixa)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(esperado);
    }

    String abrirTurno(String token, UUID loja, String terminal, String fundo) throws Exception {
        String corpo = "{\"chaveOperacao\":\"t-" + UUID.randomUUID() + "\",\"terminal\":\"" + terminal + "\",\"fundoInicial\":" + fundo + "}";
        return corpo(mvc.perform(post("/api/v1/lojas/{l}/caixa/turnos", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isCreated())).get("id").asText();
    }

    int contagem(String tabela) {
        return jdbc.queryForObject("select count(*) from " + tabela + " where loja_id = ?", Integer.class, loja1);
    }

    BigDecimal saldoEstoque(UUID produto) {
        return jdbc.queryForObject("select coalesce((select quantidade from estoque_saldo where produto_id = ?), 0)", BigDecimal.class, produto);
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
