package br.com.mercadinho.api.financeiro;

import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.comum.NegocioException;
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
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Contas a pagar (FIN-01). A obrigação nasce de uma compra (uma única vez por pedido) ou de uma despesa, com
 * parcelas e vencimentos. Pagamentos são baixas parciais ou totais; o estorno é um novo lançamento que referencia
 * a baixa original e devolve o valor ao saldo da parcela. Baixas nunca são alteradas. Toda alteração ocorre sob
 * bloqueio da linha da obrigação, o que serializa baixas, estornos e reenvios simultâneos.
 *
 * <p>O fluxo separa o realizado (baixas e estornos na data efetiva) do previsto (saldo em aberto por vencimento).
 */
@Service
public class ContaPagarService {

    public static final String COMPRA = "COMPRA";
    public static final String DESPESA = "DESPESA";
    /** Saldo de abertura (MIG-02): dívida anterior à virada, que não é compra recebida nem despesa do período. */
    public static final String ABERTURA = "ABERTURA";
    public static final String ABERTA = "ABERTA";
    public static final String PARCIAL = "PARCIAL";
    public static final String QUITADA = "QUITADA";
    public static final String PAGAMENTO = "PAGAMENTO";
    public static final String ESTORNO = "ESTORNO";

    public static final int MAX_PARCELAS = 60;
    public static final int MAX_DIAS_FLUXO = 366;
    public static final Set<String> MEIOS = Set.of("DINHEIRO", "PIX", "TRANSFERENCIA", "BOLETO", "CARTAO", "CHEQUE", "OUTRO");
    private static final BigDecimal MAX_VALOR = new BigDecimal("99999999999.99");
    private static final int LIMITE_PADRAO = 50;
    private static final int LIMITE_MAXIMO = 200;

    public record ParcelaEntrada(LocalDate vencimento, BigDecimal valor) {
    }

    public record Parcela(UUID id, int numero, LocalDate vencimento, BigDecimal valor, BigDecimal valorPago,
                          BigDecimal saldo, String situacao, boolean emAtraso) {
    }

    public record Baixa(UUID id, UUID parcelaId, String tipo, BigDecimal valor, LocalDate dataEfetiva, String meio,
                        String observacao, UUID baixaOrigemId, UUID operadorId, OffsetDateTime criadoEm) {
    }

    public record Conta(UUID id, int numero, String origem, UUID pedidoCompraId, UUID fornecedorId,
                        String fornecedorNome, String descricao, String categoria, String documentoRef,
                        BigDecimal valorTotal, BigDecimal valorPago, BigDecimal saldo, String situacao,
                        UUID criadoPor, OffsetDateTime criadoEm, List<Parcela> parcelas, List<Baixa> baixas) {
    }

    public record ContaResumo(UUID id, int numero, String origem, UUID pedidoCompraId, UUID fornecedorId,
                              String fornecedorNome, String descricao, String documentoRef, BigDecimal valorTotal,
                              BigDecimal valorPago, BigDecimal saldo, String situacao, LocalDate proximoVencimento,
                              OffsetDateTime criadoEm) {
    }

    public record ResultadoConta(Conta conta, boolean repetido) {
    }

    public record ResultadoBaixa(Baixa baixa, Conta conta, boolean repetido) {
    }

    public record FluxoDia(LocalDate data, BigDecimal pago, BigDecimal estornado, BigDecimal saidaRealizada,
                           BigDecimal saidaPrevista) {
    }

    public record FluxoTotais(BigDecimal pago, BigDecimal estornado, BigDecimal saidaRealizada,
                              BigDecimal saidaPrevista, BigDecimal saidaProjetada, BigDecimal vencidoAntesDoPeriodo) {
    }

    public record Fluxo(LocalDate de, LocalDate ate, LocalDate hoje, List<FluxoDia> dias, FluxoTotais totais) {
    }

    private record ContaLinha(UUID id, int numero, String origem, UUID pedidoCompraId, UUID fornecedorId,
                              String fornecedorNome, String descricao, String categoria, String documentoRef,
                              BigDecimal valorTotal, UUID criadoPor, OffsetDateTime criadoEm) {
    }

    private record ParcelaLinha(UUID id, int numero, LocalDate vencimento, BigDecimal valor, BigDecimal valorPago) {
    }

    private record Existente(UUID id, String impressao, UUID contaId) {
    }

    private record PedidoLinha(UUID id, int numero, UUID fornecedorId, String status) {
    }

    private record Linha(LocalDate data, BigDecimal pago, BigDecimal estornado) {
    }

    private record Prevista(LocalDate data, BigDecimal valor) {
    }

    private record BaixaOrigem(UUID id, UUID parcelaId, String tipo, BigDecimal valor) {
    }

    private static final String SELECT_CONTA = """
            select c.id, c.numero, c.origem, c.pedido_compra_id, c.fornecedor_id, f.nome as fornecedor_nome,
                   c.descricao, c.categoria, c.documento_ref, c.valor_total, c.criado_por, c.criado_em
            from conta_pagar c left join fornecedor f on f.id = c.fornecedor_id and f.loja_id = c.loja_id
            """;

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;
    private final ZoneId fuso;
    private final PeriodoFinanceiro periodos;

    public ContaPagarService(JdbcClient jdbc, AuditoriaService auditoria, PeriodoFinanceiro periodos,
                             @Value("${mercadinho.relatorio.fuso:America/Sao_Paulo}") String fuso) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
        this.periodos = periodos;
        this.fuso = ZoneId.of(fuso);
    }

    /** O dia da loja: define atraso e o limite da data de pagamento. */
    public LocalDate hoje() {
        return LocalDate.now(fuso);
    }

    // ---------- gerar a obrigação ----------

    /** Gera a obrigação de um pedido de compra a prazo. Um pedido gera uma única obrigação. */
    @Transactional
    public ResultadoConta gerarDeCompra(SessaoUsuario ator, UUID pedidoId, String chave, String descricao,
                                        String categoria, String documentoRef, List<ParcelaEntrada> entradas) {
        UUID lojaId = ator.lojaId();
        String chaveNorm = chaveValida(chave);
        List<ParcelaEntrada> parcelas = normalizarParcelas(entradas);
        String desc = EstoqueService.vazioParaNulo(descricao, 120, "DESCRICAO_INVALIDA");
        String cat = EstoqueService.vazioParaNulo(categoria, 40, "CATEGORIA_INVALIDA");
        String doc = EstoqueService.vazioParaNulo(documentoRef, 60, "DOCUMENTO_INVALIDO");
        if (pedidoId == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PEDIDO_OBRIGATORIO", "Informe o pedido de compra.");
        }
        // O bloqueio do pedido serializa a geração: duas requisições para o mesmo pedido não geram duas obrigações.
        PedidoLinha pedido = jdbc.sql("""
                select id, numero, fornecedor_id, status from pedido_compra where id = :id and loja_id = :l for update
                """).param("id", pedidoId).param("l", lojaId).query(PedidoLinha.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "PEDIDO_NAO_ENCONTRADO",
                        "Pedido de compra não encontrado."));
        String impressao = impressao(COMPRA, pedidoId, pedido.fornecedorId(), desc, cat, doc, parcelas);

        ResultadoConta repetido = reenvioSeExistir(lojaId, chaveNorm, impressao);
        if (repetido != null) {
            return repetido;
        }
        UUID existente = jdbc.sql("select id from conta_pagar where loja_id = :l and pedido_compra_id = :p")
                .param("l", lojaId).param("p", pedidoId).query(UUID.class).optional().orElse(null);
        if (existente != null) {
            throw new NegocioException(HttpStatus.CONFLICT, "OBRIGACAO_JA_GERADA",
                    "Este pedido já gerou a obrigação " + numeroDe(lojaId, existente) + ".");
        }
        if ("RASCUNHO".equals(pedido.status()) || "CANCELADO".equals(pedido.status())) {
            throw new NegocioException(HttpStatus.CONFLICT, "PEDIDO_NAO_FATURAVEL",
                    "Pedido " + pedido.status() + " não gera obrigação a pagar.");
        }
        String descFinal = desc != null ? desc : "Compra - pedido " + pedido.numero();
        return inserir(ator, COMPRA, pedidoId, pedido.fornecedorId(), descFinal, cat, doc, null, chaveNorm, impressao, parcelas);
    }

    /**
     * Gera a obrigação de uma compra registrada por documento do fornecedor sem pedido (#125). É compra, não despesa:
     * fica fora das despesas do resultado e a conferência de documentos a acompanha. A idempotência é a do documento
     * (chave própria por documento).
     */
    @Transactional
    public ResultadoConta gerarDeDocumento(SessaoUsuario ator, UUID fornecedorId, String chave, String descricao,
                                           String categoria, String documentoRef, List<ParcelaEntrada> entradas) {
        UUID lojaId = ator.lojaId();
        String chaveNorm = chaveValida(chave);
        List<ParcelaEntrada> parcelas = normalizarParcelas(entradas);
        String desc = EstoqueService.vazioParaNulo(descricao, 120, "DESCRICAO_INVALIDA");
        if (desc == null || desc.length() < 3) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "DESCRICAO_INVALIDA", "Informe a descrição da compra (3 a 120 caracteres).");
        }
        String cat = EstoqueService.vazioParaNulo(categoria, 40, "CATEGORIA_INVALIDA");
        String doc = EstoqueService.vazioParaNulo(documentoRef, 60, "DOCUMENTO_INVALIDO");
        if (fornecedorId != null) {
            Integer achou = jdbc.sql("select count(*) from fornecedor where id = :id and loja_id = :l")
                    .param("id", fornecedorId).param("l", lojaId).query(Integer.class).single();
            if (achou == 0) {
                throw new NegocioException(HttpStatus.NOT_FOUND, "FORNECEDOR_NAO_ENCONTRADO", "Fornecedor não encontrado nesta loja.");
            }
        }
        String impressao = impressao(COMPRA, null, fornecedorId, desc, cat, doc, parcelas);
        ResultadoConta repetido = reenvioSeExistir(lojaId, chaveNorm, impressao);
        if (repetido != null) {
            return repetido;
        }
        return inserir(ator, COMPRA, null, fornecedorId, desc, cat, doc, null, chaveNorm, impressao, parcelas);
    }

    /** Gera a obrigação de uma despesa (sem pedido de compra). */
    @Transactional
    public ResultadoConta gerarDespesa(SessaoUsuario ator, UUID fornecedorId, String chave, String descricao,
                                       String categoria, String documentoRef, LocalDate competencia,
                                       List<ParcelaEntrada> entradas) {
        UUID lojaId = ator.lojaId();
        String chaveNorm = chaveValida(chave);
        List<ParcelaEntrada> parcelas = normalizarParcelas(entradas);
        String desc = EstoqueService.vazioParaNulo(descricao, 120, "DESCRICAO_INVALIDA");
        if (desc == null || desc.length() < 3) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "DESCRICAO_INVALIDA",
                    "Informe a descrição da despesa (3 a 120 caracteres).");
        }
        String cat = EstoqueService.vazioParaNulo(categoria, 40, "CATEGORIA_INVALIDA");
        String doc = EstoqueService.vazioParaNulo(documentoRef, 60, "DOCUMENTO_INVALIDO");
        if (fornecedorId != null) {
            Integer achou = jdbc.sql("select count(*) from fornecedor where id = :id and loja_id = :l")
                    .param("id", fornecedorId).param("l", lojaId).query(Integer.class).single();
            if (achou == 0) {
                throw new NegocioException(HttpStatus.NOT_FOUND, "FORNECEDOR_NAO_ENCONTRADO",
                        "Fornecedor não encontrado nesta loja.");
            }
        }
        if (competencia != null && competencia.isAfter(hoje())) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "COMPETENCIA_FUTURA",
                    "A competência da despesa não pode ser futura.");
        }
        String impressao = impressao(DESPESA, null, fornecedorId, desc, cat, doc, parcelas);
        if (competencia != null) {
            impressao = hash(impressao + "|competencia=" + competencia);
        }
        ResultadoConta repetido = reenvioSeExistir(lojaId, chaveNorm, impressao);
        if (repetido != null) {
            return repetido;
        }
        // Despesa com competência em período fechado é lançamento direto: recusada (ajuste auditado, FIN-04).
        periodos.exigirAberto(lojaId, competencia);
        return inserir(ator, DESPESA, null, fornecedorId, desc, cat, doc, competencia, chaveNorm, impressao, parcelas);
    }

    /**
     * Obrigação de saldo de abertura (MIG-02): o saldo em aberto na data de corte, com o vencimento herdado da
     * origem. Fica fora de compras recebidas e de despesas (origem própria, sem competência); só o pagamento
     * (baixa) é saída de caixa. Chamado pela migração, que já validou o fornecedor.
     */
    @Transactional
    public UUID gerarAbertura(SessaoUsuario ator, UUID aberturaTituloId, UUID fornecedorId, String descricao,
                              String documentoRef, LocalDate vencimento, BigDecimal saldo) {
        UUID lojaId = ator.lojaId();
        BigDecimal v = valorMonetario(saldo);
        int numero = jdbc.sql("""
                insert into conta_pagar_contador (loja_id, ultimo) values (:l, 1)
                on conflict (loja_id) do update set ultimo = conta_pagar_contador.ultimo + 1
                returning ultimo
                """).param("l", lojaId).query(Integer.class).single();
        UUID id = UUID.randomUUID();
        String impressao = hash("ABERTURA|" + aberturaTituloId + "|" + fornecedorId + "|" + v.toPlainString() + "|" + vencimento);
        jdbc.sql("""
                insert into conta_pagar (id, loja_id, numero, origem, fornecedor_id, descricao, documento_ref,
                                         chave_operacao, impressao, valor_total, criado_por, abertura_titulo_id)
                values (:id, :l, :n, 'ABERTURA', :f, :d, :doc, :chave, :imp, :t, :u, :ab)
                """).param("id", id).param("l", lojaId).param("n", numero).param("f", fornecedorId)
                .param("d", descricao).param("doc", documentoRef).param("chave", "abertura-" + aberturaTituloId)
                .param("imp", impressao).param("t", v).param("u", ator.usuarioId()).param("ab", aberturaTituloId).update();
        jdbc.sql("""
                insert into conta_pagar_parcela (id, loja_id, conta_id, numero, vencimento, valor)
                values (:id, :l, :c, 1, :v, :valor)
                """).param("id", UUID.randomUUID()).param("l", lojaId).param("c", id).param("v", vencimento)
                .param("valor", v).update();
        return id;
    }

    private ResultadoConta inserir(SessaoUsuario ator, String origem, UUID pedidoId, UUID fornecedorId, String descricao,
                                   String categoria, String doc, LocalDate competencia, String chave, String impressao,
                                   List<ParcelaEntrada> parcelas) {
        UUID lojaId = ator.lojaId();
        BigDecimal total = parcelas.stream().map(ParcelaEntrada::valor).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (total.compareTo(MAX_VALOR) > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "VALOR_INVALIDO", "Valor total acima do limite.");
        }
        int numero = jdbc.sql("""
                insert into conta_pagar_contador (loja_id, ultimo) values (:l, 1)
                on conflict (loja_id) do update set ultimo = conta_pagar_contador.ultimo + 1
                returning ultimo
                """).param("l", lojaId).query(Integer.class).single();
        UUID id = UUID.randomUUID();
        int criado = jdbc.sql("""
                insert into conta_pagar (id, loja_id, numero, origem, pedido_compra_id, fornecedor_id, descricao,
                                         categoria, documento_ref, competencia, chave_operacao, impressao, valor_total,
                                         criado_por)
                values (:id, :l, :n, :o, :ped, :f, :d, :c, :doc, :comp, :chave, :imp, :t, :u)
                on conflict (loja_id, chave_operacao) do nothing
                """).param("id", id).param("l", lojaId).param("n", numero).param("o", origem).param("ped", pedidoId)
                .param("f", fornecedorId).param("d", descricao).param("c", categoria).param("doc", doc)
                .param("comp", competencia)
                .param("chave", chave).param("imp", impressao).param("t", total).param("u", ator.usuarioId()).update();
        if (criado == 0) {
            ResultadoConta repetido = reenvioSeExistir(lojaId, chave, impressao);
            if (repetido != null) {
                return repetido;
            }
            throw new IllegalStateException("Obrigação concorrente desapareceu");
        }
        int n = 1;
        for (ParcelaEntrada p : parcelas) {
            jdbc.sql("""
                    insert into conta_pagar_parcela (id, loja_id, conta_id, numero, vencimento, valor)
                    values (:id, :l, :c, :n, :v, :valor)
                    """).param("id", UUID.randomUUID()).param("l", lojaId).param("c", id).param("n", n++)
                    .param("v", p.vencimento()).param("valor", p.valor()).update();
        }
        auditoria.registrar(lojaId, ator.usuarioId(), "CONTA_PAGAR_GERADA", "CONTA_PAGAR", id.toString(),
                "numero=" + numero + " origem=" + origem + " parcelas=" + parcelas.size() + " valor=" + total.toPlainString()
                        + (pedidoId == null ? "" : " pedido=" + pedidoId) + " chave=" + chave);
        return new ResultadoConta(obter(lojaId, id), false);
    }

    /** A chave já existe: mesmo conteúdo devolve a obrigação original; outro conteúdo é conflito. */
    private ResultadoConta reenvioSeExistir(UUID lojaId, String chave, String impressao) {
        Existente e = jdbc.sql("select id, impressao, id as conta_id from conta_pagar where loja_id = :l and chave_operacao = :c")
                .param("l", lojaId).param("c", chave).query(Existente.class).optional().orElse(null);
        if (e == null) {
            return null;
        }
        if (!impressao.equals(e.impressao())) {
            throw new NegocioException(HttpStatus.CONFLICT, "CHAVE_OPERACAO_REUTILIZADA",
                    "Esta chave de operação já foi usada com outro conteúdo.");
        }
        return new ResultadoConta(obter(lojaId, e.id()), true);
    }

    // ---------- baixa (pagamento) e estorno ----------

    /** Registra um pagamento, parcial ou total, de uma parcela. */
    @Transactional
    public ResultadoBaixa pagar(SessaoUsuario ator, UUID contaId, UUID parcelaId, String chave, BigDecimal valor,
                                LocalDate data, String meio, String observacao) {
        UUID lojaId = ator.lojaId();
        String chaveNorm = chaveValida(chave);
        BigDecimal v = valorMonetario(valor);
        String m = meio == null ? "" : meio.trim().toUpperCase();
        if (!MEIOS.contains(m)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "MEIO_INVALIDO",
                    "Meio de pagamento inválido; use um destes: " + String.join(", ", new java.util.TreeSet<>(MEIOS)) + ".");
        }
        String obs = EstoqueService.vazioParaNulo(observacao, 200, "OBSERVACAO_INVALIDA");
        LocalDate hoje = hoje();
        LocalDate dia = data == null ? hoje : data;
        if (parcelaId == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PARCELA_OBRIGATORIA", "Informe a parcela.");
        }
        travar(lojaId, contaId);
        String impressao = hash("PAGAMENTO|" + contaId + "|" + parcelaId + "|" + v.toPlainString() + "|" + dia + "|" + m
                + "|" + (obs == null ? "" : obs));
        ResultadoBaixa repetido = reenvioBaixa(lojaId, chaveNorm, impressao, contaId);
        if (repetido != null) {
            return repetido;
        }
        if (dia.isAfter(hoje)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "DATA_FUTURA",
                    "A data do pagamento não pode ser futura; agende pelo vencimento da parcela.");
        }
        // Pagamento com data em período fechado é lançamento direto: recusado (ajuste auditado, FIN-04).
        periodos.exigirAberto(lojaId, dia);
        ParcelaLinha p = jdbc.sql("""
                select id, numero, vencimento, valor, valor_pago from conta_pagar_parcela
                where id = :p and conta_id = :c and loja_id = :l
                """).param("p", parcelaId).param("c", contaId).param("l", lojaId).query(ParcelaLinha.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "PARCELA_NAO_ENCONTRADA",
                        "Parcela não encontrada nesta obrigação."));
        BigDecimal saldo = p.valor().subtract(p.valorPago());
        if (v.compareTo(saldo) > 0) {
            throw new NegocioException(HttpStatus.UNPROCESSABLE_ENTITY, "VALOR_ACIMA_DO_SALDO",
                    "Valor acima do saldo da parcela (" + saldo.toPlainString() + ").");
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                insert into conta_pagar_baixa (id, loja_id, conta_id, parcela_id, tipo, valor, data_efetiva, meio,
                                               observacao, chave_operacao, impressao, operador_id)
                values (:id, :l, :c, :p, 'PAGAMENTO', :v, :d, :m, :obs, :chave, :imp, :u)
                """).param("id", id).param("l", lojaId).param("c", contaId).param("p", parcelaId).param("v", v)
                .param("d", dia).param("m", m).param("obs", obs).param("chave", chaveNorm).param("imp", impressao)
                .param("u", ator.usuarioId()).update();
        jdbc.sql("update conta_pagar_parcela set valor_pago = valor_pago + :v where id = :p and loja_id = :l")
                .param("v", v).param("p", parcelaId).param("l", lojaId).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "CONTA_PAGAR_BAIXA", "CONTA_PAGAR", contaId.toString(),
                "parcela=" + p.numero() + " valor=" + v.toPlainString() + " meio=" + m + " baixa=" + id
                        + " chave=" + chaveNorm);
        return new ResultadoBaixa(baixa(lojaId, id), obter(lojaId, contaId), false);
    }

    /** Estorna uma baixa de pagamento: devolve o valor ao saldo da parcela sem alterar a baixa original. */
    @Transactional
    public ResultadoBaixa estornar(SessaoUsuario ator, UUID contaId, UUID baixaId, String chave, String motivo) {
        UUID lojaId = ator.lojaId();
        String chaveNorm = chaveValida(chave);
        String mot = motivo == null ? "" : motivo.trim();
        if (mot.length() < 3 || mot.length() > 200) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "MOTIVO_OBRIGATORIO",
                    "Informe o motivo do estorno (3 a 200 caracteres).");
        }
        travar(lojaId, contaId);
        String impressao = hash("ESTORNO|" + contaId + "|" + baixaId + "|" + mot);
        ResultadoBaixa repetido = reenvioBaixa(lojaId, chaveNorm, impressao, contaId);
        if (repetido != null) {
            return repetido;
        }
        BaixaOrigem origem = jdbc.sql("""
                select id, parcela_id, tipo, valor from conta_pagar_baixa
                where id = :b and conta_id = :c and loja_id = :l
                """).param("b", baixaId).param("c", contaId).param("l", lojaId).query(BaixaOrigem.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "BAIXA_NAO_ENCONTRADA",
                        "Baixa não encontrada nesta obrigação."));
        if (!PAGAMENTO.equals(origem.tipo())) {
            throw new NegocioException(HttpStatus.CONFLICT, "BAIXA_NAO_ESTORNAVEL", "Só pagamentos podem ser estornados.");
        }
        Integer ja = jdbc.sql("select count(*) from conta_pagar_baixa where baixa_origem_id = :b and loja_id = :l")
                .param("b", baixaId).param("l", lojaId).query(Integer.class).single();
        if (ja > 0) {
            throw new NegocioException(HttpStatus.CONFLICT, "BAIXA_JA_ESTORNADA", "Esta baixa já foi estornada.");
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                insert into conta_pagar_baixa (id, loja_id, conta_id, parcela_id, tipo, valor, data_efetiva, observacao,
                                               chave_operacao, impressao, baixa_origem_id, operador_id)
                values (:id, :l, :c, :p, 'ESTORNO', :v, :d, :obs, :chave, :imp, :o, :u)
                """).param("id", id).param("l", lojaId).param("c", contaId).param("p", origem.parcelaId())
                .param("v", origem.valor()).param("d", hoje()).param("obs", mot).param("chave", chaveNorm)
                .param("imp", impressao).param("o", baixaId).param("u", ator.usuarioId()).update();
        jdbc.sql("update conta_pagar_parcela set valor_pago = valor_pago - :v where id = :p and loja_id = :l")
                .param("v", origem.valor()).param("p", origem.parcelaId()).param("l", lojaId).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "CONTA_PAGAR_ESTORNO", "CONTA_PAGAR", contaId.toString(),
                "baixa=" + baixaId + " valor=" + origem.valor().toPlainString() + " estorno=" + id + " motivo=" + mot
                        + " chave=" + chaveNorm);
        return new ResultadoBaixa(baixa(lojaId, id), obter(lojaId, contaId), false);
    }

    private ResultadoBaixa reenvioBaixa(UUID lojaId, String chave, String impressao, UUID contaId) {
        Existente e = jdbc.sql("""
                select id, impressao, conta_id from conta_pagar_baixa where loja_id = :l and chave_operacao = :c
                """).param("l", lojaId).param("c", chave).query(Existente.class).optional().orElse(null);
        if (e == null) {
            return null;
        }
        if (!impressao.equals(e.impressao()) || !contaId.equals(e.contaId())) {
            throw new NegocioException(HttpStatus.CONFLICT, "CHAVE_OPERACAO_REUTILIZADA",
                    "Esta chave de operação já foi usada com outro conteúdo.");
        }
        return new ResultadoBaixa(baixa(lojaId, e.id()), obter(lojaId, contaId), true);
    }

    // ---------- consulta ----------

    @Transactional(readOnly = true)
    public Conta obter(UUID lojaId, UUID id) {
        ContaLinha c = jdbc.sql(SELECT_CONTA + " where c.id = :id and c.loja_id = :l").param("id", id)
                .param("l", lojaId).query(ContaLinha.class).optional().orElseThrow(ContaPagarService::naoEncontrada);
        LocalDate hoje = hoje();
        List<Parcela> parcelas = jdbc.sql("""
                select id, numero, vencimento, valor, valor_pago from conta_pagar_parcela
                where conta_id = :c and loja_id = :l order by numero
                """).param("c", id).param("l", lojaId).query(ParcelaLinha.class).list().stream()
                .map(p -> parcela(p, hoje)).toList();
        List<Baixa> baixas = jdbc.sql("""
                select id, parcela_id, tipo, valor, data_efetiva, meio, observacao, baixa_origem_id, operador_id, criado_em
                from conta_pagar_baixa where conta_id = :c and loja_id = :l order by criado_em, id
                """).param("c", id).param("l", lojaId).query(Baixa.class).list();
        BigDecimal pago = parcelas.stream().map(Parcela::valorPago).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal saldo = c.valorTotal().subtract(pago);
        return new Conta(c.id(), c.numero(), c.origem(), c.pedidoCompraId(), c.fornecedorId(), c.fornecedorNome(),
                c.descricao(), c.categoria(), c.documentoRef(), c.valorTotal(), pago, saldo, situacao(pago, c.valorTotal()),
                c.criadoPor(), c.criadoEm(), parcelas, baixas);
    }

    @Transactional(readOnly = true)
    public List<ContaResumo> listar(UUID lojaId, String situacao, String origem, UUID fornecedorId,
                                    LocalDate vencimentoDe, LocalDate vencimentoAte, int limite, int deslocamento) {
        String sit = situacao == null || situacao.isBlank() ? null : situacao.trim().toUpperCase();
        if (sit != null && !Set.of(ABERTA, PARCIAL, QUITADA).contains(sit)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "SITUACAO_INVALIDA", "Situação desconhecida.");
        }
        String org = origem == null || origem.isBlank() ? null : origem.trim().toUpperCase();
        if (org != null && !Set.of(COMPRA, DESPESA, ABERTURA).contains(org)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "ORIGEM_INVALIDA", "Origem desconhecida.");
        }
        int lim = limite <= 0 ? LIMITE_PADRAO : Math.min(limite, LIMITE_MAXIMO);
        return jdbc.sql("""
                select * from (
                    select c.id, c.numero, c.origem, c.pedido_compra_id, c.fornecedor_id, f.nome as fornecedor_nome,
                           c.descricao, c.documento_ref, c.valor_total,
                           sum(p.valor_pago) as valor_pago, c.valor_total - sum(p.valor_pago) as saldo,
                           case when sum(p.valor_pago) = 0 then 'ABERTA'
                                when sum(p.valor_pago) = c.valor_total then 'QUITADA' else 'PARCIAL' end as situacao,
                           min(p.vencimento) filter (where p.valor_pago < p.valor) as proximo_vencimento,
                           c.criado_em,
                           bool_or(p.vencimento >= coalesce(cast(:vde as date), p.vencimento)
                                   and p.vencimento <= coalesce(cast(:vate as date), p.vencimento)) as no_periodo
                    from conta_pagar c
                    join conta_pagar_parcela p on p.conta_id = c.id and p.loja_id = c.loja_id
                    left join fornecedor f on f.id = c.fornecedor_id and f.loja_id = c.loja_id
                    where c.loja_id = :l and (cast(:org as varchar) is null or c.origem = :org)
                      and (cast(:f as uuid) is null or c.fornecedor_id = :f)
                    group by c.id, f.nome
                ) x
                where (cast(:sit as varchar) is null or situacao = :sit) and no_periodo
                order by numero desc limit :lim offset :off
                """).param("l", lojaId).param("org", org).param("f", fornecedorId).param("vde", vencimentoDe)
                .param("vate", vencimentoAte).param("sit", sit).param("lim", lim).param("off", Math.max(deslocamento, 0))
                .query(ContaResumo.class).list();
    }

    /**
     * Fluxo de saídas por dia. Realizado: pagamentos menos estornos na data efetiva da baixa. Previsto: saldo em
     * aberto das parcelas por vencimento, já com estornos devolvidos ao saldo. As entradas (vendas e recebimentos)
     * não fazem parte desta visão.
     */
    @Transactional(readOnly = true)
    public Fluxo fluxo(UUID lojaId, LocalDate de, LocalDate ate) {
        LocalDate hoje = hoje();
        LocalDate inicio = de == null ? hoje : de;
        LocalDate fim = ate == null ? inicio.plusDays(30) : ate;
        if (fim.isBefore(inicio)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PERIODO_INVALIDO", "A data final precede a inicial.");
        }
        if (ChronoUnit.DAYS.between(inicio, fim) + 1 > MAX_DIAS_FLUXO) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PERIODO_INVALIDO",
                    "O período do fluxo é de no máximo " + MAX_DIAS_FLUXO + " dias.");
        }
        TreeMap<LocalDate, BigDecimal[]> dias = new TreeMap<>(); // pago, estornado, previsto
        for (Linha l : jdbc.sql("""
                select data_efetiva as data,
                       coalesce(sum(valor) filter (where tipo = 'PAGAMENTO'), 0) as pago,
                       coalesce(sum(valor) filter (where tipo = 'ESTORNO'), 0) as estornado
                from conta_pagar_baixa where loja_id = :l and data_efetiva between :de and :ate
                group by data_efetiva
                """).param("l", lojaId).param("de", inicio).param("ate", fim).query(Linha.class).list()) {
            dias.computeIfAbsent(l.data(), d -> zeros())[0] = l.pago();
            dias.get(l.data())[1] = l.estornado();
        }
        for (Prevista p : jdbc.sql("""
                select vencimento as data, sum(valor - valor_pago) as valor from conta_pagar_parcela
                where loja_id = :l and valor_pago < valor and vencimento between :de and :ate
                group by vencimento
                """).param("l", lojaId).param("de", inicio).param("ate", fim).query(Prevista.class).list()) {
            dias.computeIfAbsent(p.data(), d -> zeros())[2] = p.valor();
        }
        BigDecimal vencido = jdbc.sql("""
                select coalesce(sum(valor - valor_pago), 0) from conta_pagar_parcela
                where loja_id = :l and valor_pago < valor and vencimento < :de
                """).param("l", lojaId).param("de", inicio).query(BigDecimal.class).single();
        List<FluxoDia> lista = new ArrayList<>();
        BigDecimal pago = BigDecimal.ZERO;
        BigDecimal estornado = BigDecimal.ZERO;
        BigDecimal previsto = BigDecimal.ZERO;
        for (var e : dias.entrySet()) {
            BigDecimal[] v = e.getValue();
            lista.add(new FluxoDia(e.getKey(), v[0], v[1], v[0].subtract(v[1]), v[2]));
            pago = pago.add(v[0]);
            estornado = estornado.add(v[1]);
            previsto = previsto.add(v[2]);
        }
        BigDecimal realizado = pago.subtract(estornado);
        return new Fluxo(inicio, fim, hoje, lista, new FluxoTotais(pago, estornado, realizado, previsto,
                realizado.add(previsto), vencido));
    }

    // ---------- apoio ----------

    private static BigDecimal[] zeros() {
        return new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO};
    }

    private void travar(UUID lojaId, UUID contaId) {
        jdbc.sql("select id from conta_pagar where id = :id and loja_id = :l for update").param("id", contaId)
                .param("l", lojaId).query(UUID.class).optional().orElseThrow(ContaPagarService::naoEncontrada);
    }

    private Baixa baixa(UUID lojaId, UUID id) {
        return jdbc.sql("""
                select id, parcela_id, tipo, valor, data_efetiva, meio, observacao, baixa_origem_id, operador_id, criado_em
                from conta_pagar_baixa where id = :id and loja_id = :l
                """).param("id", id).param("l", lojaId).query(Baixa.class).single();
    }

    private int numeroDe(UUID lojaId, UUID id) {
        return jdbc.sql("select numero from conta_pagar where id = :id and loja_id = :l").param("id", id)
                .param("l", lojaId).query(Integer.class).single();
    }

    private static Parcela parcela(ParcelaLinha p, LocalDate hoje) {
        BigDecimal saldo = p.valor().subtract(p.valorPago());
        return new Parcela(p.id(), p.numero(), p.vencimento(), p.valor(), p.valorPago(), saldo,
                situacao(p.valorPago(), p.valor()), saldo.signum() > 0 && p.vencimento().isBefore(hoje));
    }

    private static String situacao(BigDecimal pago, BigDecimal total) {
        if (pago.signum() == 0) {
            return ABERTA;
        }
        return pago.compareTo(total) >= 0 ? QUITADA : PARCIAL;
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

    /** Valida e ordena por vencimento; a ordem de envio não altera a numeração nem o resultado. */
    private static List<ParcelaEntrada> normalizarParcelas(List<ParcelaEntrada> entradas) {
        if (entradas == null || entradas.isEmpty() || entradas.size() > MAX_PARCELAS) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PARCELAS_INVALIDAS",
                    "Informe de 1 a " + MAX_PARCELAS + " parcelas.");
        }
        List<ParcelaEntrada> lista = new ArrayList<>();
        for (ParcelaEntrada e : entradas) {
            if (e == null || e.vencimento() == null) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "PARCELAS_INVALIDAS",
                        "Toda parcela precisa de vencimento e valor.");
            }
            lista.add(new ParcelaEntrada(e.vencimento(), valorMonetario(e.valor())));
        }
        lista.sort(Comparator.comparing(ParcelaEntrada::vencimento).thenComparing(ParcelaEntrada::valor));
        return List.copyOf(lista);
    }

    private static NegocioException naoEncontrada() {
        return new NegocioException(HttpStatus.NOT_FOUND, "CONTA_PAGAR_NAO_ENCONTRADA", "Conta a pagar não encontrada.");
    }

    private static String impressao(String origem, UUID pedidoId, UUID fornecedorId, String desc, String cat, String doc,
                                    List<ParcelaEntrada> parcelas) {
        StringBuilder sb = new StringBuilder(origem).append('|').append(pedidoId).append('|').append(fornecedorId)
                .append('|').append(desc == null ? "" : desc).append('|').append(cat == null ? "" : cat).append('|')
                .append(doc == null ? "" : doc);
        parcelas.forEach(p -> sb.append('|').append(p.vencimento()).append('=').append(p.valor().toPlainString()));
        return hash(sb.toString());
    }

    private static String hash(String base) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(base.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
