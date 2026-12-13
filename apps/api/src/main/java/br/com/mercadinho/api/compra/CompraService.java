package br.com.mercadinho.api.compra;

import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.catalogo.Unidade;
import br.com.mercadinho.api.comum.NegocioException;
import br.com.mercadinho.api.estoque.EstoqueService;
import br.com.mercadinho.api.estoque.EstoqueService.ItemRecebido;
import br.com.mercadinho.api.estoque.EstoqueService.Recebimento;
import br.com.mercadinho.api.estoque.EstoqueService.ResultadoRecebimento;
import java.math.BigDecimal;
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
 * Pedidos de compra (COM-01). O pedido nasce em rascunho, é aprovado e então recebe entregas parciais; cada
 * entrega reaproveita o recebimento de estoque (mesma chave de operação, mesmo saldo e movimentos) e acumula o
 * recebido no item do pedido. Quantidade acima do saldo pendente ou custo diferente do pedido exigem
 * justificativa. Cancelar o saldo pendente apenas marca o pedido e os itens: nenhum recebimento é alterado.
 * Toda alteração de um pedido ocorre sob bloqueio da linha do pedido, o que serializa entregas simultâneas.
 */
@Service
public class CompraService {

    public static final String RASCUNHO = "RASCUNHO";
    public static final String APROVADO = "APROVADO";
    public static final String PARCIAL = "PARCIAL";
    public static final String RECEBIDO = "RECEBIDO";
    public static final String SALDO_CANCELADO = "SALDO_CANCELADO";
    public static final String CANCELADO = "CANCELADO";

    public record ItemPedidoEntrada(UUID produtoId, BigDecimal quantidade, BigDecimal custoUnitario) {
    }

    public record ItemPedido(UUID id, UUID produtoId, String sku, String descricao, Unidade unidade,
                             BigDecimal quantidade, BigDecimal custoUnitario, BigDecimal quantidadeRecebida,
                             BigDecimal quantidadeCancelada, BigDecimal quantidadePendente) {
    }

    public record RecebimentoResumo(UUID id, String documentoRef, UUID operadorId, OffsetDateTime confirmadoEm) {
    }

    public record Pedido(UUID id, int numero, UUID fornecedorId, String fornecedorNome, String status,
                         LocalDate previsaoEntrega, String observacao, BigDecimal valorTotal, UUID criadoPor,
                         OffsetDateTime criadoEm, UUID aprovadoPor, OffsetDateTime aprovadoEm, UUID canceladoPor,
                         OffsetDateTime canceladoEm, String cancelamentoMotivo, List<ItemPedido> itens,
                         List<RecebimentoResumo> recebimentos) {
    }

    public record PedidoResumo(UUID id, int numero, UUID fornecedorId, String fornecedorNome, String status,
                               LocalDate previsaoEntrega, BigDecimal valorTotal, OffsetDateTime criadoEm) {
    }

    /** Linha de uma entrega: o item do pedido, o que chegou e, se divergir, a justificativa. */
    public record ItemEntrega(UUID pedidoItemId, BigDecimal quantidade, BigDecimal custoUnitario, String lote,
                              LocalDate validade, String justificativa) {
    }

    private record PedidoLinha(UUID id, int numero, UUID fornecedorId, String fornecedorNome, String status,
                               LocalDate previsaoEntrega, String observacao, UUID criadoPor, OffsetDateTime criadoEm,
                               UUID aprovadoPor, OffsetDateTime aprovadoEm, UUID canceladoPor,
                               OffsetDateTime canceladoEm, String cancelamentoMotivo) {
    }

    private record ItemLinha(UUID id, UUID produtoId, Unidade unidade, BigDecimal quantidade,
                             BigDecimal custoUnitario, BigDecimal quantidadeRecebida, BigDecimal quantidadeCancelada) {
        BigDecimal pendente() {
            return quantidade.subtract(quantidadeRecebida).subtract(quantidadeCancelada).max(BigDecimal.ZERO);
        }
    }

    private record RecebimentoExistente(UUID id, String impressao, UUID pedidoCompraId) {
    }

    private record ProdutoLinha(UUID id, Unidade unidade, boolean ativo) {
    }

    private static final String SELECT_PEDIDO = """
            select p.id, p.numero, p.fornecedor_id, f.nome as fornecedor_nome, p.status, p.previsao_entrega,
                   p.observacao, p.criado_por, p.criado_em, p.aprovado_por, p.aprovado_em, p.cancelado_por,
                   p.cancelado_em, p.cancelamento_motivo
            from pedido_compra p join fornecedor f on f.id = p.fornecedor_id and f.loja_id = p.loja_id
            """;

    private static final int LIMITE_PADRAO = 50;
    private static final int LIMITE_MAXIMO = 200;
    private static final Set<String> STATUS = Set.of(RASCUNHO, APROVADO, PARCIAL, RECEBIDO, SALDO_CANCELADO, CANCELADO);

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;
    private final EstoqueService estoque;

    public CompraService(JdbcClient jdbc, AuditoriaService auditoria, EstoqueService estoque) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
        this.estoque = estoque;
    }

    // ---------- pedido: criar, editar, aprovar, cancelar ----------

    @Transactional
    public Pedido criar(SessaoUsuario ator, UUID fornecedorId, LocalDate previsaoEntrega, String observacao,
                        List<ItemPedidoEntrada> entradas) {
        UUID lojaId = ator.lojaId();
        String obs = EstoqueService.vazioParaNulo(observacao, 200, "OBSERVACAO_INVALIDA");
        List<ItemPedidoEntrada> itens = normalizarItens(entradas);
        exigirFornecedorAtivo(lojaId, fornecedorId);
        int numero = jdbc.sql("""
                insert into pedido_compra_contador (loja_id, ultimo) values (:l, 1)
                on conflict (loja_id) do update set ultimo = pedido_compra_contador.ultimo + 1
                returning ultimo
                """).param("l", lojaId).query(Integer.class).single();
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                insert into pedido_compra (id, loja_id, numero, fornecedor_id, status, previsao_entrega, observacao,
                                           criado_por)
                values (:id, :l, :n, :f, 'RASCUNHO', :prev, :obs, :u)
                """).param("id", id).param("l", lojaId).param("n", numero).param("f", fornecedorId)
                .param("prev", previsaoEntrega).param("obs", obs).param("u", ator.usuarioId()).update();
        gravarItens(lojaId, id, itens);
        auditoria.registrar(lojaId, ator.usuarioId(), "PEDIDO_COMPRA_CRIADO", "PEDIDO_COMPRA", id.toString(),
                "numero=" + numero + " fornecedor=" + fornecedorId + " itens=" + itens.size());
        return obter(lojaId, id);
    }

    /** Edita o rascunho: fornecedor, previsão, observação e itens são substituídos. */
    @Transactional
    public Pedido atualizar(SessaoUsuario ator, UUID id, UUID fornecedorId, LocalDate previsaoEntrega,
                            String observacao, List<ItemPedidoEntrada> entradas) {
        UUID lojaId = ator.lojaId();
        String obs = EstoqueService.vazioParaNulo(observacao, 200, "OBSERVACAO_INVALIDA");
        List<ItemPedidoEntrada> itens = normalizarItens(entradas);
        PedidoLinha p = travar(lojaId, id);
        if (!RASCUNHO.equals(p.status())) {
            throw new NegocioException(HttpStatus.CONFLICT, "PEDIDO_NAO_EDITAVEL",
                    "Só é possível editar pedido em rascunho; este está " + p.status() + ".");
        }
        exigirFornecedorAtivo(lojaId, fornecedorId);
        jdbc.sql("""
                update pedido_compra set fornecedor_id = :f, previsao_entrega = :prev, observacao = :obs,
                                         atualizado_em = now()
                where id = :id and loja_id = :l
                """).param("f", fornecedorId).param("prev", previsaoEntrega).param("obs", obs).param("id", id)
                .param("l", lojaId).update();
        jdbc.sql("delete from pedido_compra_item where pedido_id = :p and loja_id = :l").param("p", id)
                .param("l", lojaId).update();
        gravarItens(lojaId, id, itens);
        auditoria.registrar(lojaId, ator.usuarioId(), "PEDIDO_COMPRA_ALTERADO", "PEDIDO_COMPRA", id.toString(),
                "numero=" + p.numero() + " itens=" + itens.size());
        return obter(lojaId, id);
    }

    @Transactional
    public Pedido aprovar(SessaoUsuario ator, UUID id) {
        UUID lojaId = ator.lojaId();
        PedidoLinha p = travar(lojaId, id);
        if (!RASCUNHO.equals(p.status())) {
            throw new NegocioException(HttpStatus.CONFLICT, "PEDIDO_NAO_APROVAVEL",
                    "Só é possível aprovar pedido em rascunho; este está " + p.status() + ".");
        }
        exigirFornecedorAtivo(lojaId, p.fornecedorId());
        jdbc.sql("""
                update pedido_compra set status = 'APROVADO', aprovado_por = :u, aprovado_em = now(),
                                         atualizado_em = now()
                where id = :id and loja_id = :l
                """).param("u", ator.usuarioId()).param("id", id).param("l", lojaId).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "PEDIDO_COMPRA_APROVADO", "PEDIDO_COMPRA", id.toString(),
                "numero=" + p.numero());
        return obter(lojaId, id);
    }

    /**
     * Cancela o pedido. Sem entrega, o pedido inteiro fica CANCELADO. Com entrega parcial, só o saldo pendente é
     * cancelado (SALDO_CANCELADO): o que já foi recebido, os movimentos e os recebimentos permanecem como estavam.
     */
    @Transactional
    public Pedido cancelar(SessaoUsuario ator, UUID id, String motivo) {
        UUID lojaId = ator.lojaId();
        String m = motivo == null ? "" : motivo.trim();
        if (m.isEmpty() || m.length() > 200) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "MOTIVO_OBRIGATORIO",
                    "Informe o motivo do cancelamento (até 200 caracteres).");
        }
        PedidoLinha p = travar(lojaId, id);
        String novo;
        switch (p.status()) {
            case RASCUNHO -> novo = CANCELADO;
            case APROVADO -> novo = CANCELADO;
            case PARCIAL -> {
                novo = SALDO_CANCELADO;
                jdbc.sql("""
                        update pedido_compra_item
                        set quantidade_cancelada = quantidade_cancelada
                            + greatest(quantidade - quantidade_recebida - quantidade_cancelada, 0)
                        where pedido_id = :p and loja_id = :l
                        """).param("p", id).param("l", lojaId).update();
            }
            default -> throw new NegocioException(HttpStatus.CONFLICT, "PEDIDO_NAO_CANCELAVEL",
                    "Pedido " + p.status() + " não pode ser cancelado.");
        }
        jdbc.sql("""
                update pedido_compra set status = :s, cancelado_por = :u, cancelado_em = now(),
                                         cancelamento_motivo = :m, atualizado_em = now()
                where id = :id and loja_id = :l
                """).param("s", novo).param("u", ator.usuarioId()).param("m", m).param("id", id).param("l", lojaId)
                .update();
        auditoria.registrar(lojaId, ator.usuarioId(), "PEDIDO_COMPRA_CANCELADO", "PEDIDO_COMPRA", id.toString(),
                "numero=" + p.numero() + " resultado=" + novo + " motivo=" + m);
        return obter(lojaId, id);
    }

    // ---------- recebimento parcial contra o pedido ----------

    @Transactional
    public ResultadoRecebimento receber(SessaoUsuario ator, UUID pedidoId, String chave, String documentoRef,
                                        String observacao, List<ItemEntrega> entregas) {
        UUID lojaId = ator.lojaId();
        String chaveNorm = chave == null ? "" : chave.trim();
        if (chaveNorm.isEmpty() || chaveNorm.length() > 80) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CHAVE_OPERACAO_INVALIDA",
                    "Informe a chave da operação (até 80 caracteres), gerada uma vez por recebimento.");
        }
        if (entregas == null || entregas.isEmpty() || entregas.size() > EstoqueService.MAX_ITENS) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "ITENS_INVALIDOS",
                    "Informe de 1 a " + EstoqueService.MAX_ITENS + " itens.");
        }
        String doc = EstoqueService.vazioParaNulo(documentoRef, 60, "DOCUMENTO_INVALIDO");
        String obs = EstoqueService.vazioParaNulo(observacao, 200, "OBSERVACAO_INVALIDA");

        // O bloqueio do pedido serializa entregas do mesmo pedido, inclusive o reenvio simultâneo da mesma chave.
        PedidoLinha pedido = travar(lojaId, pedidoId);
        Map<UUID, ItemLinha> itensPedido = new HashMap<>();
        carregarItens(lojaId, pedidoId).forEach(i -> itensPedido.put(i.id(), i));

        List<ItemEntrega> normalizadas = new ArrayList<>();
        for (ItemEntrega e : entregas) {
            if (e == null || e.pedidoItemId() == null || !itensPedido.containsKey(e.pedidoItemId())) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "ITEM_PEDIDO_INVALIDO",
                        "Item da entrega não pertence a este pedido.");
            }
            ItemRecebido n = EstoqueService.normalizar(new ItemRecebido(itensPedido.get(e.pedidoItemId()).produtoId(),
                    e.quantidade(), e.custoUnitario(), e.lote(), e.validade()));
            normalizadas.add(new ItemEntrega(e.pedidoItemId(), n.quantidade(), n.custoUnitario(), n.lote(), n.validade(),
                    EstoqueService.vazioParaNulo(e.justificativa(), 200, "JUSTIFICATIVA_INVALIDA")));
        }
        String impressao = impressao(pedidoId, doc, normalizadas);

        UUID id = UUID.randomUUID();
        int criado = jdbc.sql("""
                insert into recebimento (id, loja_id, chave_operacao, impressao, fornecedor_id, documento_ref,
                                         observacao, operador_id, pedido_compra_id)
                values (:id, :l, :chave, :imp, :f, :doc, :obs, :op, :ped)
                on conflict (loja_id, chave_operacao) do nothing
                """).param("id", id).param("l", lojaId).param("chave", chaveNorm).param("imp", impressao)
                .param("f", pedido.fornecedorId()).param("doc", doc).param("obs", obs).param("op", ator.usuarioId())
                .param("ped", pedidoId).update();
        if (criado == 0) {
            return reenvio(lojaId, chaveNorm, impressao, pedidoId);
        }
        if (!APROVADO.equals(pedido.status()) && !PARCIAL.equals(pedido.status())) {
            throw new NegocioException(HttpStatus.CONFLICT, "PEDIDO_NAO_RECEBIVEL",
                    "Pedido " + pedido.status() + " não recebe entregas.");
        }

        Map<UUID, BigDecimal> totais = new TreeMap<>();
        Map<UUID, BigDecimal> recebidoNaEntrega = new HashMap<>();
        int divergentes = 0;
        for (ItemEntrega e : normalizadas) {
            ItemLinha item = itensPedido.get(e.pedidoItemId());
            BigDecimal ja = recebidoNaEntrega.getOrDefault(item.id(), BigDecimal.ZERO);
            BigDecimal pendente = item.pendente().subtract(ja).max(BigDecimal.ZERO);
            List<String> tipos = new ArrayList<>();
            if (e.quantidade().compareTo(pendente) > 0) {
                tipos.add("QUANTIDADE");
            }
            if (e.custoUnitario().compareTo(item.custoUnitario()) != 0) {
                tipos.add("CUSTO");
            }
            String divergencia = tipos.isEmpty() ? null : String.join(",", tipos);
            if (divergencia != null) {
                if (e.justificativa() == null) {
                    throw new NegocioException(HttpStatus.UNPROCESSABLE_ENTITY, "JUSTIFICATIVA_OBRIGATORIA",
                            "Divergência de " + divergencia.toLowerCase()
                                    .replace(",", " e ") + " exige justificativa (pendente " + pendente.toPlainString()
                                    + ", custo do pedido " + item.custoUnitario().toPlainString() + ").");
                }
                divergentes++;
            }
            estoque.lancarItem(ator, id, new ItemRecebido(item.produtoId(), e.quantidade(), e.custoUnitario(),
                    e.lote(), e.validade()), item.id(), divergencia, divergencia == null ? null : e.justificativa());
            totais.merge(item.produtoId(), e.quantidade(), BigDecimal::add);
            recebidoNaEntrega.merge(item.id(), e.quantidade(), BigDecimal::add);
        }
        estoque.somarSaldos(lojaId, totais);
        acumularEntrega(lojaId, pedidoId, recebidoNaEntrega);

        auditoria.registrar(lojaId, ator.usuarioId(), "RECEBIMENTO_CONFIRMADO", "RECEBIMENTO", id.toString(),
                "pedido=" + pedido.numero() + " itens=" + normalizadas.size() + " divergencias=" + divergentes
                        + " chave=" + chaveNorm);
        return new ResultadoRecebimento(estoque.obterRecebimento(lojaId, id), false);
    }

    /**
     * Soma o recebido nos itens do pedido e atualiza a situação (PARCIAL ou RECEBIDO). Exige o pedido já bloqueado
     * na transação; também é usada pela conferência de documento de compra (COM-02).
     */
    public void acumularEntrega(UUID lojaId, UUID pedidoId, Map<UUID, BigDecimal> recebidoPorItem) {
        recebidoPorItem.forEach((itemId, q) -> jdbc.sql("""
                update pedido_compra_item set quantidade_recebida = quantidade_recebida + :q
                where id = :i and loja_id = :l
                """).param("q", q).param("i", itemId).param("l", lojaId).update());
        boolean completo = carregarItens(lojaId, pedidoId).stream().allMatch(i -> i.pendente().signum() == 0);
        jdbc.sql("update pedido_compra set status = :s, atualizado_em = now() where id = :id and loja_id = :l")
                .param("s", completo ? RECEBIDO : PARCIAL).param("id", pedidoId).param("l", lojaId).update();
    }

    /** A chave já existe: mesmo pedido e mesmo conteúdo devolve o original; qualquer diferença é conflito. */
    private ResultadoRecebimento reenvio(UUID lojaId, String chave, String impressao, UUID pedidoId) {
        RecebimentoExistente r = jdbc.sql("""
                select id, impressao, pedido_compra_id from recebimento where loja_id = :l and chave_operacao = :c
                """).param("l", lojaId).param("c", chave).query(RecebimentoExistente.class).single();
        if (!impressao.equals(r.impressao()) || !pedidoId.equals(r.pedidoCompraId())) {
            throw new NegocioException(HttpStatus.CONFLICT, "CHAVE_OPERACAO_REUTILIZADA",
                    "Esta chave de operação já foi usada com outro conteúdo.");
        }
        Recebimento original = estoque.obterRecebimento(lojaId, r.id());
        return new ResultadoRecebimento(original, true);
    }

    // ---------- consulta ----------

    @Transactional(readOnly = true)
    public Pedido obter(UUID lojaId, UUID id) {
        PedidoLinha p = jdbc.sql(SELECT_PEDIDO + " where p.id = :id and p.loja_id = :l").param("id", id)
                .param("l", lojaId).query(PedidoLinha.class).optional().orElseThrow(CompraService::naoEncontrado);
        List<ItemPedido> itens = jdbc.sql("""
                select i.id, i.produto_id, pr.sku, pr.descricao, i.unidade, i.quantidade, i.custo_unitario,
                       i.quantidade_recebida, i.quantidade_cancelada,
                       greatest(i.quantidade - i.quantidade_recebida - i.quantidade_cancelada, 0) as quantidade_pendente
                from pedido_compra_item i join produto pr on pr.id = i.produto_id
                where i.pedido_id = :p and i.loja_id = :l order by pr.sku, i.id
                """).param("p", id).param("l", lojaId).query(ItemPedido.class).list();
        BigDecimal total = itens.stream().map(i -> i.quantidade().multiply(i.custoUnitario()))
                .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, java.math.RoundingMode.HALF_UP);
        List<RecebimentoResumo> recebimentos = jdbc.sql("""
                select id, documento_ref, operador_id, confirmado_em from recebimento
                where pedido_compra_id = :p and loja_id = :l order by confirmado_em, id
                """).param("p", id).param("l", lojaId).query(RecebimentoResumo.class).list();
        return new Pedido(p.id(), p.numero(), p.fornecedorId(), p.fornecedorNome(), p.status(), p.previsaoEntrega(),
                p.observacao(), total, p.criadoPor(), p.criadoEm(), p.aprovadoPor(), p.aprovadoEm(), p.canceladoPor(),
                p.canceladoEm(), p.cancelamentoMotivo(), itens, recebimentos);
    }

    @Transactional(readOnly = true)
    public List<PedidoResumo> listar(UUID lojaId, String status, UUID fornecedorId, int limite, int deslocamento) {
        String st = status == null || status.isBlank() ? null : status.trim().toUpperCase();
        if (st != null && !STATUS.contains(st)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "STATUS_INVALIDO", "Situação de pedido desconhecida.");
        }
        int lim = limite <= 0 ? LIMITE_PADRAO : Math.min(limite, LIMITE_MAXIMO);
        return jdbc.sql("""
                select p.id, p.numero, p.fornecedor_id, f.nome as fornecedor_nome, p.status, p.previsao_entrega,
                       coalesce((select round(sum(i.quantidade * i.custo_unitario), 2) from pedido_compra_item i
                                 where i.pedido_id = p.id), 0) as valor_total, p.criado_em
                from pedido_compra p join fornecedor f on f.id = p.fornecedor_id and f.loja_id = p.loja_id
                where p.loja_id = :l and (cast(:st as varchar) is null or p.status = :st)
                  and (cast(:f as uuid) is null or p.fornecedor_id = :f)
                order by p.numero desc limit :lim offset :off
                """).param("l", lojaId).param("st", st).param("f", fornecedorId).param("lim", lim)
                .param("off", Math.max(deslocamento, 0)).query(PedidoResumo.class).list();
    }

    // ---------- apoio ----------

    private PedidoLinha travar(UUID lojaId, UUID id) {
        return jdbc.sql(SELECT_PEDIDO + " where p.id = :id and p.loja_id = :l for update of p").param("id", id)
                .param("l", lojaId).query(PedidoLinha.class).optional().orElseThrow(CompraService::naoEncontrado);
    }

    private List<ItemLinha> carregarItens(UUID lojaId, UUID pedidoId) {
        return jdbc.sql("""
                select id, produto_id, unidade, quantidade, custo_unitario, quantidade_recebida, quantidade_cancelada
                from pedido_compra_item where pedido_id = :p and loja_id = :l order by id
                """).param("p", pedidoId).param("l", lojaId).query(ItemLinha.class).list();
    }

    private void exigirFornecedorAtivo(UUID lojaId, UUID fornecedorId) {
        Boolean ativo = fornecedorId == null ? null : jdbc.sql("select ativo from fornecedor where id = :id and loja_id = :l")
                .param("id", fornecedorId).param("l", lojaId).query(Boolean.class).optional().orElse(null);
        if (ativo == null) {
            throw new NegocioException(HttpStatus.NOT_FOUND, "FORNECEDOR_NAO_ENCONTRADO",
                    "Fornecedor não encontrado nesta loja.");
        }
        if (!ativo) {
            throw new NegocioException(HttpStatus.CONFLICT, "FORNECEDOR_INATIVO",
                    "Fornecedor inativo não recebe pedidos.");
        }
    }

    private List<ItemPedidoEntrada> normalizarItens(List<ItemPedidoEntrada> entradas) {
        if (entradas == null || entradas.isEmpty() || entradas.size() > EstoqueService.MAX_ITENS) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "ITENS_INVALIDOS",
                    "Informe de 1 a " + EstoqueService.MAX_ITENS + " itens.");
        }
        Map<UUID, ItemPedidoEntrada> porProduto = new LinkedHashMap<>();
        for (ItemPedidoEntrada e : entradas) {
            if (e == null) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "ITENS_INVALIDOS", "Item do pedido ausente.");
            }
            ItemRecebido n = EstoqueService.normalizar(new ItemRecebido(e.produtoId(), e.quantidade(),
                    e.custoUnitario(), null, null));
            if (porProduto.put(n.produtoId(), new ItemPedidoEntrada(n.produtoId(), n.quantidade(), n.custoUnitario())) != null) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "ITEM_DUPLICADO",
                        "Cada produto aparece uma única vez no pedido.");
            }
        }
        return List.copyOf(porProduto.values());
    }

    private void gravarItens(UUID lojaId, UUID pedidoId, List<ItemPedidoEntrada> itens) {
        for (ItemPedidoEntrada i : itens) {
            ProdutoLinha p = jdbc.sql("select id, unidade, ativo from produto where id = :id and loja_id = :l")
                    .param("id", i.produtoId()).param("l", lojaId).query(ProdutoLinha.class).optional()
                    .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "PRODUTO_NAO_ENCONTRADO",
                            "Produto do item não encontrado nesta loja."));
            if (!p.ativo()) {
                throw new NegocioException(HttpStatus.CONFLICT, "PRODUTO_INATIVO",
                        "Não é possível comprar produto inativo.");
            }
            if (p.unidade().inteira() && i.quantidade().stripTrailingZeros().scale() > 0) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "QUANTIDADE_INVALIDA",
                        "Produtos em " + p.unidade() + " aceitam apenas quantidade inteira.");
            }
            jdbc.sql("""
                    insert into pedido_compra_item (id, loja_id, pedido_id, produto_id, unidade, quantidade,
                                                    custo_unitario)
                    values (:id, :l, :p, :pr, :u, :q, :c)
                    """).param("id", UUID.randomUUID()).param("l", lojaId).param("p", pedidoId)
                    .param("pr", i.produtoId()).param("u", p.unidade().name()).param("q", i.quantidade())
                    .param("c", i.custoUnitario()).update();
        }
    }

    private static NegocioException naoEncontrado() {
        return new NegocioException(HttpStatus.NOT_FOUND, "PEDIDO_NAO_ENCONTRADO", "Pedido de compra não encontrado.");
    }

    /** Resumo estável do conteúdo; a ordem das linhas não altera o resultado. */
    private static String impressao(UUID pedidoId, String doc, List<ItemEntrega> itens) {
        List<String> linhas = new ArrayList<>();
        for (ItemEntrega i : itens) {
            linhas.add(i.pedidoItemId() + "|" + i.quantidade().toPlainString() + "|" + i.custoUnitario().toPlainString()
                    + "|" + (i.lote() == null ? "" : i.lote()) + "|" + (i.validade() == null ? "" : i.validade())
                    + "|" + (i.justificativa() == null ? "" : i.justificativa()));
        }
        linhas.sort(Comparator.naturalOrder());
        String base = "PEDIDO\n" + pedidoId + "\n" + (doc == null ? "" : doc) + "\n" + String.join("\n", linhas);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(base.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
