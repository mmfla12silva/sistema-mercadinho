package br.com.mercadinho.api.cliente;

import br.com.mercadinho.api.financeiro.CalendarioExpediente;
import br.com.mercadinho.api.FusoDeTeste;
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

/** CLI-01: cadastro de clientes e venda a prazo no PDV. Dados sintéticos; PostgreSQL isolado com as migrações reais. */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class ClienteFiadoIntegracaoTest {

    static final String SENHA = "senha-de-teste-123";
    // CPFs sintéticos com dígitos verificadores válidos
    static final String CPF_A = "529.982.247-25";
    static final String CPF_B = "111.444.777-35";
    static final String CPF_C = "390.533.447-05";
    static final String CNPJ = "11.222.333/0001-81";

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
    String estoquista;
    String outraLoja;
    String turno;
    UUID arroz; // UN, R$ 10,00, saldo 100

    @BeforeEach
    void cenario() throws Exception {
        loja1 = novaLoja("Loja 1");
        loja2 = novaLoja("Loja 2");
        caixa = entrar(criarUsuario(loja1, PerfisPadrao.OPERADOR_CAIXA), loja1);
        gerente = entrar(criarUsuario(loja1, PerfisPadrao.GERENTE), loja1);
        estoquista = entrar(criarUsuario(loja1, PerfisPadrao.ESTOQUISTA), loja1);
        outraLoja = entrar(criarUsuario(loja2, PerfisPadrao.GERENTE), loja2);
        arroz = novoProduto(loja1, "10.00", "100");
        turno = abrirTurno(caixa, loja1, "PDV-1", "100.00");
    }

    // ---------- cadastro, duplicidade e privacidade ----------

    @Test
    void cadastraComDocumentoValidoIdentificaDuplicadoEIsolaPorLoja() throws Exception {
        JsonNode c = corpo(cadastrar(caixa, "Maria da Silva", CPF_A, "(11) 98888-7777", "maria@exemplo.test")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.ativo").value(true)));
        // o operador (sem gerenciar clientes) vê o documento mascarado e nenhum contato
        assertThat(c.get("documento").asText()).isEqualTo("***.***.***-25");
        assertThat(c.get("documentoMascarado").asBoolean()).isTrue();
        assertThat(c.get("telefone").isNull()).isTrue();
        assertThat(jdbc.queryForObject("select documento from cliente where id = ?::uuid", String.class, c.get("id").asText()))
                .isEqualTo("52998224725");

        // o mesmo documento, com ou sem pontuação, é duplicado e informa o cadastro existente
        cadastrar(caixa, "Outra Pessoa", "52998224725", null, null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CLIENTE_DUPLICADO"))
                .andExpect(jsonPath("$.mensagem").value(org.hamcrest.Matchers.containsString(c.get("id").asText())));
        // o mesmo nome (sem acento e caixa) com o mesmo telefone também
        cadastrar(caixa, "MARIA DA SILVA", CPF_B, "11988887777", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CLIENTE_DUPLICADO"));
        // nome igual com outro telefone é outra pessoa
        cadastrar(caixa, "Maria da Silva", CPF_B, "11977776666", null).andExpect(status().isCreated());
        assertThat(contagem("cliente")).isEqualTo(2);

        // outra loja pode cadastrar o mesmo documento: o cadastro é por loja
        cadastrarEm(loja2, outraLoja, "Maria da Silva", CPF_A, null, null).andExpect(status().isCreated());
        // e não enxerga o cliente da loja 1
        mvc.perform(get("/api/v1/lojas/{l}/clientes/{c}", loja2, c.get("id").asText()).header("Authorization", "Bearer " + outraLoja))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/lojas/{l}/clientes/{c}", loja1, c.get("id").asText()).header("Authorization", "Bearer " + outraLoja))
                .andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'CLIENTE_CADASTRADO'",
                Integer.class, loja1)).isEqualTo(2);
        // a auditoria não guarda o documento inteiro
        assertThat(jdbc.queryForObject("select count(*) from auditoria where detalhe like '%52998224725%'", Integer.class)).isZero();
    }

    @Test
    void buscaComDeslocamentoAlcancaTodosOsClientesDaLoja() throws Exception {
        novosClientes(loja1, 133);
        novosClientes(loja2, 3);

        List<String> nomes = new ArrayList<>();
        for (int deslocamento : new int[] {0, 100}) {
            corpo(mvc.perform(get("/api/v1/lojas/{l}/clientes?limite=100&deslocamento={d}", loja1, deslocamento)
                    .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()))
                    .forEach(c -> nomes.add(c.get("nome").asText()));
        }
        assertThat(nomes).hasSize(133).doesNotHaveDuplicates().isSorted().contains("Cliente 001", "Cliente 133");

        // o deslocamento vale junto com o filtro; negativo é tratado como zero
        mvc.perform(get("/api/v1/lojas/{l}/clientes?q=cliente 1&deslocamento=30", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$.length()").value(4)).andExpect(jsonPath("$[0].nome").value("Cliente 130"));
        mvc.perform(get("/api/v1/lojas/{l}/clientes?limite=1&deslocamento=-5", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(jsonPath("$[0].nome").value("Cliente 001"));
        // a permissão por loja continua valendo nas páginas seguintes
        mvc.perform(get("/api/v1/lojas/{l}/clientes?deslocamento=100", loja1).header("Authorization", "Bearer " + outraLoja))
                .andExpect(status().isForbidden());
    }

    @Test
    void validaDadosMinimosEPermissoes() throws Exception {
        cadastrar(caixa, "Jo", CPF_A, null, null).andExpect(status().isBadRequest());
        cadastrar(caixa, "João Sem Documento", "123.456.789-00", null, null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("DOCUMENTO_INVALIDO"));
        cadastrar(caixa, "João Repetido", "111.111.111-11", null, null).andExpect(status().isBadRequest());
        cadastrar(caixa, "Telefone Curto", CPF_A, "1234", null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("TELEFONE_INVALIDO"));
        cadastrar(caixa, "Email Ruim", CPF_A, null, "sem-arroba").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("EMAIL_INVALIDO"));
        cadastrar(caixa, "Empresa Teste Ltda", CNPJ, null, null).andExpect(status().isCreated());
        cadastrar(estoquista, "Sem Permissão", CPF_B, null, null).andExpect(status().isForbidden());
        assertThat(contagem("cliente")).isEqualTo(1);
    }

    @Test
    void gerenteVeDadosCompletosAlteraEAuditaEBuscaPorNomeDocumentoETelefone() throws Exception {
        JsonNode c = corpo(cadastrar(gerente, "José Álvaro Pereira", CPF_A, "11988887777", "jose@exemplo.test")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.documento").value("52998224725"))
                .andExpect(jsonPath("$.telefone").value("11988887777")));
        String id = c.get("id").asText();
        for (String q : List.of("alvaro", "ÁLVARO PER", "5299", "88887777")) {
            assertThat(corpo(buscar(gerente, q))).as(q).hasSize(1);
        }
        assertThat(corpo(buscar(gerente, "inexistente"))).isEmpty();
        // o operador consegue achar o cliente no PDV, mas só com o documento mascarado
        JsonNode achado = corpo(buscar(caixa, "alvaro"));
        assertThat(achado).hasSize(1);
        assertThat(achado.get(0).get("documento").asText()).startsWith("***");
        mvc.perform(get("/api/v1/lojas/{l}/clientes/documento/{d}", loja1, "529.982.247-25").header("Authorization", "Bearer " + caixa))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id));

        // o operador altera o contato, mas não o documento nem a situação
        alterar(caixa, id, "{\"telefone\":\"11955554444\"}").andExpect(status().isOk());
        alterar(caixa, id, "{\"documento\":\"" + CPF_B + "\"}").andExpect(status().isForbidden());
        alterar(caixa, id, "{\"ativo\":false}").andExpect(status().isForbidden());
        alterar(gerente, id, "{\"documento\":\"" + CPF_B + "\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.documento").value("11144477735"));
        // não é permitido trocar para o documento de outro cliente
        cadastrar(gerente, "Outro Cliente", CPF_C, null, null).andExpect(status().isCreated());
        alterar(gerente, id, "{\"documento\":\"" + CPF_C + "\"}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CLIENTE_DUPLICADO"));
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'CLIENTE_ALTERADO'",
                Integer.class, loja1)).isEqualTo(2);

        // inativo some da busca padrão e não pode ser identificado numa venda
        alterar(gerente, id, "{\"ativo\":false}").andExpect(status().isOk());
        assertThat(corpo(buscar(gerente, "alvaro"))).isEmpty();
        vender(caixa, "ina-1", id, null, "[" + pagamento("DINHEIRO", "10.00", null) + "]", 1)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("CLIENTE_INATIVO"));
    }

    @Test
    void cadastroSimultaneoDoMesmoDocumentoCriaUmSo() throws Exception {
        int n = 6;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch largada = new CountDownLatch(1);
        List<Future<Integer>> futuros = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String nome = "Cliente Simultaneo " + i;
            futuros.add(pool.submit(() -> {
                largada.await();
                return cadastrar(caixa, nome, CPF_A, null, null).andReturn().getResponse().getStatus();
            }));
        }
        largada.countDown();
        List<Integer> codigos = new ArrayList<>();
        for (Future<Integer> f : futuros) {
            codigos.add(f.get());
        }
        pool.shutdown();
        assertThat(codigos.stream().filter(c -> c == 201)).hasSize(1);
        assertThat(codigos.stream().filter(c -> c == 409)).hasSize(n - 1);
        assertThat(contagem("cliente")).isEqualTo(1);
    }

    // ---------- PDV: cadastro válido, fiado, bloqueio e liberação ----------

    @Test
    void fiadoExigeClienteComCadastroValido() throws Exception {
        // fiado sem cliente
        vender(caixa, "f-0", null, "{\"valor\":10.00}", "[]", 1).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("CLIENTE_OBRIGATORIO"));
        // cliente que não existe na loja (nem o de outra loja serve)
        vender(caixa, "f-1", UUID.randomUUID().toString(), "{\"valor\":10.00}", "[]", 1).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CLIENTE_INVALIDO"));
        String deOutraLoja = corpo(cadastrarEm(loja2, outraLoja, "Cliente da Outra Loja", CPF_B, null, null)).get("id").asText();
        vender(caixa, "f-2", deOutraLoja, "{\"valor\":10.00}", "[]", 1).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CLIENTE_INVALIDO"));
        // identificar o cliente também exige cadastro válido, mesmo sem fiado
        vender(caixa, "f-3", UUID.randomUUID().toString(), null, "[" + pagamento("DINHEIRO", "10.00", null) + "]", 1)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("CLIENTE_INVALIDO"));
        // a API também recusa o título de fiado avulso para cliente sem cadastro
        assertThat(contagem("venda")).isZero();
        assertThat(contagem("conta_receber")).isZero();
        assertThat(saldoEstoque()).isEqualByComparingTo("100");
    }

    @Test
    void vendaFiadaGeraTituloSemEntrarNoCaixaEBloqueiaAteAQuitacaoIntegral() throws Exception {
        String cliente = clienteDe(corpo(cadastrar(caixa, "Cliente do Fiado", CPF_A, null, null).andExpect(status().isCreated())));

        // 5 itens = 50,00: tudo a prazo, sem pagamento; prazo padrão de 15 dias
        JsonNode venda = corpo(vender(caixa, "fi-1", cliente, "{\"valor\":50.00}", "[]", 5).andExpect(status().isCreated())
                .andExpect(jsonPath("$.clienteId").value(cliente)).andExpect(jsonPath("$.fiado").value(50.00))
                .andExpect(jsonPath("$.total").value(50.00)).andExpect(jsonPath("$.troco").value(0)));
        assertThat(venda.get("pagamentos")).isEmpty();
        JsonNode titulo = tituloDoCliente(cliente, 0);
        assertThat(titulo.get("valor").decimalValue()).isEqualByComparingTo("50.00");
        assertThat(titulo.get("prazoDias").asInt()).isEqualTo(15);
        assertThat(LocalDate.parse(titulo.get("vencimento").asText())).isEqualTo(CalendarioExpediente.proximoComExpediente(FusoDeTeste.hoje().plusDays(15)));
        // fiado não é recebimento: o numerário do turno não muda e o estoque foi baixado
        assertThat(jdbc.queryForObject("select count(*) from caixa_movimento where tipo = 'VENDA' and loja_id = ?", Integer.class, loja1)).isZero();
        assertThat(saldoEstoque()).isEqualByComparingTo("95");

        // reenvio devolve a mesma venda, sem segundo título nem baixa de estoque
        vender(caixa, "fi-1", cliente, "{\"valor\":50.00}", "[]", 5).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(venda.get("id").asText()));
        assertThat(contagem("conta_receber")).isEqualTo(1);
        assertThat(saldoEstoque()).isEqualByComparingTo("95");

        // saldo em aberto bloqueia nova venda ao cliente identificado, em qualquer meio, inclusive à vista
        assertThat(fiadoDe(cliente).get("bloqueado").asBoolean()).isTrue();
        vender(caixa, "fi-2", cliente, null, "[" + pagamento("DINHEIRO", "10.00", null) + "]", 1).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CLIENTE_BLOQUEADO_FIADO"));
        vender(caixa, "fi-3", cliente, "{\"valor\":10.00}", "[]", 1).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CLIENTE_BLOQUEADO_FIADO"));
        assertThat(contagem("venda")).isEqualTo(1);
        // a venda avulsa (sem identificar) segue como antes; a regra de identificação obrigatória é decisão da loja
        vender(caixa, "avulsa-1", null, null, "[" + pagamento("DINHEIRO", "10.00", null) + "]", 1).andExpect(status().isCreated());

        // baixa parcial mantém o bloqueio
        String turno2 = abrirTurno(gerente, loja1, "PDV-2", "0.00");
        JsonNode conta = contaFiado(cliente);
        String parcela = conta.get("parcelas").get(0).get("id").asText();
        receber(gerente, conta, parcela, "rb-1", "20.00", "DINHEIRO", null, turno2).andExpect(status().isCreated());
        assertThat(fiadoDe(cliente).get("bloqueado").asBoolean()).isTrue();
        assertThat(fiadoDe(cliente).get("saldoEmAberto").decimalValue()).isEqualByComparingTo("30.00");
        vender(caixa, "fi-4", cliente, null, "[" + pagamento("PIX", "10.00", "TX-B1") + "]", 1).andExpect(status().isConflict());

        // quitação integral libera; a nova venda é feita a prazo de novo e bloqueia de novo
        JsonNode quita = corpo(receber(gerente, conta, parcela, "rb-2", "30.00", "PIX", "TX-Q1", null).andExpect(status().isCreated()));
        assertThat(fiadoDe(cliente).get("bloqueado").asBoolean()).isFalse();
        vender(caixa, "fi-5", cliente, null, "[" + pagamento("DINHEIRO", "10.00", null) + "]", 1).andExpect(status().isCreated())
                .andExpect(jsonPath("$.clienteId").value(cliente));

        // estorno da quitação reabre o saldo e restabelece o bloqueio
        estornar(gerente, conta, quita.get("baixa").get("id").asText(), "est-1", "Pix devolvido ao cliente").andExpect(status().isCreated());
        assertThat(fiadoDe(cliente).get("bloqueado").asBoolean()).isTrue();
        vender(caixa, "fi-6", cliente, null, "[" + pagamento("DINHEIRO", "10.00", null) + "]", 1).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CLIENTE_BLOQUEADO_FIADO"));
    }

    @Test
    void fiadoParcialComDinheiroPrazoDeTrintaDiasEHistoricoAutorizado() throws Exception {
        String cliente = clienteDe(corpo(cadastrar(gerente, "Cliente Misto", CPF_B, "11999990000", null).andExpect(status().isCreated())));
        // 10 itens = 100,00: 60,00 a prazo (30 dias) e 40,00 em dinheiro com troco de 10,00
        vender(caixa, "mx-1", cliente, "{\"valor\":60.00,\"prazoDias\":30}", "[" + pagamento("DINHEIRO", "50.00", null) + "]", 10)
                .andExpect(status().isCreated()).andExpect(jsonPath("$.troco").value(10.00))
                .andExpect(jsonPath("$.fiado").value(60.00)).andExpect(jsonPath("$.totalPago").value(110.00));
        JsonNode titulo = tituloDoCliente(cliente, 0);
        assertThat(titulo.get("prazoDias").asInt()).isEqualTo(30);
        assertThat(LocalDate.parse(titulo.get("vencimento").asText())).isEqualTo(CalendarioExpediente.proximoComExpediente(FusoDeTeste.hoje().plusDays(30)));
        // só o dinheiro líquido (40,00) entrou no numerário do turno
        assertThat(jdbc.queryForObject("select valor from caixa_movimento where tipo = 'VENDA' and turno_id = ?::uuid", BigDecimal.class, turno))
                .isEqualByComparingTo("40.00");

        // histórico: gerente vê vendas e títulos; operador não; a consulta é auditada
        JsonNode h = corpo(mvc.perform(get("/api/v1/lojas/{l}/clientes/{c}/historico", loja1, cliente).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk()));
        assertThat(h.get("vendas")).hasSize(1);
        assertThat(h.get("vendas").get(0).get("fiado").decimalValue()).isEqualByComparingTo("60.00");
        assertThat(h.get("titulos")).hasSize(1);
        assertThat(h.get("fiado").get("saldoEmAberto").decimalValue()).isEqualByComparingTo("60.00");
        mvc.perform(get("/api/v1/lojas/{l}/clientes/{c}/historico", loja1, cliente).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("select count(*) from auditoria where acao = 'CLIENTE_HISTORICO_CONSULTADO' and loja_id = ?",
                Integer.class, loja1)).isEqualTo(2); // a leitura do título acima e a deste teste
        // inativar com fiado em aberto é recusado
        alterar(gerente, cliente, "{\"ativo\":false}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CLIENTE_COM_FIADO_ABERTO"));
    }

    @Test
    void validaValoresDoFiadoEDaCobertura() throws Exception {
        String cliente = clienteDe(corpo(cadastrar(caixa, "Cliente Valores", CPF_A, null, null).andExpect(status().isCreated())));
        vender(caixa, "va-1", cliente, "{\"valor\":10.00,\"prazoDias\":20}", "[]", 1).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("PRAZO_FIADO_INVALIDO"));
        vender(caixa, "va-2", cliente, "{\"valor\":0}", "[]", 1).andExpect(status().isBadRequest());
        // fiado + pagamentos acima do total
        vender(caixa, "va-3", cliente, "{\"valor\":10.00}", "[" + pagamento("PIX", "5.00", "TX-V1") + "]", 1)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("PAGAMENTO_EXCEDE_TOTAL"));
        // fiado menor que o total sem o resto pago
        vender(caixa, "va-4", cliente, "{\"valor\":4.00}", "[]", 1).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("PAGAMENTO_INSUFICIENTE"));
        // sem fiado nem pagamentos
        vender(caixa, "va-5", cliente, null, "[]", 1).andExpect(status().isBadRequest());
        assertThat(contagem("venda")).isZero();
        assertThat(contagem("conta_receber")).isZero();
    }

    @Test
    void vendasFiadasSimultaneasDoMesmoClienteAutorizamUmaSo() throws Exception {
        String cliente = clienteDe(corpo(cadastrar(caixa, "Cliente Concorrente", CPF_A, null, null).andExpect(status().isCreated())));
        int n = 5;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch largada = new CountDownLatch(1);
        List<Future<Integer>> futuros = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String chave = "conc-" + i;
            futuros.add(pool.submit(() -> {
                largada.await();
                return vender(caixa, chave, cliente, "{\"valor\":10.00}", "[]", 1).andReturn().getResponse().getStatus();
            }));
        }
        largada.countDown();
        List<Integer> codigos = new ArrayList<>();
        for (Future<Integer> f : futuros) {
            codigos.add(f.get());
        }
        pool.shutdown();
        assertThat(codigos.stream().filter(c -> c == 201)).hasSize(1);
        assertThat(codigos.stream().filter(c -> c == 409)).hasSize(n - 1);
        assertThat(contagem("venda")).isEqualTo(1);
        assertThat(contagem("conta_receber")).isEqualTo(1);
        assertThat(saldoEstoque()).isEqualByComparingTo("99");
    }

    @Test
    void contingenciaNaoAceitaClienteNemVendaAPrazo() throws Exception {
        String cliente = clienteDe(corpo(cadastrar(caixa, "Cliente Offline", CPF_A, null, null).andExpect(status().isCreated())));
        // sem rede o saldo não pode ser verificado: a venda de contingência não identifica cliente nem vende a prazo
        String corpo = "{\"chaveOperacao\":\"ct-1\",\"turnoId\":\"" + turno + "\",\"itens\":[" + item(1) + "],\"pagamentos\":["
                + pagamento("DINHEIRO", "10.00", null) + "],\"clienteId\":\"" + cliente + "\",\"contingencia\":{\"realizadaEm\":\""
                + java.time.OffsetDateTime.now() + "\"}}";
        mvc.perform(post("/api/v1/lojas/{l}/vendas", loja1).header("Authorization", "Bearer " + caixa)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CONTINGENCIA_CLIENTE_NAO_PERMITIDO"));
        assertThat(contagem("venda")).isZero();
    }

    // ---------- calendário de expediente e identificação por valor (CFG-01) ----------

    private ResultActions calendario(String token, String corpo) throws Exception {
        return mvc.perform(put("/api/v1/lojas/{l}/configuracao/calendario-expediente", loja1)
                .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    @Test
    void calendarioDaLojaDeslocaOVencimentoSoDosTitulosNovos() throws Exception {
        String primeiro = clienteDe(corpo(cadastrar(caixa, "Cliente Calendario 1", CPF_A, null, null).andExpect(status().isCreated())));
        String segundo = clienteDe(corpo(cadastrar(caixa, "Cliente Calendario 2", CPF_B, null, null).andExpect(status().isCreated())));
        LocalDate alvo = FusoDeTeste.hoje().plusDays(15);

        vender(caixa, "cal-1", primeiro, "{\"valor\":10.00}", "[]", 1).andExpect(status().isCreated());
        LocalDate antes = LocalDate.parse(tituloDoCliente(primeiro, 0).get("vencimento").asText());
        assertThat(antes).isEqualTo(CalendarioExpediente.proximoComExpediente(alvo));

        // só gerente configura; o caixa não
        calendario(caixa, "{\"datas\":[],\"diasSemana\":[]}").andExpect(status().isForbidden());
        // feriado municipal no próprio vencimento e a loja fecha no dia da semana seguinte a ele
        int diaSeguinte = antes.plusDays(1).getDayOfWeek().getValue();
        String corpo = "{\"datas\":[{\"data\":\"" + antes + "\",\"descricao\":\"Feriado municipal\"}],\"diasSemana\":["
                + (diaSeguinte == 7 ? "" : diaSeguinte) + "]}";
        calendario(gerente, corpo).andExpect(status().isOk()).andExpect(jsonPath("$.datas[0].data").value(antes.toString()));
        assertThat(auditorias("LOJA_CALENDARIO_EXPEDIENTE")).isEqualTo(1);

        vender(caixa, "cal-2", segundo, "{\"valor\":10.00}", "[]", 1).andExpect(status().isCreated());
        LocalDate depois = LocalDate.parse(tituloDoCliente(segundo, 0).get("vencimento").asText());
        assertThat(depois).isAfter(antes);
        assertThat(depois.getDayOfWeek().getValue()).isNotEqualTo(7).isNotEqualTo(diaSeguinte);
        // o título já emitido mantém o vencimento gravado
        assertThat(LocalDate.parse(tituloDoCliente(primeiro, 0).get("vencimento").asText())).isEqualTo(antes);
    }

    @Test
    void calendarioRecusaDadosInvalidosEMantemUmDiaAberto() throws Exception {
        calendario(gerente, "{\"datas\":[],\"diasSemana\":[1,2,3,4,5,6]}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("CALENDARIO_INVALIDO"));
        calendario(gerente, "{\"datas\":[],\"diasSemana\":[7]}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("CALENDARIO_INVALIDO"));
        calendario(gerente, "{\"datas\":[{\"data\":\"2026-12-18\",\"descricao\":\"A\"},{\"data\":\"2026-12-18\",\"descricao\":\"B\"}],\"diasSemana\":[]}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("CALENDARIO_INVALIDO"));
        calendario(gerente, "{\"datas\":[{\"data\":\"2026-12-18\",\"descricao\":\"\"}],\"diasSemana\":[]}").andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/lojas/{l}/configuracao/calendario-expediente", loja1).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isOk()).andExpect(jsonPath("$.datas").isEmpty()).andExpect(jsonPath("$.diasSemana").isEmpty());
        // a loja é a da sessão: o gerente de outra loja não altera esta
        mvc.perform(put("/api/v1/lojas/{l}/configuracao/calendario-expediente", loja1).header("Authorization", "Bearer " + outraLoja)
                .contentType(MediaType.APPLICATION_JSON).content("{\"datas\":[],\"diasSemana\":[1]}")).andExpect(status().is4xxClientError());
    }

    private ResultActions identificacao(String token, String valor) throws Exception {
        return mvc.perform(put("/api/v1/lojas/{l}/configuracao/politica-identificacao", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"valorMinimo\":" + valor + "}"));
    }

    @Test
    void identificacaoObrigatoriaPorValorValeParaVendasFuturasEAuditaAMudanca() throws Exception {
        String cliente = clienteDe(corpo(cadastrar(caixa, "Cliente Identificado", CPF_A, null, null).andExpect(status().isCreated())));
        String dinheiro = "[" + pagamento("DINHEIRO", "50.00", null) + "]";
        identificacao(caixa, "50.00").andExpect(status().isForbidden());
        identificacao(gerente, "0").andExpect(status().isBadRequest());
        identificacao(gerente, "50.00").andExpect(status().isOk()).andExpect(jsonPath("$.valorMinimo").value(50.00));
        assertThat(auditorias("LOJA_POLITICA_IDENTIFICACAO")).isEqualTo(1);

        // abaixo do valor a venda avulsa segue; no valor ou acima exige cliente identificado
        vender(caixa, "id-1", null, null, "[" + pagamento("DINHEIRO", "10.00", null) + "]", 1).andExpect(status().isCreated());
        vender(caixa, "id-2", null, null, dinheiro, 5).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("CLIENTE_OBRIGATORIO_POR_VALOR"))
                .andExpect(jsonPath("$.mensagem").value("Vendas a partir de R$ 50,00 exigem cliente identificado."));
        vender(caixa, "id-3", cliente, null, dinheiro, 5).andExpect(status().isCreated()).andExpect(jsonPath("$.clienteId").value(cliente));
        mvc.perform(get("/api/v1/lojas/{l}/configuracao/politica-identificacao", loja1).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isOk()).andExpect(jsonPath("$.valorMinimo").value(50.00));

        // nulo volta ao padrão: identificação opcional
        identificacao(gerente, "null").andExpect(status().isOk()).andExpect(jsonPath("$.valorMinimo").doesNotExist());
        vender(caixa, "id-5", null, null, dinheiro, 5).andExpect(status().isCreated());
        assertThat(auditorias("LOJA_POLITICA_IDENTIFICACAO")).isEqualTo(2);
    }

    // ---------- devolução e cancelamento de venda com fiado (PDV-03) ----------

    @Test
    void devolverOitoDeCemFiadoComQuarentaPagosAbateSessentaERestituiOExcedenteConformeAPolitica() throws Exception {
        String cliente = clienteDe(corpo(cadastrar(caixa, "Cliente Devolve", CPF_A, null, null).andExpect(status().isCreated())));
        JsonNode venda = corpo(vender(caixa, "dv-100", cliente, "{\"valor\":100.00}", "[]", 10).andExpect(status().isCreated()));
        String vendaId = venda.get("id").asText();
        String item = venda.get("itens").get(0).get("id").asText();
        String turno2 = abrirTurno(gerente, loja1, "PDV-2", "0.00");
        JsonNode conta = contaFiado(cliente);
        String parcela = conta.get("parcelas").get(0).get("id").asText();
        receber(gerente, conta, parcela, "rb-dv", "40.00", "DINHEIRO", null, turno2).andExpect(status().isCreated());
        assertThat(fiadoDe(cliente).get("saldoEmAberto").decimalValue()).isEqualByComparingTo("60.00");
        assertThat(saldoEstoque()).isEqualByComparingTo("90");

        // sem política gravada vale o padrão aprovado pela loja: restituir o excedente
        mvc.perform(get("/api/v1/lojas/{l}/vendas/{v}/elegibilidade-devolucao", loja1, vendaId).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk()).andExpect(jsonPath("$.saldoFiadoEmAberto").value(60.00))
                .andExpect(jsonPath("$.politicaExcedenteFiado").value("RESTITUIR"))
                .andExpect(jsonPath("$.meios[0].meio").value("DINHEIRO")).andExpect(jsonPath("$.meios[0].elegivel").value(40.00));
        mvc.perform(get("/api/v1/lojas/{l}/configuracao/politica-devolucao-fiado", loja1).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk()).andExpect(jsonPath("$.excedente").value("RESTITUIR"));

        // só quem tem LOJA_CONFIGURAR define a política; valor desconhecido é recusado
        mvc.perform(put("/api/v1/lojas/{l}/configuracao/politica-devolucao-fiado", loja1).header("Authorization", "Bearer " + caixa)
                .contentType(MediaType.APPLICATION_JSON).content("{\"excedente\":\"RESTITUIR\"}")).andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/lojas/{l}/configuracao/politica-devolucao-fiado", loja1).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"excedente\":\"CREDITO\"}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("POLITICA_EXCEDENTE_INVALIDA"));
        mvc.perform(put("/api/v1/lojas/{l}/configuracao/politica-devolucao-fiado", loja1).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"excedente\":\"RESTITUIR\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.excedente").value("RESTITUIR"));
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'LOJA_POLITICA_DEVOLUCAO_FIADO'",
                Integer.class, loja1)).isZero(); // gravar o próprio padrão não é mudança

        // as restituições somam o excedente (20,00), não o devolvido (80,00)
        devolver(gerente, vendaId, "dev-1", turno2, "Cliente devolveu", itemDev(item, "8", "REVENDA"), "[" + pagamento("DINHEIRO", "80.00", null) + "]")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("RESTITUICAO_DIVERGENTE"));
        assertThat(contagem("venda_devolucao")).isZero();
        // nem acima do que o cliente de fato pagou (40,00 em dinheiro)
        devolver(gerente, vendaId, "dev-1", turno2, "Cliente devolveu", itemDev(item, "8", "REVENDA"), "[" + pagamento("PIX", "20.00", "TX-X") + "]")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("RESTITUICAO_ACIMA_DO_PAGO"));

        ResultActions ok = devolver(gerente, vendaId, "dev-1", turno2, "Cliente devolveu", itemDev(item, "8", "REVENDA"),
                "[" + pagamento("DINHEIRO", "20.00", null) + "]");
        JsonNode dev = corpo(ok.andExpect(status().isCreated()).andExpect(jsonPath("$.valorTotal").value(80.00))
                .andExpect(jsonPath("$.valorAbatido").value(60.00)).andExpect(jsonPath("$.abatimentos.length()").value(1))
                .andExpect(jsonPath("$.restituicoes[0].valor").value(20.00)).andExpect(jsonPath("$.itens[0].destino").value("REVENDA")));
        assertThat(dev.get("abatimentos").get(0).get("parcelaId").asText()).isEqualTo(parcela);

        // saldo zerado, título quitado e cliente liberado; o título original não mudou
        JsonNode situacao = fiadoDe(cliente);
        assertThat(situacao.get("saldoEmAberto").decimalValue()).isEqualByComparingTo("0");
        assertThat(situacao.get("bloqueado").asBoolean()).isFalse();
        JsonNode depois = contaFiado(cliente);
        assertThat(depois.get("situacao").asText()).isEqualTo("QUITADA");
        assertThat(depois.get("valorBruto").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(depois.get("valorRecebido").decimalValue()).isEqualByComparingTo("40.00");
        assertThat(depois.get("valorAbatido").decimalValue()).isEqualByComparingTo("60.00");
        assertThat(depois.get("saldo").decimalValue()).isEqualByComparingTo("0");
        // destino físico, caixa (40 recebidos - 20 restituídos) e estoque (8 voltam ao saldo)
        assertThat(saldoEstoque()).isEqualByComparingTo("98");
        assertThat(saldoCaixa(turno2)).isEqualByComparingTo("20.00");
        assertThat(jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = 'CONTA_RECEBER_ABATIDA'", Integer.class, loja1))
                .isEqualTo(1);

        // repetir a devolução (mesma chave) não duplica estoque, caixa, abatimento nem restituição
        devolver(gerente, vendaId, "dev-1", turno2, "Cliente devolveu", itemDev(item, "8", "REVENDA"), "[" + pagamento("DINHEIRO", "20.00", null) + "]")
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(dev.get("id").asText()))
                .andExpect(jsonPath("$.valorAbatido").value(60.00));
        assertThat(contagem("venda_devolucao")).isEqualTo(1);
        assertThat(contagem("venda_devolucao_abatimento")).isEqualTo(1);
        assertThat(saldoEstoque()).isEqualByComparingTo("98");
        assertThat(saldoCaixa(turno2)).isEqualByComparingTo("20.00");

        // o saldo já está zerado: o resto devolvido é todo restituído (até os 40,00 que o cliente pagou, 20,00 já devolvidos)
        devolver(gerente, vendaId, "dev-2", turno2, "Resto", itemDev(item, "2", "DESCARTE"), "[" + pagamento("DINHEIRO", "20.00", null) + "]")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.valorAbatido").value(0));
        assertThat(saldoCaixa(turno2)).isEqualByComparingTo("0.00");
        assertThat(saldoEstoque()).isEqualByComparingTo("98");
        assertThat(contagem("venda_devolucao_abatimento")).isEqualTo(1);
        devolver(gerente, vendaId, "dev-3", turno2, "Além do vendido", itemDev(item, "1", "REVENDA"), "[" + pagamento("DINHEIRO", "10.00", null) + "]")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("DEVOLUCAO_ACIMA_DO_ELEGIVEL"));

        // o cliente liberado compra de novo
        vender(caixa, "dv-nova", cliente, null, "[" + pagamento("DINHEIRO", "10.00", null) + "]", 1).andExpect(status().isCreated());

        // o relatório de vendas fecha: devolvido = restituído + abatido do fiado
        java.time.LocalDate hoje = FusoDeTeste.hoje();
        mvc.perform(get("/api/v1/lojas/{l}/relatorios/vendas", loja1).param("de", hoje.toString()).param("ate", hoje.toString())
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk())
                .andExpect(jsonPath("$.conferencia.diferencaRestituicoes").value(0));
    }

    @Test
    void devolucaoDentroDoSaldoSoAbateMantemOBloqueioEOCancelamentoDeVendaFiadaSemPagamentoAbateTudo() throws Exception {
        String cliente = clienteDe(corpo(cadastrar(caixa, "Cliente Parcial", CPF_A, null, null).andExpect(status().isCreated())));
        JsonNode venda = corpo(vender(caixa, "dp-50", cliente, "{\"valor\":50.00}", "[]", 5).andExpect(status().isCreated()));
        String vendaId = venda.get("id").asText();
        String item = venda.get("itens").get(0).get("id").asText();
        String turno2 = abrirTurno(gerente, loja1, "PDV-2", "0.00");

        // 30,00 de 50,00 em aberto: tudo vira abatimento, sem política e sem restituir nada
        devolver(gerente, vendaId, "dp-1", turno2, "Itens errados", itemDev(item, "3", "REVENDA"), "[]")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.valorTotal").value(30.00))
                .andExpect(jsonPath("$.valorAbatido").value(30.00)).andExpect(jsonPath("$.restituicoes.length()").value(0));
        assertThat(fiadoDe(cliente).get("saldoEmAberto").decimalValue()).isEqualByComparingTo("20.00");
        assertThat(fiadoDe(cliente).get("bloqueado").asBoolean()).isTrue(); // abatimento parcial mantém o bloqueio
        assertThat(saldoCaixa(turno2)).isEqualByComparingTo("0.00");
        // restituir o que o cliente não pagou é recusado
        devolver(gerente, vendaId, "dp-2", turno2, "Mais um", itemDev(item, "1", "REVENDA"), "[" + pagamento("DINHEIRO", "10.00", null) + "]")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.codigo").value("RESTITUICAO_DIVERGENTE"));
        // cancelar vale só para venda sem devolução
        mvc.perform(post("/api/v1/lojas/{l}/vendas/{v}/cancelamento", loja1, vendaId).header("Authorization", "Bearer " + gerente)
                .contentType(MediaType.APPLICATION_JSON).content("{\"chaveOperacao\":\"cn-0\",\"turnoId\":\"" + turno2
                        + "\",\"motivo\":\"Cliente desistiu\",\"restituicoes\":[]}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("VENDA_JA_TEM_DEVOLUCAO"));

        // quitar o que resta (20,00) libera o cliente
        JsonNode conta = contaFiado(cliente);
        receber(gerente, conta, conta.get("parcelas").get(0).get("id").asText(), "rb-dp", "20.00", "PIX", "TX-DP", null)
                .andExpect(status().isCreated());
        assertThat(fiadoDe(cliente).get("bloqueado").asBoolean()).isFalse();
        // e não se recebe mais que o saldo: 50,00 menos 30,00 abatidos menos 20,00 recebidos
        receber(gerente, conta, conta.get("parcelas").get(0).get("id").asText(), "rb-dp2", "0.01", "PIX", "TX-DP2", null)
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.codigo").value("VALOR_ACIMA_DO_SALDO"));

        // cancelamento de venda a prazo sem nenhum pagamento: abate o título inteiro, sem política nem restituição
        JsonNode outra = corpo(vender(caixa, "dp-10", cliente, "{\"valor\":10.00}", "[]", 1).andExpect(status().isCreated()));
        mvc.perform(post("/api/v1/lojas/{l}/vendas/{v}/cancelamento", loja1, outra.get("id").asText())
                .header("Authorization", "Bearer " + gerente).contentType(MediaType.APPLICATION_JSON)
                .content("{\"chaveOperacao\":\"cn-1\",\"turnoId\":\"" + turno2 + "\",\"motivo\":\"Cliente desistiu\","
                        + "\"destino\":\"REVENDA\",\"restituicoes\":[]}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.tipo").value("CANCELAMENTO"))
                .andExpect(jsonPath("$.valorAbatido").value(10.00));
        assertThat(fiadoDe(cliente).get("saldoEmAberto").decimalValue()).isEqualByComparingTo("0");
        assertThat(fiadoDe(cliente).get("bloqueado").asBoolean()).isFalse();
        assertThat(saldoEstoque()).isEqualByComparingTo("98");
    }

    // ---------- apoio ----------

    String clienteDe(JsonNode c) {
        return c.get("id").asText();
    }

    ResultActions cadastrar(String token, String nome, String documento, String telefone, String email) throws Exception {
        return cadastrarEm(loja1, token, nome, documento, telefone, email);
    }

    ResultActions cadastrarEm(UUID loja, String token, String nome, String documento, String telefone, String email) throws Exception {
        String corpo = "{\"nome\":\"" + nome + "\",\"documento\":\"" + documento + "\""
                + (telefone == null ? "" : ",\"telefone\":\"" + telefone + "\"")
                + (email == null ? "" : ",\"email\":\"" + email + "\"") + "}";
        return mvc.perform(post("/api/v1/lojas/{l}/clientes", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    ResultActions alterar(String token, String id, String corpo) throws Exception {
        return mvc.perform(put("/api/v1/lojas/{l}/clientes/{c}", loja1, id).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    ResultActions buscar(String token, String q) throws Exception {
        return mvc.perform(get("/api/v1/lojas/{l}/clientes", loja1).param("q", q).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
    }

    JsonNode corpo(ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString());
    }

    String item(int quantidade) {
        return "{\"produtoId\":\"" + arroz + "\",\"quantidade\":" + quantidade + "}";
    }

    String pagamento(String meio, String valor, String referencia) {
        return "{\"meio\":\"" + meio + "\",\"valor\":" + valor
                + (referencia == null ? "" : ",\"referenciaExterna\":\"" + referencia + "\"") + "}";
    }

    /** Vende `quantidade` de arroz (10,00 cada); `clienteId` e `fiado` (JSON) são opcionais. */
    int auditorias(String acao) {
        return jdbc.queryForObject("select count(*) from auditoria where loja_id = ? and acao = ?", Integer.class, loja1, acao);
    }

    ResultActions vender(String token, String chave, String clienteId, String fiado, String pagamentos, int quantidade) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"turnoId\":\"" + turno + "\",\"itens\":[" + item(quantidade) + "]"
                + ",\"pagamentos\":" + pagamentos + (clienteId == null ? "" : ",\"clienteId\":\"" + clienteId + "\"")
                + (fiado == null ? "" : ",\"fiado\":" + fiado) + "}";
        return mvc.perform(post("/api/v1/lojas/{l}/vendas", loja1).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    JsonNode fiadoDe(String cliente) throws Exception {
        return corpo(mvc.perform(get("/api/v1/lojas/{l}/clientes/{c}/fiado", loja1, cliente).header("Authorization", "Bearer " + caixa))
                .andExpect(status().isOk()));
    }

    JsonNode tituloDoCliente(String cliente, int indice) throws Exception {
        return corpo(mvc.perform(get("/api/v1/lojas/{l}/clientes/{c}/historico", loja1, cliente).header("Authorization", "Bearer " + gerente))
                .andExpect(status().isOk())).get("titulos").get(indice);
    }

    JsonNode contaFiado(String cliente) throws Exception {
        String id = tituloDoCliente(cliente, 0).get("id").asText();
        return corpo(mvc.perform(get("/api/v1/lojas/{l}/financeiro/contas-receber/{c}", loja1, id)
                .header("Authorization", "Bearer " + gerente)).andExpect(status().isOk()));
    }

    ResultActions receber(String token, JsonNode conta, String parcelaId, String chave, String valor, String meio,
                          String referencia, String turnoId) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"valor\":" + valor + ",\"meio\":\"" + meio + "\""
                + (referencia == null ? "" : ",\"referenciaExterna\":\"" + referencia + "\"")
                + (turnoId == null ? "" : ",\"turnoId\":\"" + turnoId + "\"") + "}";
        return mvc.perform(post("/api/v1/lojas/{l}/financeiro/contas-receber/{c}/parcelas/{p}/baixas", loja1, conta.get("id").asText(), parcelaId)
                .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    ResultActions estornar(String token, JsonNode conta, String baixaId, String chave, String motivo) throws Exception {
        return mvc.perform(post("/api/v1/lojas/{l}/financeiro/contas-receber/{c}/baixas/{b}/estornos", loja1, conta.get("id").asText(), baixaId)
                .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"chaveOperacao\":\"" + chave + "\",\"motivo\":\"" + motivo + "\"}"));
    }

    String abrirTurno(String token, UUID loja, String terminal, String fundo) throws Exception {
        String corpo = "{\"chaveOperacao\":\"t-" + UUID.randomUUID() + "\",\"terminal\":\"" + terminal + "\",\"fundoInicial\":" + fundo + "}";
        return corpo(mvc.perform(post("/api/v1/lojas/{l}/caixa/turnos", loja).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo)).andExpect(status().isCreated())).get("id").asText();
    }

    String itemDev(String vendaItemId, String qtd, String destino) {
        return "[{\"vendaItemId\":\"" + vendaItemId + "\",\"quantidade\":" + qtd + ",\"destino\":\"" + destino + "\"}]";
    }

    ResultActions devolver(String token, String vendaId, String chave, String turnoId, String motivo, String itens,
                           String restituicoes) throws Exception {
        String corpo = "{\"chaveOperacao\":\"" + chave + "\",\"turnoId\":\"" + turnoId + "\",\"motivo\":\"" + motivo
                + "\",\"itens\":" + itens + ",\"restituicoes\":" + restituicoes + "}";
        return mvc.perform(post("/api/v1/lojas/{l}/vendas/{v}/devolucoes", loja1, vendaId).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(corpo));
    }

    BigDecimal saldoCaixa(String turnoId) {
        return jdbc.queryForObject("""
                select coalesce(sum(case when tipo in ('SANGRIA', 'DEVOLUCAO', 'ESTORNO_RECEB') then -valor else valor end), 0)
                from caixa_movimento where turno_id = ?::uuid and status = 'CONFIRMADO'
                """, BigDecimal.class, turnoId);
    }

    int contagem(String tabela) {
        return jdbc.queryForObject("select count(*) from " + tabela + " where loja_id = ?", Integer.class, loja1);
    }

    BigDecimal saldoEstoque() {
        return jdbc.queryForObject("select coalesce((select quantidade from estoque_saldo where produto_id = ?), 0)", BigDecimal.class, arroz);
    }

    void novosClientes(UUID loja, int quantidade) {
        UUID usuario = jdbc.queryForObject("select usuario_id from vinculo_loja where loja_id = ? limit 1", UUID.class, loja);
        for (int i = 1; i <= quantidade; i++) {
            String nome = "Cliente %03d".formatted(i);
            jdbc.update("insert into cliente (id, loja_id, nome, nome_normalizado, documento, criado_por) values (?,?,?,?,?,?)",
                    UUID.randomUUID(), loja, nome, nome.toLowerCase(), "%011d".formatted(i), usuario);
        }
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
