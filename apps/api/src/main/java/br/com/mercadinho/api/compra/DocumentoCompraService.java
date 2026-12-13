package br.com.mercadinho.api.compra;

import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.comum.NegocioException;
import br.com.mercadinho.api.estoque.EstoqueService;
import br.com.mercadinho.api.estoque.EstoqueService.ItemRecebido;
import br.com.mercadinho.api.financeiro.ContaPagarService;
import br.com.mercadinho.api.financeiro.ContaPagarService.ParcelaEntrada;
import br.com.mercadinho.api.financeiro.ContaPagarService.ResultadoConta;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Conferência documental de compras (COM-02). O documento do fornecedor é registrado uma única vez por fornecedor,
 * número e série (ou chave de acesso), mesmo sob reenvio e requisições simultâneas. A conferência confronta pedido,
 * documento e entrega física, grava cada divergência com a justificativa do operador e lança a entrada de estoque
 * uma só vez. A obrigação a pagar nasce do documento conferido, também uma só vez. Tudo ocorre sob bloqueio da linha
 * do documento, o que serializa conferência, obrigação e devoluções do mesmo documento.
 *
 * <p>A entrada é manual. A importação de XML está prevista (`origem`, `chaveAcesso`), mas depende de validação no
 * piloto e ainda não existe.
 */
@Service
public class DocumentoCompraService {

    public static final String REGISTRADO = "REGISTRADO";
    public static final String CONFERIDO = "CONFERIDO";
    public static final Set<String> STATUS = Set.of(REGISTRADO, CONFERIDO);

    private static final BigDecimal MAX_VALOR = new BigDecimal("99999999999.99");
    private static final int LIMITE_PADRAO = 50;
    private static final int LIMITE_MAXIMO = 200;

    public record ItemDocumentoEntrada(UUID produtoId, BigDecimal quantidade, BigDecimal custoUnitario) {
    }

    /** Linha da conferência: o que de fato chegou do item do documento (zero se não chegou) e a justificativa. */
    public record ItemConferencia(UUID documentoItemId, BigDecimal quantidadeEntregue, String lote, LocalDate validade,
                                  String justificativa) {
    }

    public record ItemDocumento(UUID id, UUID produtoId, String sku, String descricao, BigDecimal quantidade,
                                BigDecimal custoUnitario, BigDecimal valor, UUID pedidoItemId,
                                BigDecimal quantidadeEntregue, BigDecimal quantidadeDevolvida) {
    }

    public record Divergencia(UUID id, UUID documentoItemId, String tipo, BigDecimal esperado, BigDecimal encontrado,
                              String justificativa, UUID operadorId, OffsetDateTime criadoEm) {
    }

    public record Documento(UUID id, UUID fornecedorId, String fornecedorNome, String numero, String serie,
                            String chaveAcesso, String origem, LocalDate emissao, BigDecimal valorTotal,
                            BigDecimal valorItens, UUID pedidoCompraId, String observacao, String status,
                            UUID recebimentoId, UUID contaPagarId, UUID criadoPor, OffsetDateTime criadoEm,
                            UUID conferidoPor, OffsetDateTime conferidoEm, List<ItemDocumento> itens,
                            List<Divergencia> divergencias) {
    }

    public record DocumentoResumo(UUID id, UUID fornecedorId, String fornecedorNome, String numero, String serie,
                                  LocalDate emissao, BigDecimal valorTotal, UUID pedidoCompraId, String status,
                                  UUID contaPagarId, int divergencias, OffsetDateTime criadoEm) {
    }

    /** `repetido` é verdadeiro quando o documento (ou a conferência) já existia e nada foi lançado de novo. */
    public record ResultadoDocumento(Documento documento, boolean repetido) {
    }

    record DocumentoLinha(UUID id, UUID fornecedorId, String fornecedorNome, String numero, String serie,
                                  String chaveAcesso, String origem, LocalDate emissao, BigDecimal valorTotal,
                                  UUID pedidoCompraId, String observacao, String status, String impressao,
                                  String conferenciaImpressao, UUID recebimentoId, UUID contaPagarId, UUID criadoPor,
                                  OffsetDateTime criadoEm, UUID conferidoPor, OffsetDateTime conferidoEm) {
    }

    private record ItemLinha(UUID id, UUID produtoId, String sku, String descricao, BigDecimal quantidade,
                             BigDecimal custoUnitario, BigDecimal valor, UUID pedidoItemId,
                             BigDecimal quantidadeEntregue, BigDecimal quantidadeDevolvida) {
    }

    private record Existente(UUID id, String impressao) {
    }

    private record PedidoItemLinha(UUID id, UUID produtoId, BigDecimal custoUnitario, BigDecimal pendente) {
    }

    private record PedidoTrava(UUID fornecedorId, String status) {
    }

    private record ParcelaLinha(LocalDate vencimento, BigDecimal valor) {
    }

    private record Divergente(UUID itemId, String tipo, BigDecimal esperado, BigDecimal encontrado) {
    }

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;
    private final EstoqueService estoque;
    private final CompraService compras;
    private final ContaPagarService contas;

    public DocumentoCompraService(JdbcClient jdbc, AuditoriaService auditoria, EstoqueService estoque,
                                  CompraService compras, ContaPagarService contas) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
        this.estoque = estoque;
        this.compras = compras;
        this.contas = contas;
    }

    // ---------- registrar o documento ----------

    @Transactional
    public ResultadoDocumento registrar(SessaoUsuario ator, UUID fornecedorId, String numero, String serie,
                                        String chaveAcesso, LocalDate emissao, BigDecimal valorTotal, UUID pedidoId,
                                        String observacao, List<ItemDocumentoEntrada> entradas) {
        UUID lojaId = ator.lojaId();
        String num = numeroNormalizado(numero);
        String ser = serie == null ? "" : serie.trim();
        if (ser.length() > 10) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "SERIE_INVALIDA", "A série aceita até 10 caracteres.");
        }
        String chave = chaveAcesso == null || chaveAcesso.isBlank() ? null : chaveAcesso.trim();
        if (chave != null && !chave.matches("[0-9]{44}")) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CHAVE_ACESSO_INVALIDA",
                    "A chave de acesso tem 44 dígitos.");
        }
        if (fornecedorId == null || emissao == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "DOCUMENTO_INVALIDO",
                    "Informe o fornecedor e a data de emissão do documento.");
        }
        BigDecimal total = valorMonetario(valorTotal);
        String obs = EstoqueService.vazioParaNulo(observacao, 200, "OBSERVACAO_INVALIDA");
        List<ItemDocumentoEntrada> itens = normalizarItens(entradas);

        Integer forn = jdbc.sql("select count(*) from fornecedor where id = :id and loja_id = :l")
                .param("id", fornecedorId).param("l", lojaId).query(Integer.class).single();
        if (forn == 0) {
            throw new NegocioException(HttpStatus.NOT_FOUND, "FORNECEDOR_NAO_ENCONTRADO",
                    "Fornecedor não encontrado nesta loja.");
        }
        if (pedidoId != null) {
            UUID doFornecedor = jdbc.sql("select fornecedor_id from pedido_compra where id = :id and loja_id = :l")
                    .param("id", pedidoId).param("l", lojaId).query(UUID.class).optional()
                    .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "PEDIDO_NAO_ENCONTRADO",
                            "Pedido de compra não encontrado."));
            if (!doFornecedor.equals(fornecedorId)) {
                throw new NegocioException(HttpStatus.UNPROCESSABLE_ENTITY, "PEDIDO_DE_OUTRO_FORNECEDOR",
                        "O pedido informado é de outro fornecedor.");
            }
        }
        for (ItemDocumentoEntrada i : itens) {
            Integer achou = jdbc.sql("select count(*) from produto where id = :id and loja_id = :l")
                    .param("id", i.produtoId()).param("l", lojaId).query(Integer.class).single();
            if (achou == 0) {
                throw new NegocioException(HttpStatus.NOT_FOUND, "PRODUTO_NAO_ENCONTRADO",
                        "Produto do item não encontrado nesta loja.");
            }
        }
        String impressao = impressao(fornecedorId, num, ser, chave, emissao, total, pedidoId, itens);

        UUID id = UUID.randomUUID();
        // O índice único (loja, fornecedor, número, série) e o da chave de acesso garantem um só documento, inclusive
        // quando duas requisições idênticas chegam juntas: a segunda espera a primeira e não insere.
        int criado = jdbc.sql("""
                insert into documento_compra (id, loja_id, fornecedor_id, numero, serie, chave_acesso, origem, emissao,
                                              valor_total, pedido_compra_id, observacao, impressao, criado_por)
                values (:id, :l, :f, :n, :s, :c, 'MANUAL', :e, :t, :p, :o, :imp, :u)
                on conflict do nothing
                """).param("id", id).param("l", lojaId).param("f", fornecedorId).param("n", num).param("s", ser)
                .param("c", chave).param("e", emissao).param("t", total).param("p", pedidoId).param("o", obs)
                .param("imp", impressao).param("u", ator.usuarioId()).update();
        if (criado == 0) {
            Existente e = jdbc.sql("""
                    select id, impressao from documento_compra
                    where loja_id = :l and ((fornecedor_id = :f and lower(numero) = lower(:n) and lower(serie) = lower(:s))
                                            or (cast(:c as varchar) is not null and chave_acesso = :c))
                    """).param("l", lojaId).param("f", fornecedorId).param("n", num).param("s", ser).param("c", chave)
                    .query(Existente.class).optional().orElseThrow(() -> new IllegalStateException(
                            "Documento concorrente desapareceu"));
            if (!impressao.equals(e.impressao())) {
                throw new NegocioException(HttpStatus.CONFLICT, "DOCUMENTO_DUPLICADO",
                        "Este documento já foi registrado com outro conteúdo; confira número, série, chave e itens.");
            }
            return new ResultadoDocumento(obter(lojaId, e.id()), true);
        }
        for (ItemDocumentoEntrada i : itens) {
            jdbc.sql("""
                    insert into documento_compra_item (id, loja_id, documento_id, produto_id, quantidade, custo_unitario,
                                                       valor)
                    values (:id, :l, :d, :p, :q, :c, :v)
                    """).param("id", UUID.randomUUID()).param("l", lojaId).param("d", id).param("p", i.produtoId())
                    .param("q", i.quantidade()).param("c", i.custoUnitario()).param("v", valorLinha(i)).update();
        }
        auditoria.registrar(lojaId, ator.usuarioId(), "DOCUMENTO_COMPRA_REGISTRADO", "DOCUMENTO_COMPRA", id.toString(),
                "fornecedor=" + fornecedorId + " numero=" + num + " serie=" + ser + " valor=" + total.toPlainString()
                        + " itens=" + itens.size() + (pedidoId == null ? "" : " pedido=" + pedidoId));
        return new ResultadoDocumento(obter(lojaId, id), false);
    }

    // ---------- conferir pedido x documento x entrega ----------

    /**
     * Confronta o documento com o pedido (se houver) e com o que chegou, grava as divergências com justificativa e
     * lança a entrada de estoque do que foi entregue. Só ocorre uma vez por documento: repetir a mesma conferência
     * devolve o resultado original, sem nova entrada; outra conferência é recusada.
     */
    @Transactional
    public ResultadoDocumento conferir(SessaoUsuario ator, UUID documentoId, String observacao,
                                       String justificativaTotal, List<ItemConferencia> conferencia) {
        UUID lojaId = ator.lojaId();
        String obs = EstoqueService.vazioParaNulo(observacao, 200, "OBSERVACAO_INVALIDA");
        String justTotal = justificativa(justificativaTotal);
        DocumentoLinha doc = travar(lojaId, documentoId);
        List<ItemLinha> itens = carregarItens(lojaId, documentoId);
        Map<UUID, ItemConferencia> porItem = normalizarConferencia(conferencia, itens);
        String impressao = impressaoConferencia(documentoId, obs, justTotal, porItem);

        if (CONFERIDO.equals(doc.status())) {
            if (!impressao.equals(doc.conferenciaImpressao())) {
                throw new NegocioException(HttpStatus.CONFLICT, "DOCUMENTO_JA_CONFERIDO",
                        "Este documento já foi conferido com outro conteúdo; ajustes entram como devolução ou ajuste.");
            }
            return new ResultadoDocumento(obter(lojaId, documentoId), true);
        }

        UUID pedidoId = doc.pedidoCompraId();
        Map<UUID, PedidoItemLinha> pedidoPorProduto = new HashMap<>();
        if (pedidoId != null) {
            PedidoTrava p = jdbc.sql("select fornecedor_id, status from pedido_compra where id = :id and loja_id = :l for update")
                    .param("id", pedidoId).param("l", lojaId).query(PedidoTrava.class).single();
            if (!CompraService.APROVADO.equals(p.status()) && !CompraService.PARCIAL.equals(p.status())) {
                throw new NegocioException(HttpStatus.CONFLICT, "PEDIDO_NAO_RECEBIVEL",
                        "Pedido " + p.status() + " não recebe entregas.");
            }
            jdbc.sql("""
                    select id, produto_id, custo_unitario,
                           greatest(quantidade - quantidade_recebida - quantidade_cancelada, 0) as pendente
                    from pedido_compra_item where pedido_id = :p and loja_id = :l
                    """).param("p", pedidoId).param("l", lojaId).query(PedidoItemLinha.class).list()
                    .forEach(i -> pedidoPorProduto.put(i.produtoId(), i));
        }

        // Confronto: divergências por item e do total. Qualquer uma exige justificativa do item (ou do total).
        List<Divergente> divergencias = new ArrayList<>();
        Map<UUID, List<String>> tiposPorItem = new HashMap<>();
        for (ItemLinha i : itens) {
            ItemConferencia c = porItem.get(i.id());
            PedidoItemLinha p = pedidoPorProduto.get(i.produtoId());
            List<String> tipos = new ArrayList<>();
            if (pedidoId != null && p == null) {
                divergencias.add(new Divergente(i.id(), "ITEM_FORA_DO_PEDIDO", null, i.quantidade()));
                tipos.add("ITEM_FORA_DO_PEDIDO");
            }
            if (p != null) {
                if (i.quantidade().compareTo(p.pendente()) > 0) {
                    divergencias.add(new Divergente(i.id(), "QUANTIDADE_DOCUMENTO_PEDIDO", p.pendente(), i.quantidade()));
                    tipos.add("QUANTIDADE_DOCUMENTO_PEDIDO");
                }
                if (i.custoUnitario().compareTo(p.custoUnitario()) != 0) {
                    divergencias.add(new Divergente(i.id(), "CUSTO_DOCUMENTO_PEDIDO", p.custoUnitario(), i.custoUnitario()));
                    tipos.add("CUSTO_DOCUMENTO_PEDIDO");
                }
            }
            if (c.quantidadeEntregue().compareTo(i.quantidade()) != 0) {
                divergencias.add(new Divergente(i.id(), "QUANTIDADE_ENTREGA_DOCUMENTO", i.quantidade(), c.quantidadeEntregue()));
                tipos.add("QUANTIDADE_ENTREGA_DOCUMENTO");
            }
            if (!tipos.isEmpty() && c.justificativa() == null) {
                throw new NegocioException(HttpStatus.UNPROCESSABLE_ENTITY, "JUSTIFICATIVA_OBRIGATORIA",
                        "O item " + i.sku() + " diverge (" + String.join(", ", tipos) + ") e exige justificativa.");
            }
            tiposPorItem.put(i.id(), tipos);
        }
        BigDecimal valorItens = itens.stream().map(ItemLinha::valor).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (valorItens.compareTo(doc.valorTotal()) != 0) {
            if (justTotal == null) {
                throw new NegocioException(HttpStatus.UNPROCESSABLE_ENTITY, "JUSTIFICATIVA_OBRIGATORIA",
                        "O total do documento (" + doc.valorTotal().toPlainString() + ") difere da soma dos itens ("
                                + valorItens.toPlainString() + "); informe a justificativa do total (frete, ajustes).");
            }
            divergencias.add(new Divergente(null, "TOTAL_DOCUMENTO", valorItens, doc.valorTotal()));
        }

        // Entrada de estoque do que chegou, numa única entrada por documento (a chave deriva do documento).
        boolean algumaEntrega = porItem.values().stream().anyMatch(c -> c.quantidadeEntregue().signum() > 0);
        UUID recebimentoId = null;
        Map<UUID, BigDecimal> totais = new TreeMap<>();
        Map<UUID, BigDecimal> recebidoNoPedido = new HashMap<>();
        if (algumaEntrega) {
            recebimentoId = UUID.randomUUID();
            String ref = doc.numero() + (doc.serie().isEmpty() ? "" : "/" + doc.serie());
            jdbc.sql("""
                    insert into recebimento (id, loja_id, chave_operacao, impressao, fornecedor_id, documento_ref,
                                             observacao, operador_id, pedido_compra_id)
                    values (:id, :l, :chave, :imp, :f, :doc, :obs, :op, :ped)
                    """).param("id", recebimentoId).param("l", lojaId).param("chave", "DOC-" + documentoId)
                    .param("imp", impressao).param("f", doc.fornecedorId()).param("doc", ref).param("obs", obs)
                    .param("op", ator.usuarioId()).param("ped", pedidoId).update();
        }
        for (ItemLinha i : itens) {
            ItemConferencia c = porItem.get(i.id());
            PedidoItemLinha p = pedidoPorProduto.get(i.produtoId());
            UUID recebimentoItemId = null;
            if (c.quantidadeEntregue().signum() > 0) {
                String divRecebimento = null;
                if (p != null) {
                    List<String> t = new ArrayList<>();
                    if (c.quantidadeEntregue().compareTo(p.pendente()) > 0) {
                        t.add("QUANTIDADE");
                    }
                    if (i.custoUnitario().compareTo(p.custoUnitario()) != 0) {
                        t.add("CUSTO");
                    }
                    divRecebimento = t.isEmpty() ? null : String.join(",", t);
                }
                estoque.lancarItem(ator, recebimentoId, new ItemRecebido(i.produtoId(), c.quantidadeEntregue(),
                        i.custoUnitario(), c.lote(), c.validade()), p == null ? null : p.id(), divRecebimento,
                        divRecebimento == null ? null : c.justificativa());
                recebimentoItemId = jdbc.sql("select id from recebimento_item where recebimento_id = :r and produto_id = :p and loja_id = :l")
                        .param("r", recebimentoId).param("p", i.produtoId()).param("l", lojaId).query(UUID.class).single();
                totais.merge(i.produtoId(), c.quantidadeEntregue(), BigDecimal::add);
                if (p != null) {
                    recebidoNoPedido.merge(p.id(), c.quantidadeEntregue(), BigDecimal::add);
                }
            }
            jdbc.sql("""
                    update documento_compra_item set pedido_item_id = :pi, quantidade_entregue = :q,
                                                     recebimento_item_id = :ri
                    where id = :id and loja_id = :l
                    """).param("pi", p == null ? null : p.id()).param("q", c.quantidadeEntregue())
                    .param("ri", recebimentoItemId).param("id", i.id()).param("l", lojaId).update();
        }
        if (algumaEntrega) {
            estoque.somarSaldos(lojaId, totais);
        }
        if (pedidoId != null && !recebidoNoPedido.isEmpty()) {
            compras.acumularEntrega(lojaId, pedidoId, recebidoNoPedido);
        }
        for (Divergente d : divergencias) {
            String just = d.itemId() == null ? justTotal : porItem.get(d.itemId()).justificativa();
            jdbc.sql("""
                    insert into documento_compra_divergencia (id, loja_id, documento_id, documento_item_id, tipo,
                                                              esperado, encontrado, justificativa, operador_id)
                    values (:id, :l, :d, :i, :t, :e, :f, :j, :u)
                    """).param("id", UUID.randomUUID()).param("l", lojaId).param("d", documentoId)
                    .param("i", d.itemId()).param("t", d.tipo()).param("e", d.esperado()).param("f", d.encontrado())
                    .param("j", just).param("u", ator.usuarioId()).update();
        }
        jdbc.sql("""
                update documento_compra set status = 'CONFERIDO', conferencia_impressao = :imp, recebimento_id = :r,
                                            conferido_por = :u, conferido_em = now()
                where id = :id and loja_id = :l
                """).param("imp", impressao).param("r", recebimentoId).param("u", ator.usuarioId())
                .param("id", documentoId).param("l", lojaId).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "DOCUMENTO_COMPRA_CONFERIDO", "DOCUMENTO_COMPRA",
                documentoId.toString(), "numero=" + doc.numero() + " divergencias=" + divergencias.size()
                        + " recebimento=" + recebimentoId + (pedidoId == null ? "" : " pedido=" + pedidoId));
        return new ResultadoDocumento(obter(lojaId, documentoId), false);
    }

    // ---------- obrigação a pagar do documento ----------

    /**
     * Gera a obrigação do documento conferido, uma única vez. Com pedido, vale a regra do FIN-01 (um pedido, uma
     * obrigação); sem pedido, nasce como despesa de compra do fornecedor. A soma das parcelas deve ser o total do
     * documento. Repetir a mesma solicitação devolve a obrigação original; outra divisão é recusada.
     */
    @Transactional
    public ResultadoConta gerarObrigacao(SessaoUsuario ator, UUID documentoId, String categoria,
                                         List<ParcelaEntrada> parcelas) {
        UUID lojaId = ator.lojaId();
        DocumentoLinha doc = travar(lojaId, documentoId);
        if (parcelas == null || parcelas.isEmpty()) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PARCELAS_INVALIDAS", "Informe ao menos uma parcela.");
        }
        BigDecimal soma = BigDecimal.ZERO;
        for (ParcelaEntrada p : parcelas) {
            if (p == null || p.valor() == null || p.vencimento() == null) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "PARCELAS_INVALIDAS",
                        "Toda parcela precisa de vencimento e valor.");
            }
            soma = soma.add(p.valor());
        }
        if (doc.contaPagarId() != null) {
            if (!mesmasParcelas(lojaId, doc.contaPagarId(), parcelas)) {
                throw new NegocioException(HttpStatus.CONFLICT, "OBRIGACAO_JA_GERADA",
                        "Este documento já gerou a obrigação " + doc.contaPagarId() + " com outra divisão.");
            }
            return new ResultadoConta(contas.obter(lojaId, doc.contaPagarId()), true);
        }
        if (!CONFERIDO.equals(doc.status())) {
            throw new NegocioException(HttpStatus.CONFLICT, "DOCUMENTO_NAO_CONFERIDO",
                    "Confira a entrega do documento antes de gerar a obrigação a pagar.");
        }
        if (soma.compareTo(doc.valorTotal()) != 0) {
            throw new NegocioException(HttpStatus.UNPROCESSABLE_ENTITY, "PARCELAS_DIVERGEM_DO_DOCUMENTO",
                    "A soma das parcelas (" + soma.toPlainString() + ") deve ser o total do documento ("
                            + doc.valorTotal().toPlainString() + ").");
        }
        String ref = doc.numero() + (doc.serie().isEmpty() ? "" : "/" + doc.serie());
        String descricao = "Compra - documento " + ref;
        String chave = "DOC-OBR-" + documentoId;
        ResultadoConta r = doc.pedidoCompraId() != null
                ? contas.gerarDeCompra(ator, doc.pedidoCompraId(), chave, descricao, categoria, ref, parcelas)
                : contas.gerarDespesa(ator, doc.fornecedorId(), chave, descricao,
                        categoria == null || categoria.isBlank() ? "COMPRA" : categoria, ref, null, parcelas);
        jdbc.sql("update documento_compra set conta_pagar_id = :c where id = :id and loja_id = :l")
                .param("c", r.conta().id()).param("id", documentoId).param("l", lojaId).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "DOCUMENTO_COMPRA_OBRIGACAO", "DOCUMENTO_COMPRA",
                documentoId.toString(), "conta=" + r.conta().id() + " valor=" + soma.toPlainString()
                        + " parcelas=" + parcelas.size());
        return r;
    }

    private boolean mesmasParcelas(UUID lojaId, UUID contaId, List<ParcelaEntrada> pedidas) {
        List<String> existentes = jdbc.sql("""
                select vencimento, valor from conta_pagar_parcela where conta_id = :c and loja_id = :l
                """).param("c", contaId).param("l", lojaId).query(ParcelaLinha.class).list().stream()
                .map(p -> p.vencimento() + "=" + p.valor().setScale(2, RoundingMode.HALF_UP).toPlainString()).sorted().toList();
        List<String> novas = pedidas.stream()
                .map(p -> p.vencimento() + "=" + p.valor().setScale(2, RoundingMode.HALF_UP).toPlainString()).sorted().toList();
        return existentes.equals(novas);
    }

    // ---------- consulta ----------

    @Transactional(readOnly = true)
    public Documento obter(UUID lojaId, UUID id) {
        DocumentoLinha d = jdbc.sql(SELECT + " where d.id = :id and d.loja_id = :l").param("id", id).param("l", lojaId)
                .query(DocumentoLinha.class).optional().orElseThrow(DocumentoCompraService::naoEncontrado);
        List<ItemLinha> itens = carregarItens(lojaId, id);
        List<Divergencia> divergencias = jdbc.sql("""
                select id, documento_item_id, tipo, esperado, encontrado, justificativa, operador_id, criado_em
                from documento_compra_divergencia where documento_id = :d and loja_id = :l order by criado_em, id
                """).param("d", id).param("l", lojaId).query(Divergencia.class).list();
        BigDecimal valorItens = itens.stream().map(ItemLinha::valor).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Documento(d.id(), d.fornecedorId(), d.fornecedorNome(), d.numero(), d.serie(), d.chaveAcesso(),
                d.origem(), d.emissao(), d.valorTotal(), valorItens, d.pedidoCompraId(), d.observacao(), d.status(),
                d.recebimentoId(), d.contaPagarId(), d.criadoPor(), d.criadoEm(), d.conferidoPor(), d.conferidoEm(),
                itens.stream().map(i -> new ItemDocumento(i.id(), i.produtoId(), i.sku(), i.descricao(), i.quantidade(),
                        i.custoUnitario(), i.valor(), i.pedidoItemId(), i.quantidadeEntregue(),
                        i.quantidadeDevolvida())).toList(), divergencias);
    }

    @Transactional(readOnly = true)
    public List<DocumentoResumo> listar(UUID lojaId, String status, UUID fornecedorId, Boolean comDivergencia,
                                        int limite, int deslocamento) {
        String st = status == null || status.isBlank() ? null : status.trim().toUpperCase();
        if (st != null && !STATUS.contains(st)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "STATUS_INVALIDO", "Situação de documento desconhecida.");
        }
        int lim = limite <= 0 ? LIMITE_PADRAO : Math.min(limite, LIMITE_MAXIMO);
        return jdbc.sql("""
                select d.id, d.fornecedor_id, f.nome as fornecedor_nome, d.numero, d.serie, d.emissao, d.valor_total,
                       d.pedido_compra_id, d.status, d.conta_pagar_id,
                       (select count(*) from documento_compra_divergencia v where v.documento_id = d.id)::int as divergencias,
                       d.criado_em
                from documento_compra d join fornecedor f on f.id = d.fornecedor_id and f.loja_id = d.loja_id
                where d.loja_id = :l and (cast(:st as varchar) is null or d.status = :st)
                  and (cast(:f as uuid) is null or d.fornecedor_id = :f)
                  and (cast(:dv as boolean) is null
                       or (exists (select 1 from documento_compra_divergencia v where v.documento_id = d.id)) = :dv)
                order by d.criado_em desc, d.id limit :lim offset :off
                """).param("l", lojaId).param("st", st).param("f", fornecedorId).param("dv", comDivergencia)
                .param("lim", lim).param("off", Math.max(deslocamento, 0)).query(DocumentoResumo.class).list();
    }

    // ---------- apoio ----------

    private static final String SELECT = """
            select d.id, d.fornecedor_id, f.nome as fornecedor_nome, d.numero, d.serie, d.chave_acesso, d.origem,
                   d.emissao, d.valor_total, d.pedido_compra_id, d.observacao, d.status, d.impressao,
                   d.conferencia_impressao, d.recebimento_id, d.conta_pagar_id, d.criado_por, d.criado_em,
                   d.conferido_por, d.conferido_em
            from documento_compra d join fornecedor f on f.id = d.fornecedor_id and f.loja_id = d.loja_id
            """;

    /** Bloqueia a linha do documento até o fim da transação; serializa conferência, obrigação e devoluções. */
    DocumentoLinha travar(UUID lojaId, UUID id) {
        return jdbc.sql(SELECT + " where d.id = :id and d.loja_id = :l for update of d").param("id", id)
                .param("l", lojaId).query(DocumentoLinha.class).optional().orElseThrow(DocumentoCompraService::naoEncontrado);
    }

    private List<ItemLinha> carregarItens(UUID lojaId, UUID documentoId) {
        return jdbc.sql("""
                select i.id, i.produto_id, p.sku, p.descricao, i.quantidade, i.custo_unitario, i.valor,
                       i.pedido_item_id, i.quantidade_entregue, i.quantidade_devolvida
                from documento_compra_item i join produto p on p.id = i.produto_id and p.loja_id = i.loja_id
                where i.documento_id = :d and i.loja_id = :l order by p.sku, i.id
                """).param("d", documentoId).param("l", lojaId).query(ItemLinha.class).list();
    }

    private Map<UUID, ItemConferencia> normalizarConferencia(List<ItemConferencia> conferencia, List<ItemLinha> itens) {
        if (conferencia == null || conferencia.size() != itens.size()) {
            throw new NegocioException(HttpStatus.UNPROCESSABLE_ENTITY, "CONFERENCIA_INCOMPLETA",
                    "Informe a quantidade entregue de todos os " + itens.size() + " itens do documento (zero se não chegou).");
        }
        Set<UUID> ids = new java.util.HashSet<>();
        itens.forEach(i -> ids.add(i.id()));
        Map<UUID, ItemConferencia> mapa = new LinkedHashMap<>();
        for (ItemConferencia c : conferencia) {
            if (c == null || c.documentoItemId() == null || !ids.contains(c.documentoItemId())) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "ITEM_DOCUMENTO_INVALIDO",
                        "Item da conferência não pertence a este documento.");
            }
            BigDecimal q = c.quantidadeEntregue();
            if (q == null || q.signum() < 0 || q.stripTrailingZeros().scale() > 3
                    || q.compareTo(new BigDecimal("99999999999.999")) > 0) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "QUANTIDADE_INVALIDA",
                        "A quantidade entregue deve ser zero ou mais, com no máximo 3 casas decimais.");
            }
            String lote = EstoqueService.vazioParaNulo(c.lote(), 40, "LOTE_INVALIDO");
            ItemConferencia n = new ItemConferencia(c.documentoItemId(), q.setScale(3), lote, c.validade(),
                    justificativa(c.justificativa()));
            if (mapa.put(n.documentoItemId(), n) != null) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "ITEM_DUPLICADO",
                        "Cada item do documento aparece uma única vez na conferência.");
            }
        }
        return mapa;
    }

    private static String justificativa(String texto) {
        String j = EstoqueService.vazioParaNulo(texto, 200, "JUSTIFICATIVA_INVALIDA");
        return j == null || j.length() < 3 ? null : j;
    }

    private static String numeroNormalizado(String numero) {
        String n = numero == null ? "" : numero.trim();
        if (n.matches("[0-9]+")) {
            n = n.replaceFirst("^0+", "");
        }
        if (n.isEmpty() || n.length() > 30) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "NUMERO_INVALIDO",
                    "Informe o número do documento (até 30 caracteres, diferente de zero).");
        }
        return n;
    }

    private static BigDecimal valorMonetario(BigDecimal valor) {
        if (valor == null || valor.signum() <= 0 || valor.stripTrailingZeros().scale() > 2
                || valor.compareTo(MAX_VALOR) > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "VALOR_INVALIDO",
                    "Informe o total do documento maior que zero, com até 2 casas decimais.");
        }
        return valor.setScale(2, RoundingMode.UNNECESSARY);
    }

    /** Valor da linha do documento: quantidade x custo, 2 casas, meio para cima (a regra de arredondamento da loja). */
    static BigDecimal valorLinha(ItemDocumentoEntrada i) {
        return i.quantidade().multiply(i.custoUnitario()).setScale(2, RoundingMode.HALF_UP);
    }

    private List<ItemDocumentoEntrada> normalizarItens(List<ItemDocumentoEntrada> entradas) {
        if (entradas == null || entradas.isEmpty() || entradas.size() > EstoqueService.MAX_ITENS) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "ITENS_INVALIDOS",
                    "Informe de 1 a " + EstoqueService.MAX_ITENS + " itens.");
        }
        Map<UUID, ItemDocumentoEntrada> porProduto = new LinkedHashMap<>();
        for (ItemDocumentoEntrada e : entradas) {
            if (e == null) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "ITENS_INVALIDOS", "Item do documento ausente.");
            }
            ItemRecebido n = EstoqueService.normalizar(new ItemRecebido(e.produtoId(), e.quantidade(),
                    e.custoUnitario(), null, null));
            if (porProduto.put(n.produtoId(), new ItemDocumentoEntrada(n.produtoId(), n.quantidade(),
                    n.custoUnitario())) != null) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "ITEM_DUPLICADO",
                        "Cada produto aparece uma única vez no documento.");
            }
        }
        return List.copyOf(porProduto.values());
    }

    private static NegocioException naoEncontrado() {
        return new NegocioException(HttpStatus.NOT_FOUND, "DOCUMENTO_NAO_ENCONTRADO",
                "Documento de compra não encontrado.");
    }

    private static String impressao(UUID fornecedorId, String numero, String serie, String chave, LocalDate emissao,
                                    BigDecimal total, UUID pedidoId, List<ItemDocumentoEntrada> itens) {
        List<String> linhas = new ArrayList<>();
        for (ItemDocumentoEntrada i : itens) {
            linhas.add(i.produtoId() + "|" + i.quantidade().toPlainString() + "|" + i.custoUnitario().toPlainString());
        }
        linhas.sort(Comparator.naturalOrder());
        return hash("DOC\n" + fornecedorId + "\n" + numero.toLowerCase() + "\n" + serie.toLowerCase() + "\n"
                + (chave == null ? "" : chave) + "\n" + emissao + "\n" + total.toPlainString() + "\n"
                + (pedidoId == null ? "" : pedidoId) + "\n" + String.join("\n", linhas));
    }

    private static String impressaoConferencia(UUID documentoId, String obs, String justTotal,
                                               Map<UUID, ItemConferencia> porItem) {
        List<String> linhas = new ArrayList<>();
        for (ItemConferencia c : porItem.values()) {
            linhas.add(c.documentoItemId() + "|" + c.quantidadeEntregue().toPlainString() + "|"
                    + (c.lote() == null ? "" : c.lote()) + "|" + (c.validade() == null ? "" : c.validade()) + "|"
                    + (c.justificativa() == null ? "" : c.justificativa()));
        }
        linhas.sort(Comparator.naturalOrder());
        return hash("CONF\n" + documentoId + "\n" + (obs == null ? "" : obs) + "\n" + (justTotal == null ? "" : justTotal)
                + "\n" + String.join("\n", linhas));
    }

    static String hash(String base) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(base.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
