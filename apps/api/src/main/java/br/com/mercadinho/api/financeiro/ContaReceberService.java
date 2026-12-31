package br.com.mercadinho.api.financeiro;

import br.com.mercadinho.api.configuracao.FusoDaLoja;
import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.caixa.CaixaService;
import br.com.mercadinho.api.comum.NegocioException;
import br.com.mercadinho.api.configuracao.ConfiguracaoService;
import br.com.mercadinho.api.estoque.EstoqueService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Contas a receber e agenda de liquidação (FIN-03). O título nasce de um pagamento de cartão ou Pix da venda (uma
 * agenda única por pagamento, com bruto, taxa e líquido por parcela) ou do fiado (um título por venda, ligado ao
 * cliente, com vencimento de 15 ou 30 dias). O saldo é medido no líquido. Recebimentos são baixas parciais ou totais;
 * o estorno é um novo lançamento ligado à baixa original e devolve o valor ao saldo. Baixas nunca são alteradas e
 * toda alteração ocorre sob o bloqueio da linha do título, o que serializa baixas, estornos e reenvios simultâneos.
 *
 * <p><b>Caixa.</b> Só o dinheiro mexe no numerário, e entra no turno em que é recebido (o do operador da sessão),
 * como movimento {@code RECEBIMENTO}, que não é venda nem gera baixa de estoque. Pix e cartão ficam no meio
 * correto, identificados pela referência externa. A liquidação de um título de cartão ou Pix não toca o numerário
 * nem os totais de cartão e Pix do turno, que continuam a conferência da venda original: a venda e a liquidação
 * nunca são somadas como duas entradas.
 *
 * <p><b>Fiado.</b> Saldo em aberto bloqueia um novo título de fiado do mesmo cliente; baixa parcial mantém o
 * bloqueio, a quitação libera e o estorno que reabre o saldo o restabelece. A elegibilidade é validada aqui, sob um
 * bloqueio por cliente que também protege os estornos, para que compra e estorno simultâneos não passem pelo bloqueio.
 */
@Service
public class ContaReceberService {

    public static final String CARTAO = "CARTAO";
    public static final String PIX = "PIX";
    public static final String FIADO = "FIADO";
    public static final String ABERTA = "ABERTA";
    public static final String PARCIAL = "PARCIAL";
    public static final String QUITADA = "QUITADA";
    public static final String RECEBIMENTO = "RECEBIMENTO";
    public static final String ESTORNO = "ESTORNO";

    public static final int MAX_PARCELAS_CREDITO = 24;
    public static final int MAX_DIAS_PROJECAO = 366;
    public static final Set<String> ORIGENS = Set.of(CARTAO, PIX, FIADO);
    public static final Set<String> MEIOS = Set.of("DINHEIRO", "PIX", "TRANSFERENCIA", "CARTAO_DEBITO", "CARTAO_CREDITO", "OUTRO");
    private static final Set<String> MEIOS_COM_REFERENCIA = Set.of("PIX", "CARTAO_DEBITO", "CARTAO_CREDITO");
    private static final BigDecimal MAX_VALOR = new BigDecimal("99999999999.99");
    private static final int LIMITE_PADRAO = 50;
    private static final int LIMITE_MAXIMO = 200;

    public record ParcelaEntrada(LocalDate vencimento, BigDecimal valorBruto, BigDecimal taxa) {
    }

    public record Parcela(UUID id, int numero, LocalDate vencimento, BigDecimal valorBruto, BigDecimal taxa,
                          BigDecimal valor, BigDecimal valorRecebido, BigDecimal valorAbatido, BigDecimal saldo,
                          String situacao, boolean emAtraso, int diasAtraso) {
    }

    public record Baixa(UUID id, UUID parcelaId, String tipo, BigDecimal valor, LocalDate dataEfetiva, String meio,
                        int numeroComprovante, String referenciaExterna, UUID turnoId, UUID caixaMovimentoId,
                        UUID conciliacaoTransacaoId, String observacao, UUID baixaOrigemId, UUID operadorId,
                        OffsetDateTime criadoEm) {
    }

    public record Divergencia(UUID id, UUID parcelaId, BigDecimal valorEsperado, BigDecimal valorRecebido,
                              BigDecimal diferenca, String motivo, UUID conciliacaoTransacaoId, String situacao,
                              String resolucao, UUID resolvidaPor, OffsetDateTime resolvidaEm, UUID registradaPor,
                              OffsetDateTime criadoEm) {
    }

    public record Conta(UUID id, int numero, String origem, UUID vendaId, long vendaNumero, UUID vendaPagamentoId,
                        UUID clienteId, String intermediario, Integer prazoDias, String descricao,
                        BigDecimal valorBruto, BigDecimal taxaTotal, BigDecimal valorLiquido, BigDecimal valorRecebido,
                        BigDecimal valorAbatido, BigDecimal saldo, String situacao, UUID criadoPor, OffsetDateTime criadoEm,
                        List<Parcela> parcelas, List<Baixa> baixas, List<Divergencia> divergencias) {
    }

    public record ContaResumo(UUID id, int numero, String origem, UUID vendaId, UUID clienteId, String intermediario,
                              String descricao, BigDecimal valorBruto, BigDecimal taxaTotal, BigDecimal valorLiquido,
                              BigDecimal valorRecebido, BigDecimal saldo, String situacao, LocalDate proximoVencimento,
                              int parcelasEmAtraso, OffsetDateTime criadoEm) {
    }

    public record ResultadoConta(Conta conta, boolean repetido) {
    }

    public record ResultadoBaixa(Baixa baixa, Conta conta, boolean repetido) {
    }

    public record ResultadoDivergencia(Divergencia divergencia, Conta conta, boolean repetido) {
    }

    /** Comprovante de um recebimento ou estorno: numeração sequencial por loja, com o que identifica a operação. */
    public record Comprovante(int numero, String tipo, UUID baixaId, int numeroTitulo, String origem, UUID vendaId,
                              long vendaNumero, UUID clienteId, String intermediario, int numeroParcela,
                              BigDecimal valor, String meio, String referenciaExterna, LocalDate dataEfetiva,
                              UUID operadorId, String operadorNome, UUID turnoId, String observacao,
                              BigDecimal saldoAtualDaParcela, BigDecimal saldoAtualDoTitulo, OffsetDateTime emitidoEm) {
    }

    public record FaixaAtraso(String faixa, String descricao, int parcelas, BigDecimal saldo) {
    }

    public record Faixas(LocalDate hoje, List<FaixaAtraso> faixas, BigDecimal saldoTotal, BigDecimal saldoVencido) {
    }

    /** Situação do fiado de um cliente: saldo em aberto bloqueia nova venda a prazo. */
    public record SituacaoFiado(UUID clienteId, BigDecimal saldoEmAberto, BigDecimal saldoVencido, int titulosEmAberto,
                                LocalDate proximoVencimento, boolean bloqueado) {
    }

    public record ProjecaoDia(LocalDate data, BigDecimal entradaRealizada, BigDecimal entradaPrevista,
                              BigDecimal saidaRealizada, BigDecimal saidaPrevista, BigDecimal saldoRealizado,
                              BigDecimal saldoPrevisto, BigDecimal taxaRealizada, BigDecimal taxaPrevista) {
    }

    public record ProjecaoTotais(BigDecimal entradaRealizada, BigDecimal entradaPrevista, BigDecimal saidaRealizada,
                                 BigDecimal saidaPrevista, BigDecimal saldoRealizado, BigDecimal saldoProjetado,
                                 BigDecimal recebiveisVencidosAntesDoPeriodo,
                                 BigDecimal obrigacoesVencidasAntesDoPeriodo, BigDecimal taxaRealizada,
                                 BigDecimal taxaPrevista) {
    }

    public record Projecao(LocalDate de, LocalDate ate, LocalDate hoje, List<ProjecaoDia> dias, ProjecaoTotais totais) {
    }

    private record ContaLinha(UUID id, int numero, String origem, UUID vendaId, long vendaNumero, UUID vendaPagamentoId,
                              UUID clienteId, String intermediario, Integer prazoDias, String descricao,
                              BigDecimal valorBruto, BigDecimal taxaTotal, BigDecimal valorLiquido, UUID criadoPor,
                              OffsetDateTime criadoEm) {
    }

    private record ParcelaLinha(UUID id, int numero, LocalDate vencimento, BigDecimal valorBruto, BigDecimal taxa,
                                BigDecimal valor, BigDecimal valorRecebido, BigDecimal valorAbatido) {
    }

    private record Existente(UUID id, String impressao, UUID contaId) {
    }

    private record PagamentoLinha(UUID id, UUID vendaId, String meio, BigDecimal valor, String referenciaExterna) {
    }

    private record VendaLinha(UUID id, long numero, BigDecimal total, OffsetDateTime criadoEm) {
    }

    private record CabecalhoConta(UUID id, int numero, String origem, UUID clienteId, UUID vendaId) {
    }

    private record BaixaOrigem(UUID id, UUID parcelaId, String tipo, BigDecimal valor, String meio, UUID turnoId,
                               UUID conciliacaoTransacaoId) {
    }

    private record TransacaoLinha(UUID id, String tipo, String status, UUID vendaId, BigDecimal valorLiquido) {
    }

    private record LinhaDia(LocalDate data, BigDecimal recebido, BigDecimal estornado, BigDecimal taxa) {
    }

    private record Prevista(LocalDate data, BigDecimal valor, BigDecimal taxa) {
    }

    private record LinhaAtraso(int atraso, BigDecimal saldo) {
    }

    private record Resumo(BigDecimal saldo, BigDecimal vencido, int titulos, LocalDate proximo) {
    }

    private static final String SELECT_CONTA = """
            select c.id, c.numero, c.origem, c.venda_id, coalesce(v.numero, 0) as venda_numero, c.venda_pagamento_id,
                   c.cliente_id, c.intermediario, c.prazo_dias, c.descricao, c.valor_bruto, c.taxa_total, c.valor_liquido,
                   c.criado_por, c.criado_em
            from conta_receber c left join venda v on v.id = c.venda_id and v.loja_id = c.loja_id
            """;

    private static final String SELECT_BAIXA = """
            select id, parcela_id, tipo, valor, data_efetiva, meio, numero_comprovante, referencia_externa, turno_id,
                   caixa_movimento_id, conciliacao_transacao_id, observacao, baixa_origem_id, operador_id, criado_em
            from conta_receber_baixa
            """;

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;
    private final CaixaService caixa;
    private final ConfiguracaoService configuracao;
    private final ContaPagarService contasPagar;
    private final FusoDaLoja fusos;
    private final PeriodoFinanceiro periodos;

    public ContaReceberService(JdbcClient jdbc, AuditoriaService auditoria, CaixaService caixa,
                               ConfiguracaoService configuracao, ContaPagarService contasPagar, PeriodoFinanceiro periodos,
                               FusoDaLoja fusos) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
        this.caixa = caixa;
        this.configuracao = configuracao;
        this.contasPagar = contasPagar;
        this.periodos = periodos;
        this.fusos = fusos;
    }

    /** O dia da loja: define atraso e o limite da data de recebimento. */
    public LocalDate hoje(UUID lojaId) {
        return fusos.hoje(lojaId);
    }

    // ---------- título de cartão ou Pix ----------

    /**
     * Gera o título de um pagamento de cartão ou Pix da venda, com a agenda de parcelas (bruto, taxa e líquido). Um
     * pagamento gera um único título. Com {@code liquidado}, as parcelas nascem baixadas na data informada (venda à
     * vista já liquidada): o título fica registrado, mas sem saldo em aberto.
     */
    @Transactional
    public ResultadoConta gerarDePagamento(SessaoUsuario ator, UUID pagamentoId, String chave, String intermediario,
                                           boolean liquidado, LocalDate dataLiquidacao, List<ParcelaEntrada> entradas) {
        UUID lojaId = ator.lojaId();
        String chaveNorm = chaveValida(chave);
        if (pagamentoId == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PAGAMENTO_OBRIGATORIO", "Informe o pagamento da venda.");
        }
        String inter = EstoqueService.vazioParaNulo(intermediario, 40, "INTERMEDIARIO_INVALIDO");
        if (inter == null || inter.length() < 2) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "INTERMEDIARIO_INVALIDO",
                    "Informe o intermediário (adquirente ou PSP) que paga a loja, de 2 a 40 caracteres.");
        }
        List<ParcelaEntrada> parcelas = normalizarAgenda(entradas);
        LocalDate hoje = hoje(lojaId);
        LocalDate dia = dataLiquidacao == null ? hoje : dataLiquidacao;
        if (liquidado && dia.isAfter(hoje)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "DATA_FUTURA", "A data da liquidação não pode ser futura.");
        }
        // O bloqueio do pagamento serializa a geração: duas requisições para o mesmo pagamento não geram dois títulos.
        PagamentoLinha pagamento = jdbc.sql("""
                select id, venda_id, meio, valor, referencia_externa from venda_pagamento
                where id = :p and loja_id = :l for update
                """).param("p", pagamentoId).param("l", lojaId).query(PagamentoLinha.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "PAGAMENTO_NAO_ENCONTRADO",
                        "Pagamento não encontrado nesta loja."));
        String impressao = hash("TITULO|" + pagamentoId + "|" + inter + "|" + liquidado + "|"
                + (dataLiquidacao == null ? "" : dataLiquidacao) + "|" + agenda(parcelas));
        ResultadoConta repetido = reenvioSeExistir(lojaId, chaveNorm, impressao);
        if (repetido != null) {
            return repetido;
        }
        if ("DINHEIRO".equals(pagamento.meio())) {
            throw new NegocioException(HttpStatus.UNPROCESSABLE_ENTITY, "PAGAMENTO_EM_DINHEIRO",
                    "Pagamento em dinheiro entra no caixa e não gera título a receber.");
        }
        UUID existente = jdbc.sql("select id from conta_receber where loja_id = :l and venda_pagamento_id = :p")
                .param("l", lojaId).param("p", pagamentoId).query(UUID.class).optional().orElse(null);
        if (existente != null) {
            throw new NegocioException(HttpStatus.CONFLICT, "TITULO_JA_GERADO",
                    "Este pagamento já gerou o título " + numeroDe(lojaId, existente) + ".");
        }
        boolean credito = "CARTAO_CREDITO".equals(pagamento.meio());
        if (!credito && parcelas.size() != 1) {
            throw new NegocioException(HttpStatus.UNPROCESSABLE_ENTITY, "PARCELAMENTO_NAO_PERMITIDO",
                    "Cartão de débito e Pix liquidam em uma única parcela.");
        }
        if (parcelas.size() > MAX_PARCELAS_CREDITO) {
            throw new NegocioException(HttpStatus.UNPROCESSABLE_ENTITY, "PARCELAS_INVALIDAS",
                    "O cartão de crédito aceita de 1 a " + MAX_PARCELAS_CREDITO + " parcelas.");
        }
        BigDecimal bruto = parcelas.stream().map(ParcelaEntrada::valorBruto).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (bruto.compareTo(pagamento.valor()) != 0) {
            throw new NegocioException(HttpStatus.UNPROCESSABLE_ENTITY, "TOTAL_DIVERGENTE_DO_PAGAMENTO",
                    "A soma dos valores brutos das parcelas (" + bruto.toPlainString() + ") deve ser igual ao pagamento da venda ("
                            + pagamento.valor().toPlainString() + ").");
        }
        VendaLinha venda = venda(lojaId, pagamento.vendaId());
        exigirVendaNaoCancelada(lojaId, venda);
        if (liquidado) {
            // A liquidação na venda cria baixas datadas: em período fechado é lançamento direto (FIN-04).
            periodos.exigirAberto(lojaId, dia);
        }
        String origem = "PIX".equals(pagamento.meio()) ? PIX : CARTAO;
        String descricao = ("PIX".equals(origem) ? "Pix" : credito ? "Cartão de crédito " + parcelas.size() + "x" : "Cartão de débito")
                + " - venda " + venda.numero();
        UUID id = inserir(ator, origem, venda.id(), pagamentoId, null, inter, null, descricao, chaveNorm, impressao, parcelas, null);
        if (liquidado) {
            List<ParcelaLinha> criadas = parcelasDe(lojaId, id);
            for (ParcelaLinha p : criadas) {
                String chaveBaixa = "LIQ:" + id + ":" + p.numero();
                String ref = criadas.size() == 1 ? pagamento.referenciaExterna() : null;
                inserirBaixa(ator, lojaId, id, p.id(), RECEBIMENTO, p.valor(), dia, pagamento.meio(), ref, null, null, null,
                        "Liquidado na venda", chaveBaixa, hash("LIQ|" + id + "|" + p.numero() + "|" + p.valor().toPlainString()),
                        null);
                jdbc.sql("update conta_receber_parcela set valor_recebido = valor where id = :p and loja_id = :l")
                        .param("p", p.id()).param("l", lojaId).update();
            }
        }
        auditoria.registrar(lojaId, ator.usuarioId(), "CONTA_RECEBER_GERADA", "CONTA_RECEBER", id.toString(),
                "origem=" + origem + " venda=" + venda.numero() + " pagamento=" + pagamentoId + " parcelas=" + parcelas.size()
                        + " bruto=" + bruto.toPlainString() + " liquidado=" + liquidado + " chave=" + chaveNorm);
        return new ResultadoConta(obter(lojaId, id), false);
    }

    // ---------- título de fiado ----------

    /**
     * Gera o título de fiado de uma venda: ligado à venda e ao cliente, com vencimento em 15 ou 30 dias (o prazo
     * padrão da loja, quando não informado) contados da data da venda, referência provisória até a decisão da loja
     * (#24). O saldo em aberto do cliente bloqueia um novo título (409 CLIENTE_BLOQUEADO_FIADO), sob bloqueio por
     * cliente. Reenvio com a mesma chave devolve o título original. O cliente precisa ter cadastro válido (CLI-01).
     */
    @Transactional
    public ResultadoConta gerarFiado(SessaoUsuario ator, UUID vendaId, UUID clienteId, String chave, BigDecimal valor,
                                     Integer prazoDias) {
        UUID lojaId = ator.lojaId();
        String chaveNorm = chaveValida(chave);
        BigDecimal v = valorMonetario(valor);
        if (vendaId == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "VENDA_OBRIGATORIA", "Informe a venda do fiado.");
        }
        if (clienteId == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CLIENTE_OBRIGATORIO",
                    "O fiado exige um cliente identificado.");
        }
        if (prazoDias != null && !ConfiguracaoService.PRAZOS_FIADO.contains(prazoDias)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PRAZO_FIADO_INVALIDO", "O prazo do fiado deve ser 15 ou 30 dias.");
        }
        travarCliente(lojaId, clienteId);
        // CLI-01: o fiado só existe para cliente com cadastro válido (da loja e ativo).
        Boolean clienteAtivo = jdbc.sql("select ativo from cliente where id = :id and loja_id = :l")
                .param("id", clienteId).param("l", lojaId).query(Boolean.class).optional().orElse(null);
        if (clienteAtivo == null || !clienteAtivo) {
            throw new NegocioException(HttpStatus.CONFLICT, "CLIENTE_INVALIDO",
                    "O fiado exige um cliente com cadastro válido e ativo nesta loja.");
        }
        String impressao = hash("FIADO|" + vendaId + "|" + clienteId + "|" + v.toPlainString() + "|"
                + (prazoDias == null ? "padrao" : prazoDias));
        ResultadoConta repetido = reenvioSeExistir(lojaId, chaveNorm, impressao);
        if (repetido != null) {
            return repetido;
        }
        // O bloqueio da venda serializa dois títulos de fiado da mesma venda, mesmo de clientes diferentes.
        VendaLinha venda = venda(lojaId, vendaId, true);
        exigirVendaNaoCancelada(lojaId, venda);
        if (v.compareTo(venda.total()) > 0) {
            throw new NegocioException(HttpStatus.UNPROCESSABLE_ENTITY, "VALOR_ACIMA_DA_VENDA",
                    "O fiado não pode passar do total da venda (" + venda.total().toPlainString() + ").");
        }
        UUID existente = jdbc.sql("select id from conta_receber where loja_id = :l and venda_id = :v and origem = 'FIADO'")
                .param("l", lojaId).param("v", vendaId).query(UUID.class).optional().orElse(null);
        if (existente != null) {
            throw new NegocioException(HttpStatus.CONFLICT, "FIADO_JA_GERADO",
                    "Esta venda já gerou o título de fiado " + numeroDe(lojaId, existente) + ".");
        }
        SituacaoFiado situacao = situacaoFiado(lojaId, clienteId);
        if (situacao.bloqueado()) {
            throw new NegocioException(HttpStatus.CONFLICT, "CLIENTE_BLOQUEADO_FIADO",
                    "O cliente tem fiado em aberto (" + situacao.saldoEmAberto().toPlainString()
                            + "). Receba ou quite o saldo antes de uma nova venda a prazo.");
        }
        int prazo = prazoDias != null ? prazoDias : configuracao.politica(lojaId).fiadoPrazoDias();
        LocalDate dataVenda = venda.criadoEm().atZoneSameInstant(fusos.de(lojaId)).toLocalDate();
        // Dias corridos da venda; domingo, feriado nacional e os dias sem expediente cadastrados pela loja passam para o
        // próximo dia com expediente (decisão da loja). Vale para títulos novos; os emitidos mantêm o vencimento.
        LocalDate vencimento = CalendarioExpediente.proximoComExpediente(dataVenda.plusDays(prazo),
                configuracao.calendarioExpediente(lojaId));
        List<ParcelaEntrada> parcelas = List.of(new ParcelaEntrada(vencimento, v, BigDecimal.ZERO.setScale(2)));
        UUID id = inserir(ator, FIADO, vendaId, null, clienteId, null, prazo, "Fiado - venda " + venda.numero(), chaveNorm,
                impressao, parcelas, null);
        auditoria.registrar(lojaId, ator.usuarioId(), "FIADO_GERADO", "CONTA_RECEBER", id.toString(),
                "venda=" + venda.numero() + " cliente=" + clienteId + " valor=" + v.toPlainString() + " prazo=" + prazo
                        + " vencimento=" + parcelas.get(0).vencimento() + " chave=" + chaveNorm);
        return new ResultadoConta(obter(lojaId, id), false);
    }

    /**
     * Título de fiado de saldo de abertura (MIG-02): sem venda e sem prazo de 15 ou 30 dias, com o saldo em aberto na
     * data de corte e o vencimento herdado da caderneta anterior. Não é receita do período: só o recebimento (baixa)
     * entra no caixa. Chamado pela migração, que já validou o cliente e tomou o bloqueio dele na mesma transação.
     */
    @Transactional
    public UUID gerarAbertura(SessaoUsuario ator, UUID aberturaTituloId, UUID clienteId, String descricao,
                              LocalDate vencimento, BigDecimal saldo) {
        BigDecimal v = valorMonetario(saldo);
        String chave = "abertura-" + aberturaTituloId;
        String impressao = hash("ABERTURA|" + aberturaTituloId + "|" + clienteId + "|" + v.toPlainString() + "|" + vencimento);
        return inserir(ator, FIADO, null, null, clienteId, null, null, descricao, chave, impressao,
                List.of(new ParcelaEntrada(vencimento, v, BigDecimal.ZERO.setScale(2))), aberturaTituloId);
    }

    private UUID inserir(SessaoUsuario ator, String origem, UUID vendaId, UUID pagamentoId, UUID clienteId,
                         String intermediario, Integer prazo, String descricao, String chave, String impressao,
                         List<ParcelaEntrada> parcelas, UUID aberturaId) {
        UUID lojaId = ator.lojaId();
        BigDecimal bruto = parcelas.stream().map(ParcelaEntrada::valorBruto).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal taxas = parcelas.stream().map(ParcelaEntrada::taxa).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (bruto.compareTo(MAX_VALOR) > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "VALOR_INVALIDO", "Valor total acima do limite.");
        }
        int numero = jdbc.sql("""
                insert into conta_receber_contador (loja_id, ultimo_titulo) values (:l, 1)
                on conflict (loja_id) do update set ultimo_titulo = conta_receber_contador.ultimo_titulo + 1
                returning ultimo_titulo
                """).param("l", lojaId).query(Integer.class).single();
        UUID id = UUID.randomUUID();
        int criado = jdbc.sql("""
                insert into conta_receber (id, loja_id, numero, origem, venda_id, venda_pagamento_id, cliente_id,
                                           intermediario, prazo_dias, descricao, chave_operacao, impressao, valor_bruto,
                                           taxa_total, valor_liquido, criado_por, abertura_titulo_id)
                values (:id, :l, :n, :o, :v, :p, :c, :i, :pz, :d, :chave, :imp, :b, :t, :liq, :u, :ab)
                on conflict (loja_id, chave_operacao) do nothing
                """).param("id", id).param("l", lojaId).param("n", numero).param("o", origem).param("v", vendaId)
                .param("p", pagamentoId).param("c", clienteId).param("i", intermediario).param("pz", prazo)
                .param("d", descricao).param("chave", chave).param("imp", impressao).param("b", bruto).param("t", taxas)
                .param("liq", bruto.subtract(taxas)).param("u", ator.usuarioId()).param("ab", aberturaId).update();
        if (criado == 0) {
            throw new NegocioException(HttpStatus.CONFLICT, "CHAVE_OPERACAO_REUTILIZADA",
                    "Esta chave de operação já foi usada em outra requisição simultânea; reenvie.");
        }
        int n = 1;
        for (ParcelaEntrada p : parcelas) {
            jdbc.sql("""
                    insert into conta_receber_parcela (id, loja_id, conta_id, numero, vencimento, valor_bruto, taxa, valor)
                    values (:id, :l, :c, :n, :v, :b, :t, :liq)
                    """).param("id", UUID.randomUUID()).param("l", lojaId).param("c", id).param("n", n++)
                    .param("v", p.vencimento()).param("b", p.valorBruto()).param("t", p.taxa())
                    .param("liq", p.valorBruto().subtract(p.taxa())).update();
        }
        return id;
    }

    /** A chave já existe: mesmo conteúdo devolve o título original; outro conteúdo é conflito. */
    private ResultadoConta reenvioSeExistir(UUID lojaId, String chave, String impressao) {
        Existente e = jdbc.sql("select id, impressao, id as conta_id from conta_receber where loja_id = :l and chave_operacao = :c")
                .param("l", lojaId).param("c", chave).query(Existente.class).optional().orElse(null);
        if (e == null) {
            return null;
        }
        if (!impressao.equals(e.impressao())) {
            throw conflitoChave();
        }
        return new ResultadoConta(obter(lojaId, e.id()), true);
    }

    // ---------- recebimento (baixa) e estorno ----------

    /**
     * Registra um recebimento, parcial ou total, de uma parcela. Em dinheiro, o valor entra no numerário do turno do
     * operador da sessão ({@code turnoId}, obrigatório) na data da baixa, sem gerar venda nem baixa de estoque. Pix e
     * cartão exigem a referência externa, única por loja e meio. Com {@code conciliacaoTransacaoId}, o recebimento é
     * confirmado por uma transação já conciliada (FIN-02) da mesma venda, sem passar do líquido dessa transação.
     */
    @Transactional
    public ResultadoBaixa receber(SessaoUsuario ator, UUID contaId, UUID parcelaId, String chave, BigDecimal valor,
                                  LocalDate data, String meio, String referenciaExterna, UUID turnoId,
                                  UUID conciliacaoTransacaoId, String observacao) {
        UUID lojaId = ator.lojaId();
        String chaveNorm = chaveValida(chave);
        BigDecimal v = valorMonetario(valor);
        String m = meio == null ? "" : meio.trim().toUpperCase();
        if (!MEIOS.contains(m)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "MEIO_INVALIDO",
                    "Meio de recebimento inválido; use um destes: " + String.join(", ", new TreeSet<>(MEIOS)) + ".");
        }
        String ref = EstoqueService.vazioParaNulo(referenciaExterna, 80, "REFERENCIA_INVALIDA");
        String obs = EstoqueService.vazioParaNulo(observacao, 200, "OBSERVACAO_INVALIDA");
        boolean dinheiro = "DINHEIRO".equals(m);
        if (dinheiro && turnoId == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "TURNO_OBRIGATORIO",
                    "O dinheiro recebido entra no numerário do turno aberto do operador: informe o turno.");
        }
        if (!dinheiro && turnoId != null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "TURNO_SO_PARA_DINHEIRO",
                    "Só o dinheiro entra no numerário do turno; Pix, cartão e transferência não informam turno.");
        }
        if (dinheiro && ref != null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "REFERENCIA_NAO_APLICAVEL",
                    "Recebimento em dinheiro não tem referência externa.");
        }
        if (MEIOS_COM_REFERENCIA.contains(m) && ref == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "REFERENCIA_OBRIGATORIA",
                    "Informe a referência externa (NSU, autorização ou txid) do recebimento em " + m + ".");
        }
        if (parcelaId == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PARCELA_OBRIGATORIA", "Informe a parcela.");
        }
        LocalDate hoje = hoje(lojaId);
        if (dinheiro && data != null && !data.equals(hoje)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "DATA_DO_DINHEIRO",
                    "O dinheiro entra no caixa na data da baixa: não informe outra data.");
        }
        LocalDate dia = data == null ? hoje : data;
        CabecalhoConta conta = travar(lojaId, contaId);
        String impressao = hash("RECEBIMENTO|" + contaId + "|" + parcelaId + "|" + v.toPlainString() + "|"
                + (data == null ? "" : data) + "|" + m + "|" + (ref == null ? "" : ref) + "|" + (turnoId == null ? "" : turnoId)
                + "|" + (conciliacaoTransacaoId == null ? "" : conciliacaoTransacaoId) + "|" + (obs == null ? "" : obs));
        ResultadoBaixa repetido = reenvioBaixa(lojaId, chaveNorm, impressao, contaId);
        if (repetido != null) {
            return repetido;
        }
        if (dia.isAfter(hoje)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "DATA_FUTURA",
                    "A data do recebimento não pode ser futura; a agenda de liquidação mostra o previsto pelo vencimento.");
        }
        // Recebimento com data em período fechado é lançamento direto: recusado (ajuste auditado, FIN-04).
        periodos.exigirAberto(lojaId, dia);
        ParcelaLinha p = jdbc.sql("""
                select id, numero, vencimento, valor_bruto, taxa, valor, valor_recebido, valor_abatido from conta_receber_parcela
                where id = :p and conta_id = :c and loja_id = :l
                """).param("p", parcelaId).param("c", contaId).param("l", lojaId).query(ParcelaLinha.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "PARCELA_NAO_ENCONTRADA",
                        "Parcela não encontrada neste título."));
        BigDecimal saldo = p.valor().subtract(p.valorRecebido()).subtract(p.valorAbatido());
        if (v.compareTo(saldo) > 0) {
            throw new NegocioException(HttpStatus.UNPROCESSABLE_ENTITY, "VALOR_ACIMA_DO_SALDO",
                    "Valor acima do saldo da parcela (" + saldo.toPlainString() + ").");
        }
        if (ref != null && referenciaJaRecebida(lojaId, m, ref)) {
            throw referenciaRepetida(m, ref);
        }
        if (conciliacaoTransacaoId != null) {
            validarTransacaoConciliada(lojaId, conta, conciliacaoTransacaoId, v);
        }
        UUID baixaId = UUID.randomUUID();
        UUID movimentoId = null;
        if (dinheiro) {
            caixa.travarTurnoParaVenda(ator, turnoId);
            movimentoId = UUID.randomUUID();
            caixa.lancarRecebimento(lojaId, ator.usuarioId(), turnoId, movimentoId, baixaId, conta.numero(), v);
        }
        try {
            inserirBaixa(ator, lojaId, contaId, parcelaId, RECEBIMENTO, v, dia, m, ref, turnoId, movimentoId,
                    conciliacaoTransacaoId, obs, chaveNorm, impressao, null, baixaId);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // a mesma referência recebida por outra requisição simultânea (índice único por loja e meio)
            throw referenciaRepetida(m, ref);
        }
        jdbc.sql("update conta_receber_parcela set valor_recebido = valor_recebido + :v where id = :p and loja_id = :l")
                .param("v", v).param("p", parcelaId).param("l", lojaId).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "CONTA_RECEBER_BAIXA", "CONTA_RECEBER", contaId.toString(),
                "titulo=" + conta.numero() + " parcela=" + p.numero() + " valor=" + v.toPlainString() + " meio=" + m
                        + " baixa=" + baixaId + (turnoId == null ? "" : " turno=" + turnoId)
                        + (ref == null ? "" : " referencia=" + ref) + " chave=" + chaveNorm);
        return new ResultadoBaixa(baixa(lojaId, baixaId), obter(lojaId, contaId), false);
    }

    /**
     * Estorna um recebimento: cria um lançamento ligado à baixa original (que permanece) e devolve o valor ao saldo
     * da parcela. Se o recebimento foi em dinheiro, o estorno sai do numerário do turno aberto do operador da sessão
     * ({@code turnoId}, obrigatório). No fiado, reabre o saldo e restabelece o bloqueio.
     */
    @Transactional
    public ResultadoBaixa estornar(SessaoUsuario ator, UUID contaId, UUID baixaId, String chave, String motivo,
                                   UUID turnoId) {
        UUID lojaId = ator.lojaId();
        String chaveNorm = chaveValida(chave);
        String mot = motivo == null ? "" : motivo.trim();
        if (mot.length() < 3 || mot.length() > 200) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "MOTIVO_OBRIGATORIO",
                    "Informe o motivo do estorno (3 a 200 caracteres).");
        }
        // Ordem fixa dos bloqueios (cliente e depois título), para o estorno não competir com um novo fiado.
        CabecalhoConta previo = cabecalho(lojaId, contaId);
        if (previo.clienteId() != null) {
            travarCliente(lojaId, previo.clienteId());
        }
        CabecalhoConta conta = travar(lojaId, contaId);
        String impressao = hash("ESTORNO|" + contaId + "|" + baixaId + "|" + mot + "|" + (turnoId == null ? "" : turnoId));
        ResultadoBaixa repetido = reenvioBaixa(lojaId, chaveNorm, impressao, contaId);
        if (repetido != null) {
            return repetido;
        }
        BaixaOrigem origem = jdbc.sql("""
                select id, parcela_id, tipo, valor, meio, turno_id, conciliacao_transacao_id from conta_receber_baixa
                where id = :b and conta_id = :c and loja_id = :l
                """).param("b", baixaId).param("c", contaId).param("l", lojaId).query(BaixaOrigem.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "BAIXA_NAO_ENCONTRADA",
                        "Baixa não encontrada neste título."));
        if (!RECEBIMENTO.equals(origem.tipo())) {
            throw new NegocioException(HttpStatus.CONFLICT, "BAIXA_NAO_ESTORNAVEL", "Só recebimentos podem ser estornados.");
        }
        Integer ja = jdbc.sql("select count(*) from conta_receber_baixa where baixa_origem_id = :b and loja_id = :l")
                .param("b", baixaId).param("l", lojaId).query(Integer.class).single();
        if (ja > 0) {
            throw new NegocioException(HttpStatus.CONFLICT, "BAIXA_JA_ESTORNADA", "Esta baixa já foi estornada.");
        }
        boolean dinheiro = "DINHEIRO".equals(origem.meio());
        if (dinheiro && turnoId == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "TURNO_OBRIGATORIO",
                    "O recebimento foi em dinheiro: informe o turno aberto de onde o valor sai do caixa.");
        }
        if (!dinheiro && turnoId != null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "TURNO_SO_PARA_DINHEIRO",
                    "Só o estorno de recebimento em dinheiro mexe no numerário do turno.");
        }
        UUID id = UUID.randomUUID();
        UUID movimentoId = null;
        if (dinheiro) {
            caixa.travarTurnoParaVenda(ator, turnoId);
            movimentoId = UUID.randomUUID();
            caixa.lancarEstornoRecebimento(lojaId, ator.usuarioId(), turnoId, movimentoId, id, conta.numero(), origem.valor());
        }
        inserirBaixa(ator, lojaId, contaId, origem.parcelaId(), ESTORNO, origem.valor(), hoje(lojaId), origem.meio(), null,
                turnoId, movimentoId, origem.conciliacaoTransacaoId(), mot, chaveNorm, impressao, baixaId, id);
        jdbc.sql("update conta_receber_parcela set valor_recebido = valor_recebido - :v where id = :p and loja_id = :l")
                .param("v", origem.valor()).param("p", origem.parcelaId()).param("l", lojaId).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "CONTA_RECEBER_ESTORNO", "CONTA_RECEBER", contaId.toString(),
                "titulo=" + conta.numero() + " baixa=" + baixaId + " valor=" + origem.valor().toPlainString() + " estorno=" + id
                        + " motivo=" + mot + (turnoId == null ? "" : " turno=" + turnoId) + " chave=" + chaveNorm);
        return new ResultadoBaixa(baixa(lojaId, id), obter(lojaId, contaId), false);
    }

    private void inserirBaixa(SessaoUsuario ator, UUID lojaId, UUID contaId, UUID parcelaId, String tipo, BigDecimal valor,
                              LocalDate dia, String meio, String ref, UUID turnoId, UUID movimentoId, UUID transacaoId,
                              String obs, String chave, String impressao, UUID baixaOrigemId) {
        inserirBaixa(ator, lojaId, contaId, parcelaId, tipo, valor, dia, meio, ref, turnoId, movimentoId, transacaoId, obs,
                chave, impressao, baixaOrigemId, UUID.randomUUID());
    }

    private void inserirBaixa(SessaoUsuario ator, UUID lojaId, UUID contaId, UUID parcelaId, String tipo, BigDecimal valor,
                              LocalDate dia, String meio, String ref, UUID turnoId, UUID movimentoId, UUID transacaoId,
                              String obs, String chave, String impressao, UUID baixaOrigemId, UUID id) {
        int comprovante = jdbc.sql("""
                insert into conta_receber_contador (loja_id, ultimo_comprovante) values (:l, 1)
                on conflict (loja_id) do update set ultimo_comprovante = conta_receber_contador.ultimo_comprovante + 1
                returning ultimo_comprovante
                """).param("l", lojaId).query(Integer.class).single();
        jdbc.sql("""
                insert into conta_receber_baixa (id, loja_id, conta_id, parcela_id, tipo, valor, data_efetiva, meio,
                                                 numero_comprovante, referencia_externa, turno_id, caixa_movimento_id,
                                                 conciliacao_transacao_id, observacao, chave_operacao, impressao,
                                                 baixa_origem_id, operador_id)
                values (:id, :l, :c, :p, :tipo, :v, :d, :m, :n, :ref, :t, :mov, :tr, :obs, :chave, :imp, :o, :u)
                """).param("id", id).param("l", lojaId).param("c", contaId).param("p", parcelaId).param("tipo", tipo)
                .param("v", valor).param("d", dia).param("m", meio).param("n", comprovante).param("ref", ref)
                .param("t", turnoId).param("mov", movimentoId).param("tr", transacaoId).param("obs", obs)
                .param("chave", chave).param("imp", impressao).param("o", baixaOrigemId).param("u", ator.usuarioId())
                .update();
    }

    /** A transação do extrato precisa estar conciliada, ser da mesma venda e ainda ter líquido sem destino. */
    private void validarTransacaoConciliada(UUID lojaId, CabecalhoConta conta, UUID transacaoId, BigDecimal valor) {
        TransacaoLinha t = jdbc.sql("""
                select id, tipo, status, venda_id, valor_liquido from conciliacao_transacao
                where id = :t and loja_id = :l for update
                """).param("t", transacaoId).param("l", lojaId).query(TransacaoLinha.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "TRANSACAO_NAO_ENCONTRADA",
                        "Transação de conciliação não encontrada nesta loja."));
        if (!"CONCILIADA".equals(t.status()) || !"VENDA".equals(t.tipo())) {
            throw new NegocioException(HttpStatus.UNPROCESSABLE_ENTITY, "TRANSACAO_NAO_CONCILIADA",
                    "Só uma transação de venda já conciliada confirma o recebimento (situação atual: " + t.status() + ").");
        }
        if (!conta.vendaId().equals(t.vendaId())) {
            throw new NegocioException(HttpStatus.UNPROCESSABLE_ENTITY, "TRANSACAO_DE_OUTRA_VENDA",
                    "A transação conciliada pertence a outra venda.");
        }
        BigDecimal usado = jdbc.sql("""
                select coalesce(sum(case when tipo = 'RECEBIMENTO' then valor else -valor end), 0)
                from conta_receber_baixa where conciliacao_transacao_id = :t and loja_id = :l
                """).param("t", transacaoId).param("l", lojaId).query(BigDecimal.class).single();
        if (usado.add(valor).compareTo(t.valorLiquido()) > 0) {
            throw new NegocioException(HttpStatus.UNPROCESSABLE_ENTITY, "VALOR_ACIMA_DA_TRANSACAO",
                    "O recebimento passa do líquido da transação conciliada (" + t.valorLiquido().toPlainString()
                            + ", já aplicado " + usado.toPlainString() + ").");
        }
    }

    private boolean referenciaJaRecebida(UUID lojaId, String meio, String ref) {
        Integer n = jdbc.sql("""
                select count(*) from conta_receber_baixa
                where loja_id = :l and tipo = 'RECEBIMENTO' and meio = :m and lower(referencia_externa) = lower(:r)
                """).param("l", lojaId).param("m", meio).param("r", ref).query(Integer.class).single();
        return n > 0;
    }

    private static NegocioException referenciaRepetida(String meio, String ref) {
        return new NegocioException(HttpStatus.CONFLICT, "REFERENCIA_JA_UTILIZADA",
                "A referência " + ref + " (" + meio + ") já foi recebida; consulte a baixa original antes de repetir.");
    }

    private ResultadoBaixa reenvioBaixa(UUID lojaId, String chave, String impressao, UUID contaId) {
        Existente e = jdbc.sql("""
                select id, impressao, conta_id from conta_receber_baixa where loja_id = :l and chave_operacao = :c
                """).param("l", lojaId).param("c", chave).query(Existente.class).optional().orElse(null);
        if (e == null) {
            return null;
        }
        if (!impressao.equals(e.impressao()) || !contaId.equals(e.contaId())) {
            throw conflitoChave();
        }
        return new ResultadoBaixa(baixa(lojaId, e.id()), obter(lojaId, contaId), true);
    }

    // ---------- divergências ----------

    /**
     * Registra uma divergência de liquidação: o que a loja esperava da parcela (o saldo em aberto) e o que chegou. O
     * registro não altera o saldo; ele fica aberto até alguém resolvê-lo com um motivo.
     */
    @Transactional
    public ResultadoDivergencia registrarDivergencia(SessaoUsuario ator, UUID contaId, UUID parcelaId, String chave,
                                                     BigDecimal valorRecebido, String motivo, UUID transacaoId) {
        UUID lojaId = ator.lojaId();
        String chaveNorm = chaveValida(chave);
        if (valorRecebido == null || valorRecebido.signum() < 0 || valorRecebido.stripTrailingZeros().scale() > 2
                || valorRecebido.compareTo(MAX_VALOR) > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "VALOR_INVALIDO",
                    "Informe o valor recebido, zero ou mais, com até 2 casas decimais.");
        }
        BigDecimal recebido = valorRecebido.setScale(2, RoundingMode.UNNECESSARY);
        String mot = motivo == null ? "" : motivo.trim();
        if (mot.length() < 3 || mot.length() > 200) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "MOTIVO_OBRIGATORIO",
                    "Informe o motivo da divergência (3 a 200 caracteres).");
        }
        if (parcelaId == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PARCELA_OBRIGATORIA", "Informe a parcela.");
        }
        travar(lojaId, contaId);
        String impressao = hash("DIVERGENCIA|" + contaId + "|" + parcelaId + "|" + recebido.toPlainString() + "|" + mot
                + "|" + (transacaoId == null ? "" : transacaoId));
        Existente e = jdbc.sql("""
                select id, impressao, conta_id from conta_receber_divergencia where loja_id = :l and chave_operacao = :c
                """).param("l", lojaId).param("c", chaveNorm).query(Existente.class).optional().orElse(null);
        if (e != null) {
            if (!impressao.equals(e.impressao()) || !contaId.equals(e.contaId())) {
                throw conflitoChave();
            }
            return new ResultadoDivergencia(divergencia(lojaId, e.id()), obter(lojaId, contaId), true);
        }
        ParcelaLinha p = jdbc.sql("""
                select id, numero, vencimento, valor_bruto, taxa, valor, valor_recebido, valor_abatido from conta_receber_parcela
                where id = :p and conta_id = :c and loja_id = :l
                """).param("p", parcelaId).param("c", contaId).param("l", lojaId).query(ParcelaLinha.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "PARCELA_NAO_ENCONTRADA",
                        "Parcela não encontrada neste título."));
        BigDecimal esperado = p.valor().subtract(p.valorRecebido()).subtract(p.valorAbatido());
        if (esperado.signum() <= 0) {
            throw new NegocioException(HttpStatus.CONFLICT, "PARCELA_QUITADA", "A parcela não tem saldo em aberto.");
        }
        if (recebido.compareTo(esperado) == 0) {
            throw new NegocioException(HttpStatus.UNPROCESSABLE_ENTITY, "SEM_DIVERGENCIA",
                    "O valor recebido é igual ao esperado (" + esperado.toPlainString() + ").");
        }
        if (transacaoId != null) {
            Integer achou = jdbc.sql("select count(*) from conciliacao_transacao where id = :t and loja_id = :l")
                    .param("t", transacaoId).param("l", lojaId).query(Integer.class).single();
            if (achou == 0) {
                throw new NegocioException(HttpStatus.NOT_FOUND, "TRANSACAO_NAO_ENCONTRADA",
                        "Transação de conciliação não encontrada nesta loja.");
            }
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                insert into conta_receber_divergencia (id, loja_id, conta_id, parcela_id, chave_operacao, impressao,
                                                       valor_esperado, valor_recebido, diferenca, motivo,
                                                       conciliacao_transacao_id, registrada_por)
                values (:id, :l, :c, :p, :chave, :imp, :esp, :rec, :dif, :mot, :t, :u)
                """).param("id", id).param("l", lojaId).param("c", contaId).param("p", parcelaId).param("chave", chaveNorm)
                .param("imp", impressao).param("esp", esperado).param("rec", recebido).param("dif", recebido.subtract(esperado))
                .param("mot", mot).param("t", transacaoId).param("u", ator.usuarioId()).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "CONTA_RECEBER_DIVERGENCIA", "CONTA_RECEBER", contaId.toString(),
                "parcela=" + p.numero() + " esperado=" + esperado.toPlainString() + " recebido=" + recebido.toPlainString()
                        + " divergencia=" + id + " motivo=" + mot + " chave=" + chaveNorm);
        return new ResultadoDivergencia(divergencia(lojaId, id), obter(lojaId, contaId), false);
    }

    /** Encerra uma divergência aberta com a decisão tomada; repetir a mesma decisão devolve o que já foi gravado. */
    @Transactional
    public ResultadoDivergencia resolverDivergencia(SessaoUsuario ator, UUID contaId, UUID divergenciaId, String resolucao) {
        UUID lojaId = ator.lojaId();
        String res = resolucao == null ? "" : resolucao.trim();
        if (res.length() < 3 || res.length() > 200) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "RESOLUCAO_OBRIGATORIA",
                    "Informe a decisão tomada (3 a 200 caracteres).");
        }
        CabecalhoConta conta = travar(lojaId, contaId);
        Divergencia d = jdbc.sql(SELECT_DIVERGENCIA + " where id = :d and conta_id = :c and loja_id = :l")
                .param("d", divergenciaId).param("c", contaId).param("l", lojaId).query(Divergencia.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "DIVERGENCIA_NAO_ENCONTRADA",
                        "Divergência não encontrada neste título."));
        if ("RESOLVIDA".equals(d.situacao())) {
            if (res.equals(d.resolucao())) {
                return new ResultadoDivergencia(d, obter(lojaId, contaId), true);
            }
            throw new NegocioException(HttpStatus.CONFLICT, "DIVERGENCIA_JA_RESOLVIDA", "Esta divergência já foi resolvida.");
        }
        jdbc.sql("""
                update conta_receber_divergencia set situacao = 'RESOLVIDA', resolucao = :r, resolvida_por = :u,
                       resolvida_em = now()
                where id = :d and loja_id = :l
                """).param("r", res).param("u", ator.usuarioId()).param("d", divergenciaId).param("l", lojaId).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "CONTA_RECEBER_DIVERGENCIA_RESOLVIDA", "CONTA_RECEBER",
                contaId.toString(), "titulo=" + conta.numero() + " divergencia=" + divergenciaId + " resolucao=" + res);
        return new ResultadoDivergencia(divergencia(lojaId, divergenciaId), obter(lojaId, contaId), false);
    }

    private static final String SELECT_DIVERGENCIA = """
            select id, parcela_id, valor_esperado, valor_recebido, diferenca, motivo, conciliacao_transacao_id, situacao,
                   resolucao, resolvida_por, resolvida_em, registrada_por, criado_em
            from conta_receber_divergencia
            """;

    // ---------- consulta ----------

    @Transactional(readOnly = true)
    public Conta obter(UUID lojaId, UUID id) {
        ContaLinha c = jdbc.sql(SELECT_CONTA + " where c.id = :id and c.loja_id = :l").param("id", id)
                .param("l", lojaId).query(ContaLinha.class).optional().orElseThrow(ContaReceberService::naoEncontrada);
        LocalDate hoje = hoje(lojaId);
        List<Parcela> parcelas = parcelasDe(lojaId, id).stream().map(p -> parcela(p, hoje)).toList();
        List<Baixa> baixas = jdbc.sql(SELECT_BAIXA + " where conta_id = :c and loja_id = :l order by criado_em, id")
                .param("c", id).param("l", lojaId).query(Baixa.class).list();
        List<Divergencia> divergencias = jdbc.sql(SELECT_DIVERGENCIA + " where conta_id = :c and loja_id = :l order by criado_em, id")
                .param("c", id).param("l", lojaId).query(Divergencia.class).list();
        BigDecimal recebido = parcelas.stream().map(Parcela::valorRecebido).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal abatido = parcelas.stream().map(Parcela::valorAbatido).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal saldo = c.valorLiquido().subtract(recebido).subtract(abatido);
        return new Conta(c.id(), c.numero(), c.origem(), c.vendaId(), c.vendaNumero(), c.vendaPagamentoId(), c.clienteId(),
                c.intermediario(), c.prazoDias(), c.descricao(), c.valorBruto(), c.taxaTotal(), c.valorLiquido(), recebido,
                abatido, saldo, situacao(recebido.add(abatido), c.valorLiquido()), c.criadoPor(), c.criadoEm(), parcelas, baixas, divergencias);
    }

    @Transactional(readOnly = true)
    public List<ContaResumo> listar(UUID lojaId, String situacao, String origem, UUID clienteId, UUID vendaId,
                                    LocalDate vencimentoDe, LocalDate vencimentoAte, int limite, int deslocamento) {
        String sit = situacao == null || situacao.isBlank() ? null : situacao.trim().toUpperCase();
        if (sit != null && !Set.of(ABERTA, PARCIAL, QUITADA).contains(sit)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "SITUACAO_INVALIDA", "Situação desconhecida.");
        }
        String org = origem == null || origem.isBlank() ? null : origem.trim().toUpperCase();
        if (org != null && !ORIGENS.contains(org)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "ORIGEM_INVALIDA", "Origem desconhecida.");
        }
        int lim = limite <= 0 ? LIMITE_PADRAO : Math.min(limite, LIMITE_MAXIMO);
        return jdbc.sql("""
                select * from (
                    select c.id, c.numero, c.origem, c.venda_id, c.cliente_id, c.intermediario, c.descricao,
                           c.valor_bruto, c.taxa_total, c.valor_liquido,
                           sum(p.valor_recebido) as valor_recebido,
                           c.valor_liquido - sum(p.valor_recebido) - sum(p.valor_abatido) as saldo,
                           case when sum(p.valor_recebido) + sum(p.valor_abatido) = 0 then 'ABERTA'
                                when sum(p.valor_recebido) + sum(p.valor_abatido) = c.valor_liquido then 'QUITADA'
                                else 'PARCIAL' end as situacao,
                           min(p.vencimento) filter (where p.valor_recebido + p.valor_abatido < p.valor) as proximo_vencimento,
                           cast(count(*) filter (where p.valor_recebido + p.valor_abatido < p.valor and p.vencimento < :hoje) as integer)
                               as parcelas_em_atraso,
                           c.criado_em,
                           bool_or(p.vencimento >= coalesce(cast(:vde as date), p.vencimento)
                                   and p.vencimento <= coalesce(cast(:vate as date), p.vencimento)) as no_periodo
                    from conta_receber c
                    join conta_receber_parcela p on p.conta_id = c.id and p.loja_id = c.loja_id
                    where c.loja_id = :l and (cast(:org as varchar) is null or c.origem = :org)
                      and (cast(:cli as uuid) is null or c.cliente_id = :cli)
                      and (cast(:v as uuid) is null or c.venda_id = :v)
                    group by c.id
                ) x
                where (cast(:sit as varchar) is null or situacao = :sit) and no_periodo
                order by numero desc limit :lim offset :off
                """).param("l", lojaId).param("hoje", hoje(lojaId)).param("org", org).param("cli", clienteId).param("v", vendaId)
                .param("vde", vencimentoDe).param("vate", vencimentoAte).param("sit", sit).param("lim", lim)
                .param("off", Math.max(deslocamento, 0)).query(ContaResumo.class).list();
    }

    /** Comprovante do recebimento ou do estorno, para imprimir ou reapresentar; não altera nada. */
    @Transactional(readOnly = true)
    public Comprovante comprovante(UUID lojaId, UUID contaId, UUID baixaId) {
        Baixa b = jdbc.sql(SELECT_BAIXA + " where id = :b and conta_id = :c and loja_id = :l")
                .param("b", baixaId).param("c", contaId).param("l", lojaId).query(Baixa.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "BAIXA_NAO_ENCONTRADA",
                        "Baixa não encontrada neste título."));
        Conta conta = obter(lojaId, contaId);
        Parcela p = conta.parcelas().stream().filter(x -> x.id().equals(b.parcelaId())).findFirst().orElseThrow();
        String operador = jdbc.sql("select nome from usuario where id = :u").param("u", b.operadorId())
                .query(String.class).optional().orElse(null);
        return new Comprovante(b.numeroComprovante(), b.tipo(), b.id(), conta.numero(), conta.origem(), conta.vendaId(),
                conta.vendaNumero(), conta.clienteId(), conta.intermediario(), p.numero(), b.valor(), b.meio(),
                b.referenciaExterna(), b.dataEfetiva(), b.operadorId(), operador, b.turnoId(), b.observacao(), p.saldo(),
                conta.saldo(), b.criadoEm());
    }

    /**
     * Saldo a receber por faixa de atraso (a vencer, 1 a 30, 31 a 60, 61 a 90 e acima de 90 dias), sobre o saldo em
     * aberto das parcelas no dia da loja.
     */
    @Transactional(readOnly = true)
    public Faixas faixasDeAtraso(UUID lojaId, String origem, UUID clienteId) {
        String org = origem == null || origem.isBlank() ? null : origem.trim().toUpperCase();
        if (org != null && !ORIGENS.contains(org)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "ORIGEM_INVALIDA", "Origem desconhecida.");
        }
        LocalDate hoje = hoje(lojaId);
        List<LinhaAtraso> linhas = jdbc.sql("""
                select cast(:hoje as date) - p.vencimento as atraso, p.valor - p.valor_recebido - p.valor_abatido as saldo
                from conta_receber_parcela p join conta_receber c on c.id = p.conta_id and c.loja_id = p.loja_id
                where p.loja_id = :l and p.valor_recebido + p.valor_abatido < p.valor and (cast(:org as varchar) is null or c.origem = :org)
                  and (cast(:cli as uuid) is null or c.cliente_id = :cli)
                """).param("hoje", hoje).param("l", lojaId).param("org", org).param("cli", clienteId)
                .query(LinhaAtraso.class).list();
        String[][] def = {{"A_VENCER", "A vencer"}, {"ATRASO_1_30", "1 a 30 dias de atraso"},
                {"ATRASO_31_60", "31 a 60 dias de atraso"}, {"ATRASO_61_90", "61 a 90 dias de atraso"},
                {"ATRASO_ACIMA_90", "Mais de 90 dias de atraso"}};
        int[] qtd = new int[def.length];
        BigDecimal[] soma = new BigDecimal[def.length];
        java.util.Arrays.fill(soma, BigDecimal.ZERO.setScale(2));
        for (LinhaAtraso l : linhas) {
            int i = l.atraso() <= 0 ? 0 : l.atraso() <= 30 ? 1 : l.atraso() <= 60 ? 2 : l.atraso() <= 90 ? 3 : 4;
            qtd[i]++;
            soma[i] = soma[i].add(l.saldo());
        }
        List<FaixaAtraso> faixas = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO.setScale(2);
        BigDecimal vencido = BigDecimal.ZERO.setScale(2);
        for (int i = 0; i < def.length; i++) {
            faixas.add(new FaixaAtraso(def[i][0], def[i][1], qtd[i], soma[i]));
            total = total.add(soma[i]);
            if (i > 0) {
                vencido = vencido.add(soma[i]);
            }
        }
        return new Faixas(hoje, faixas, total, vencido);
    }

    // ---------- fiado do cliente ----------

    /** Saldo de fiado em aberto do cliente na loja. Saldo maior que zero bloqueia nova venda a prazo. */
    @Transactional(readOnly = true)
    public SituacaoFiado situacaoFiado(UUID lojaId, UUID clienteId) {
        if (clienteId == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CLIENTE_OBRIGATORIO", "Informe o cliente.");
        }
        Resumo r = jdbc.sql("""
                select coalesce(sum(p.valor - p.valor_recebido - p.valor_abatido), 0) as saldo,
                       coalesce(sum(p.valor - p.valor_recebido - p.valor_abatido) filter (where p.vencimento < :hoje), 0) as vencido,
                       cast(count(distinct c.id) as integer) as titulos,
                       min(p.vencimento) as proximo
                from conta_receber c join conta_receber_parcela p on p.conta_id = c.id and p.loja_id = c.loja_id
                where c.loja_id = :l and c.cliente_id = :cli and c.origem = 'FIADO' and p.valor_recebido + p.valor_abatido < p.valor
                """).param("l", lojaId).param("cli", clienteId).param("hoje", hoje(lojaId)).query(Resumo.class).single();
        return new SituacaoFiado(clienteId, r.saldo(), r.vencido(), r.titulos(), r.proximo(), r.saldo().signum() > 0);
    }

    /**
     * Confirma, sob o bloqueio do cliente, que ele pode fazer uma nova compra a prazo; recusa com 409
     * CLIENTE_BLOQUEADO_FIADO se há saldo em aberto. Para o PDV (CLI-01, #34) chamar na mesma transação da venda.
     */
    @Transactional
    public void exigirFiadoLiberado(UUID lojaId, UUID clienteId) {
        travarCliente(lojaId, clienteId);
        SituacaoFiado s = situacaoFiado(lojaId, clienteId);
        if (s.bloqueado()) {
            throw new NegocioException(HttpStatus.CONFLICT, "CLIENTE_BLOQUEADO_FIADO",
                    "O cliente tem fiado em aberto (" + s.saldoEmAberto().toPlainString() + ").");
        }
    }

    // ---------- devolução de venda com fiado (PDV-03) ----------

    /** Título de fiado de uma venda: o cliente devedor e o valor original (a parte da venda que foi a prazo). */
    public record TituloFiado(UUID contaId, UUID clienteId, BigDecimal valorBruto) {
    }

    /** Parte do abatimento aplicada a uma parcela do título. */
    public record ParcelaAbatida(UUID parcelaId, BigDecimal valor) {
    }

    private record ParcelaSaldo(UUID id, BigDecimal saldo) {
    }

    private record MeioValor(String meio, BigDecimal valor) {
    }

    /** O título de fiado da venda, sem bloqueio (consulta); nulo se a venda não teve parte a prazo. */
    @Transactional(readOnly = true)
    public TituloFiado tituloFiadoDaVenda(UUID lojaId, UUID vendaId) {
        return jdbc.sql("""
                select id as conta_id, cliente_id, valor_bruto from conta_receber
                where venda_id = :v and loja_id = :l and origem = 'FIADO'
                """).param("v", vendaId).param("l", lojaId).query(TituloFiado.class).optional().orElse(null);
    }

    /**
     * Trava, na ordem cliente e depois título, o fiado da venda que uma devolução vai abater. Quem recebe do mesmo
     * título ou estorna um recebimento espera; o saldo lido depois disso não muda até o fim da transação.
     */
    @Transactional
    public TituloFiado travarFiadoDaVenda(UUID lojaId, UUID vendaId) {
        TituloFiado t = tituloFiadoDaVenda(lojaId, vendaId);
        if (t != null) {
            travarCliente(lojaId, t.clienteId());
            travar(lojaId, t.contaId());
        }
        return t;
    }

    /** Saldo em aberto do título (líquido menos recebido e abatido, por parcela). Chamar com o título travado. */
    public BigDecimal saldoEmAberto(UUID lojaId, UUID contaId) {
        return jdbc.sql("""
                select coalesce(sum(valor - valor_recebido - valor_abatido), 0) from conta_receber_parcela
                where conta_id = :c and loja_id = :l
                """).param("c", contaId).param("l", lojaId).query(BigDecimal.class).single();
    }

    /**
     * O que o cliente já pagou do título por meio restituível (recebimentos menos estornos de recebimento). Meios que
     * a devolução não restitui (transferência, outro) ficam de fora.
     */
    public java.util.Map<String, BigDecimal> recebidoPorMeio(UUID lojaId, UUID contaId) {
        java.util.Map<String, BigDecimal> r = new TreeMap<>();
        jdbc.sql("""
                select meio, sum(case when tipo = 'RECEBIMENTO' then valor else -valor end) as valor
                from conta_receber_baixa where conta_id = :c and loja_id = :l
                  and meio in ('DINHEIRO', 'PIX', 'CARTAO_DEBITO', 'CARTAO_CREDITO') group by meio
                """).param("c", contaId).param("l", lojaId).query(MeioValor.class).list()
                .forEach(m -> r.put(m.meio(), m.valor()));
        return r;
    }

    /**
     * Abate {@code valor} do saldo do título por conta de uma devolução: consome as parcelas pela ordem de vencimento
     * e grava um lançamento imutável por parcela, ligado à devolução. O título e os valores da parcela não mudam;
     * só o total abatido da parcela cresce. Chamar com o título travado e {@code valor} dentro do saldo.
     */
    @Transactional
    public List<ParcelaAbatida> abaterSaldoFiado(SessaoUsuario ator, UUID devolucaoId, UUID contaId, BigDecimal valor) {
        UUID lojaId = ator.lojaId();
        List<ParcelaSaldo> parcelas = jdbc.sql("""
                select id, valor - valor_recebido - valor_abatido as saldo from conta_receber_parcela
                where conta_id = :c and loja_id = :l and valor_recebido + valor_abatido < valor
                order by vencimento, numero for update
                """).param("c", contaId).param("l", lojaId).query(ParcelaSaldo.class).list();
        BigDecimal restante = valor;
        List<ParcelaAbatida> aplicadas = new ArrayList<>();
        for (ParcelaSaldo p : parcelas) {
            if (restante.signum() == 0) {
                break;
            }
            BigDecimal parte = restante.min(p.saldo());
            jdbc.sql("update conta_receber_parcela set valor_abatido = valor_abatido + :v where id = :p and loja_id = :l")
                    .param("v", parte).param("p", p.id()).param("l", lojaId).update();
            jdbc.sql("""
                    insert into venda_devolucao_abatimento (id, loja_id, devolucao_id, conta_id, parcela_id, valor)
                    values (:id, :l, :d, :c, :p, :v)
                    """).param("id", UUID.randomUUID()).param("l", lojaId).param("d", devolucaoId).param("c", contaId)
                    .param("p", p.id()).param("v", parte).update();
            aplicadas.add(new ParcelaAbatida(p.id(), parte));
            restante = restante.subtract(parte);
        }
        if (restante.signum() != 0) {
            throw new NegocioException(HttpStatus.CONFLICT, "ABATIMENTO_ACIMA_DO_SALDO",
                    "O abatimento passa do saldo em aberto do título.");
        }
        auditoria.registrar(lojaId, ator.usuarioId(), "CONTA_RECEBER_ABATIDA", "CONTA_RECEBER", contaId.toString(),
                "devolucao=" + devolucaoId + " valor=" + valor.toPlainString() + " parcelas=" + aplicadas.size());
        return aplicadas;
    }

    // ---------- projeção de caixa ----------

    /**
     * Projeção de caixa por dia: entradas (recebimentos de títulos menos estornos na data efetiva; previsto pelo
     * saldo em aberto por vencimento) contra as saídas das contas a pagar (FIN-01). A venda em dinheiro fica no
     * numerário do turno e a venda de cartão ou Pix só entra aqui quando liquidada, uma única vez.
     *
     * <p>Taxa e data de crédito do extrato (FIN-02): a entrada realizada é sempre o líquido recebido; a
     * {@code taxaRealizada} é a taxa do extrato proporcional ao recebimento conciliado (menos a do estorno), de modo
     * que líquido mais taxa dá o bruto. A entrada prevista de um título de cartão ou Pix de parcela única, ainda sem
     * nenhuma baixa, cuja venda já foi conciliada com o extrato, usa o líquido, a taxa e a data de crédito reais do
     * extrato no lugar da estimativa da agenda; sem data de crédito ou com mais de uma parcela, vale a agenda. A
     * {@code taxaPrevista} é a taxa do saldo em aberto. Não cria baixa nem mexe em caixa.
     */
    @Transactional(readOnly = true)
    public Projecao projecao(UUID lojaId, LocalDate de, LocalDate ate) {
        LocalDate hoje = hoje(lojaId);
        LocalDate inicio = de == null ? hoje : de;
        LocalDate fim = ate == null ? inicio.plusDays(30) : ate;
        if (fim.isBefore(inicio)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PERIODO_INVALIDO", "A data final precede a inicial.");
        }
        if (ChronoUnit.DAYS.between(inicio, fim) + 1 > MAX_DIAS_PROJECAO) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PERIODO_INVALIDO",
                    "O período da projeção é de no máximo " + MAX_DIAS_PROJECAO + " dias.");
        }
        // entrada realizada, entrada prevista, saída realizada, saída prevista, taxa realizada, taxa prevista
        TreeMap<LocalDate, BigDecimal[]> dias = new TreeMap<>();
        for (LinhaDia l : jdbc.sql("""
                select b.data_efetiva as data,
                       coalesce(sum(b.valor) filter (where b.tipo = 'RECEBIMENTO'), 0) as recebido,
                       coalesce(sum(b.valor) filter (where b.tipo = 'ESTORNO'), 0) as estornado,
                       coalesce(sum(round(t.taxa * b.valor / t.valor_liquido, 2))
                                filter (where b.tipo = 'RECEBIMENTO'), 0)
                       - coalesce(sum(round(t.taxa * b.valor / t.valor_liquido, 2))
                                  filter (where b.tipo = 'ESTORNO'), 0) as taxa
                from conta_receber_baixa b
                left join conciliacao_transacao t on t.id = b.conciliacao_transacao_id and t.loja_id = b.loja_id
                where b.loja_id = :l and b.data_efetiva between :de and :ate
                group by b.data_efetiva
                """).param("l", lojaId).param("de", inicio).param("ate", fim).query(LinhaDia.class).list()) {
            BigDecimal[] v = dias.computeIfAbsent(l.data(), d -> zeros());
            v[0] = l.recebido().subtract(l.estornado());
            v[4] = l.taxa();
        }
        for (Prevista p : jdbc.sql("""
                select coalesce(x.credito, p.vencimento) as data,
                       sum(case when x.credito is not null then x.liquido else p.valor - p.valor_recebido - p.valor_abatido end) as valor,
                       sum(case when x.credito is not null then x.taxa
                                else round(p.taxa * (p.valor - p.valor_recebido - p.valor_abatido) / p.valor, 2) end) as taxa
                from conta_receber_parcela p
                left join (
                    select c.id as conta_id, t.data_credito as credito, t.valor_liquido as liquido, t.taxa as taxa
                    from conta_receber c
                    join venda_pagamento vp on vp.id = c.venda_pagamento_id and vp.loja_id = c.loja_id
                    join conciliacao_transacao t on t.loja_id = c.loja_id and t.tipo = 'VENDA' and t.status = 'CONCILIADA'
                         and t.meio = vp.meio and lower(t.referencia_externa) = lower(vp.referencia_externa)
                         and t.data_credito is not null
                    where c.loja_id = :l
                      and (select count(*) from conta_receber_parcela q where q.conta_id = c.id and q.loja_id = c.loja_id) = 1
                ) x on x.conta_id = p.conta_id and p.valor_recebido = 0 and p.valor_abatido = 0
                where p.loja_id = :l and p.valor_recebido + p.valor_abatido < p.valor
                  and coalesce(x.credito, p.vencimento) between :de and :ate
                group by coalesce(x.credito, p.vencimento)
                """).param("l", lojaId).param("de", inicio).param("ate", fim).query(Prevista.class).list()) {
            BigDecimal[] v = dias.computeIfAbsent(p.data(), d -> zeros());
            v[1] = p.valor();
            v[5] = p.taxa();
        }
        ContaPagarService.Fluxo saidas = contasPagar.fluxo(lojaId, inicio, fim);
        for (ContaPagarService.FluxoDia s : saidas.dias()) {
            BigDecimal[] v = dias.computeIfAbsent(s.data(), d -> zeros());
            v[2] = s.saidaRealizada();
            v[3] = s.saidaPrevista();
        }
        BigDecimal receberVencido = jdbc.sql("""
                select coalesce(sum(valor - valor_recebido - valor_abatido), 0) from conta_receber_parcela
                where loja_id = :l and valor_recebido + valor_abatido < valor and vencimento < :de
                """).param("l", lojaId).param("de", inicio).query(BigDecimal.class).single();
        List<ProjecaoDia> lista = new ArrayList<>();
        BigDecimal[] t = zeros();
        for (var e : dias.entrySet()) {
            BigDecimal[] v = e.getValue();
            lista.add(new ProjecaoDia(e.getKey(), v[0], v[1], v[2], v[3], v[0].subtract(v[2]), v[1].subtract(v[3]),
                    v[4], v[5]));
            for (int i = 0; i < 6; i++) {
                t[i] = t[i].add(v[i]);
            }
        }
        BigDecimal saldoRealizado = t[0].subtract(t[2]);
        BigDecimal saldoProjetado = saldoRealizado.add(t[1]).subtract(t[3]);
        return new Projecao(inicio, fim, hoje, lista, new ProjecaoTotais(t[0], t[1], t[2], t[3], saldoRealizado,
                saldoProjetado, receberVencido, saidas.totais().vencidoAntesDoPeriodo(), t[4], t[5]));
    }

    // ---------- apoio ----------

    private static BigDecimal[] zeros() {
        BigDecimal z = BigDecimal.ZERO.setScale(2);
        return new BigDecimal[] {z, z, z, z, z, z};
    }

    /** Toma o bloqueio por cliente (para o PDV, antes do turno), mantido até o fim da transação. */
    public void bloquearCliente(UUID lojaId, UUID clienteId) {
        travarCliente(lojaId, clienteId);
    }

    /** Bloqueio por cliente: serializa novos títulos de fiado e estornos do mesmo cliente até o fim da transação. */
    private void travarCliente(UUID lojaId, UUID clienteId) {
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:k, 0))").param("k", "fiado:" + lojaId + ":" + clienteId)
                .query().singleRow();
    }

    private CabecalhoConta cabecalho(UUID lojaId, UUID contaId) {
        return jdbc.sql("select id, numero, origem, cliente_id, venda_id from conta_receber where id = :id and loja_id = :l")
                .param("id", contaId).param("l", lojaId).query(CabecalhoConta.class).optional()
                .orElseThrow(ContaReceberService::naoEncontrada);
    }

    private CabecalhoConta travar(UUID lojaId, UUID contaId) {
        return jdbc.sql("""
                select id, numero, origem, cliente_id, venda_id from conta_receber where id = :id and loja_id = :l for update
                """).param("id", contaId).param("l", lojaId).query(CabecalhoConta.class).optional()
                .orElseThrow(ContaReceberService::naoEncontrada);
    }

    private VendaLinha venda(UUID lojaId, UUID vendaId) {
        return venda(lojaId, vendaId, false);
    }

    private VendaLinha venda(UUID lojaId, UUID vendaId, boolean travar) {
        return jdbc.sql("select id, numero, total, criado_em from venda where id = :v and loja_id = :l"
                + (travar ? " for update" : ""))
                .param("v", vendaId).param("l", lojaId).query(VendaLinha.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "VENDA_NAO_ENCONTRADA",
                        "Venda não encontrada nesta loja."));
    }

    private void exigirVendaNaoCancelada(UUID lojaId, VendaLinha venda) {
        Integer cancelada = jdbc.sql("""
                select count(*) from venda_devolucao where venda_id = :v and loja_id = :l and tipo = 'CANCELAMENTO'
                """).param("v", venda.id()).param("l", lojaId).query(Integer.class).single();
        if (cancelada > 0) {
            throw new NegocioException(HttpStatus.CONFLICT, "VENDA_CANCELADA",
                    "A venda " + venda.numero() + " foi cancelada e não gera título a receber.");
        }
    }

    private List<ParcelaLinha> parcelasDe(UUID lojaId, UUID contaId) {
        return jdbc.sql("""
                select id, numero, vencimento, valor_bruto, taxa, valor, valor_recebido, valor_abatido from conta_receber_parcela
                where conta_id = :c and loja_id = :l order by numero
                """).param("c", contaId).param("l", lojaId).query(ParcelaLinha.class).list();
    }

    private Baixa baixa(UUID lojaId, UUID id) {
        return jdbc.sql(SELECT_BAIXA + " where id = :id and loja_id = :l").param("id", id).param("l", lojaId)
                .query(Baixa.class).single();
    }

    private Divergencia divergencia(UUID lojaId, UUID id) {
        return jdbc.sql(SELECT_DIVERGENCIA + " where id = :id and loja_id = :l").param("id", id).param("l", lojaId)
                .query(Divergencia.class).single();
    }

    private int numeroDe(UUID lojaId, UUID id) {
        return jdbc.sql("select numero from conta_receber where id = :id and loja_id = :l").param("id", id)
                .param("l", lojaId).query(Integer.class).single();
    }

    private static Parcela parcela(ParcelaLinha p, LocalDate hoje) {
        BigDecimal saldo = p.valor().subtract(p.valorRecebido()).subtract(p.valorAbatido());
        boolean atraso = saldo.signum() > 0 && p.vencimento().isBefore(hoje);
        return new Parcela(p.id(), p.numero(), p.vencimento(), p.valorBruto(), p.taxa(), p.valor(), p.valorRecebido(),
                p.valorAbatido(), saldo, situacao(p.valorRecebido().add(p.valorAbatido()), p.valor()), atraso,
                atraso ? (int) ChronoUnit.DAYS.between(p.vencimento(), hoje) : 0);
    }

    private static String situacao(BigDecimal recebido, BigDecimal total) {
        if (recebido.signum() == 0) {
            return ABERTA;
        }
        return recebido.compareTo(total) >= 0 ? QUITADA : PARCIAL;
    }

    private static String chaveValida(String chave) {
        String c = chave == null ? "" : chave.trim();
        if (c.isEmpty() || c.length() > 80) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CHAVE_OPERACAO_INVALIDA",
                    "Informe a chave da operação (até 80 caracteres), gerada uma vez por lançamento.");
        }
        return c;
    }

    private static BigDecimal valorMonetario(BigDecimal valor) {
        if (valor == null || valor.signum() <= 0 || valor.stripTrailingZeros().scale() > 2
                || valor.compareTo(MAX_VALOR) > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "VALOR_INVALIDO",
                    "Informe um valor maior que zero, com até 2 casas decimais.");
        }
        return valor.setScale(2, RoundingMode.UNNECESSARY);
    }

    private static BigDecimal taxaMonetaria(BigDecimal taxa) {
        if (taxa == null) {
            return BigDecimal.ZERO.setScale(2);
        }
        if (taxa.signum() < 0 || taxa.stripTrailingZeros().scale() > 2 || taxa.compareTo(MAX_VALOR) > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "TAXA_INVALIDA",
                    "A taxa deve ser zero ou mais, com até 2 casas decimais.");
        }
        return taxa.setScale(2, RoundingMode.UNNECESSARY);
    }

    /** Valida e ordena por vencimento; a ordem de envio não altera a numeração nem o resultado. */
    private static List<ParcelaEntrada> normalizarAgenda(List<ParcelaEntrada> entradas) {
        if (entradas == null || entradas.isEmpty() || entradas.size() > MAX_PARCELAS_CREDITO) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PARCELAS_INVALIDAS",
                    "Informe de 1 a " + MAX_PARCELAS_CREDITO + " parcelas.");
        }
        List<ParcelaEntrada> lista = new ArrayList<>();
        for (ParcelaEntrada e : entradas) {
            if (e == null || e.vencimento() == null) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "PARCELAS_INVALIDAS",
                        "Toda parcela precisa de vencimento e valor bruto.");
            }
            BigDecimal bruto = valorMonetario(e.valorBruto());
            BigDecimal taxa = taxaMonetaria(e.taxa());
            if (taxa.compareTo(bruto) >= 0) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "TAXA_INVALIDA",
                        "A taxa da parcela deve ser menor que o valor bruto.");
            }
            lista.add(new ParcelaEntrada(e.vencimento(), bruto, taxa));
        }
        lista.sort(Comparator.comparing(ParcelaEntrada::vencimento).thenComparing(ParcelaEntrada::valorBruto)
                .thenComparing(ParcelaEntrada::taxa));
        return List.copyOf(lista);
    }

    private static String agenda(List<ParcelaEntrada> parcelas) {
        StringBuilder sb = new StringBuilder();
        parcelas.forEach(p -> sb.append(p.vencimento()).append('=').append(p.valorBruto().toPlainString()).append('/')
                .append(p.taxa().toPlainString()).append('|'));
        return sb.toString();
    }

    private static NegocioException naoEncontrada() {
        return new NegocioException(HttpStatus.NOT_FOUND, "CONTA_RECEBER_NAO_ENCONTRADA", "Conta a receber não encontrada.");
    }

    private static NegocioException conflitoChave() {
        return new NegocioException(HttpStatus.CONFLICT, "CHAVE_OPERACAO_REUTILIZADA",
                "Esta chave de operação já foi usada com outro conteúdo.");
    }

    private static String hash(String base) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(base.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
