package br.com.mercadinho.api.estoque;

import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.catalogo.Unidade;
import br.com.mercadinho.api.comum.NegocioException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Recebimentos, movimentos e saldo de estoque de uma loja. O recebimento confirmado grava, na mesma
 * transação, o recebimento, um movimento por item, o saldo e a auditoria. O reenvio da mesma operação
 * (mesma chave) devolve o recebimento original sem criar nova entrada.
 */
@Service
public class EstoqueService {

    /**
     * Item recebido. Sem `embalagemId`, `quantidade` e `custoUnitario` já estão na unidade de venda. Com ele,
     * `quantidade` é o número de embalagens e `custoUnitario` o custo de uma embalagem; o serviço converte pelo
     * fator da embalagem e guarda em `conversao` o que foi aplicado.
     */
    public record ItemRecebido(UUID produtoId, BigDecimal quantidade, BigDecimal custoUnitario, String lote,
                               LocalDate validade, UUID embalagemId, ConversaoEmbalagem conversao) {
        public ItemRecebido(UUID produtoId, BigDecimal quantidade, BigDecimal custoUnitario, String lote,
                            LocalDate validade) {
            this(produtoId, quantidade, custoUnitario, lote, validade, null, null);
        }
    }

    /** Conversão aplicada a um item recebido por embalagem; o fator é o da época do recebimento. */
    public record ConversaoEmbalagem(UUID embalagemId, String nome, String tipo, BigDecimal quantidadeEmbalagens,
                                     BigDecimal fator, BigDecimal custoEmbalagem, BigDecimal quantidadeBase) {
    }

    public record ItemRecebimento(UUID id, UUID produtoId, String sku, String descricao, BigDecimal quantidade,
                                  BigDecimal custoUnitario, String lote, LocalDate validade, UUID pedidoItemId,
                                  String divergencia, String justificativa, ConversaoEmbalagem embalagem) {
    }

    private record ItemLinha(UUID id, UUID produtoId, String sku, String descricao, BigDecimal quantidade,
                             BigDecimal custoUnitario, String lote, LocalDate validade, UUID pedidoItemId,
                             String divergencia, String justificativa) {
    }

    private record EmbalagemLinha(UUID recebimentoItemId, UUID embalagemId, String nome, String tipo,
                                  BigDecimal quantidadeEmbalagens, BigDecimal fator, BigDecimal custoEmbalagem,
                                  BigDecimal quantidadeBase) {
    }

    private record EmbalagemAtiva(String nome, String tipo, BigDecimal fator) {
    }

    public record Recebimento(UUID id, String chaveOperacao, UUID fornecedorId, String fornecedorNome,
                              String documentoRef, String observacao, UUID operadorId, OffsetDateTime confirmadoEm,
                              UUID pedidoCompraId, List<ItemRecebimento> itens) {
    }

    /** `repetido` é verdadeiro quando a chave já tinha um recebimento confirmado (reenvio). */
    public record ResultadoRecebimento(Recebimento recebimento, boolean repetido) {
    }

    public record Saldo(UUID produtoId, String sku, String descricao, Unidade unidade, BigDecimal quantidade,
                        BigDecimal estoqueMinimo, OffsetDateTime atualizadoEm) {
    }

    public record Movimento(UUID id, UUID produtoId, String tipo, BigDecimal quantidade, String origemTipo,
                            UUID origemId, UUID operadorId, OffsetDateTime criadoEm) {
    }

    private record RecebimentoLinha(UUID id, String chaveOperacao, String impressao, UUID fornecedorId,
                                    String fornecedorNome, String documentoRef, String observacao, UUID operadorId,
                                    OffsetDateTime confirmadoEm, UUID pedidoCompraId) {
    }

    private record ProdutoLinha(UUID id, Unidade unidade, boolean ativo) {
    }

    public static final int MAX_ITENS = 200;
    private static final BigDecimal MAX_QUANTIDADE = new BigDecimal("99999999999.999");
    private static final BigDecimal MAX_CUSTO = new BigDecimal("9999999999.9999");
    private static final int LIMITE_PADRAO = 50;
    private static final int LIMITE_MAXIMO = 200;

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;
    private final LoteService lotes;

    public EstoqueService(JdbcClient jdbc, AuditoriaService auditoria, LoteService lotes) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
        this.lotes = lotes;
    }

    // ---------- recebimento ----------

    @Transactional
    public ResultadoRecebimento receber(SessaoUsuario ator, String chave, UUID fornecedorId, String documentoRef,
                                        String observacao, List<ItemRecebido> recebidos) {
        UUID lojaId = ator.lojaId();
        String chaveNorm = chave == null ? "" : chave.trim();
        if (chaveNorm.isEmpty() || chaveNorm.length() > 80) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CHAVE_OPERACAO_INVALIDA",
                    "Informe a chave da operação (até 80 caracteres), gerada uma vez por recebimento.");
        }
        if (recebidos == null || recebidos.isEmpty() || recebidos.size() > MAX_ITENS) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "ITENS_INVALIDOS",
                    "Informe de 1 a " + MAX_ITENS + " itens.");
        }
        List<ItemRecebido> itens = recebidos.stream().map(EstoqueService::normalizar).toList();
        String doc = vazioParaNulo(documentoRef, 60, "DOCUMENTO_INVALIDO");
        String obs = vazioParaNulo(observacao, 200, "OBSERVACAO_INVALIDA");
        String impressao = impressao(fornecedorId, doc, itens);

        UUID id = UUID.randomUUID();
        // Reserva a chave antes de qualquer lançamento. Em reenvio simultâneo, a segunda requisição espera
        // a primeira confirmar e então não insere: o índice único (loja, chave) é a garantia final.
        int criado = jdbc.sql("""
                insert into recebimento (id, loja_id, chave_operacao, impressao, fornecedor_id, documento_ref,
                                         observacao, operador_id)
                select :id, :loja, :chave, :imp, f.id, :doc, :obs, :op
                from (select cast(:forn as uuid) as fid) x
                left join fornecedor f on f.id = x.fid and f.loja_id = :loja and f.ativo
                where x.fid is null or f.id is not null
                on conflict (loja_id, chave_operacao) do nothing
                """)
                .param("id", id).param("loja", lojaId).param("chave", chaveNorm).param("imp", impressao)
                .param("forn", fornecedorId).param("doc", doc).param("obs", obs).param("op", ator.usuarioId())
                .update();
        if (criado == 0) {
            return reenvio(lojaId, chaveNorm, impressao, fornecedorId);
        }

        Map<UUID, BigDecimal> totais = new TreeMap<>(); // ordem fixa de produtos evita impasse entre recebimentos
        for (ItemRecebido item : converterEmbalagens(lojaId, itens)) {
            lancarItem(ator, id, item, null, null, null);
            totais.merge(item.produtoId(), item.quantidade(), BigDecimal::add);
        }
        somarSaldos(lojaId, totais);

        auditoria.registrar(lojaId, ator.usuarioId(), "RECEBIMENTO_CONFIRMADO", "RECEBIMENTO", id.toString(),
                "itens=" + itens.size() + " fornecedor=" + fornecedorId + " chave=" + chaveNorm);
        return new ResultadoRecebimento(obterRecebimento(lojaId, id), false);
    }

    /**
     * Valida o produto, grava o item do recebimento e o movimento de entrada (um por item). Exige transação
     * aberta e que o recebimento já exista. `pedidoItemId`, `divergencia` e `justificativa` só vêm de compras.
     */
    public void lancarItem(SessaoUsuario ator, UUID recebimentoId, ItemRecebido item, UUID pedidoItemId,
                           String divergencia, String justificativa) {
        UUID lojaId = ator.lojaId();
        ProdutoLinha p = jdbc.sql("select id, unidade, ativo from produto where id = :id and loja_id = :l")
                .param("id", item.produtoId()).param("l", lojaId).query(ProdutoLinha.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "PRODUTO_NAO_ENCONTRADO",
                        "Produto do item não encontrado nesta loja."));
        if (!p.ativo()) {
            throw new NegocioException(HttpStatus.CONFLICT, "PRODUTO_INATIVO",
                    "Não é possível receber produto inativo.");
        }
        if (p.unidade().inteira() && item.quantidade().stripTrailingZeros().scale() > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "QUANTIDADE_INVALIDA",
                    "Produtos em " + p.unidade() + " aceitam apenas quantidade inteira.");
        }
        lotes.validarEntrada(lojaId, item.produtoId(), item.validade());
        UUID itemId = UUID.randomUUID();
        UUID movimentoId = UUID.randomUUID();
        jdbc.sql("""
                insert into recebimento_item (id, loja_id, recebimento_id, produto_id, quantidade, custo_unitario,
                                              lote, validade, pedido_item_id, divergencia, justificativa)
                values (:id, :l, :r, :p, :q, :c, :lote, :val, :pi, :dv, :js)
                """)
                .param("id", itemId).param("l", lojaId).param("r", recebimentoId).param("p", item.produtoId())
                .param("q", item.quantidade()).param("c", item.custoUnitario())
                .param("lote", item.lote()).param("val", item.validade())
                .param("pi", pedidoItemId).param("dv", divergencia).param("js", justificativa).update();
        jdbc.sql("""
                insert into estoque_movimento (id, loja_id, produto_id, tipo, quantidade, origem_tipo, origem_id,
                                               operador_id)
                values (:id, :l, :p, 'ENTRADA_RECEBIMENTO', :q, 'RECEBIMENTO_ITEM', :o, :op)
                """)
                .param("id", movimentoId).param("l", lojaId).param("p", item.produtoId())
                .param("q", item.quantidade()).param("o", itemId).param("op", ator.usuarioId()).update();
        ConversaoEmbalagem c = item.conversao();
        if (c != null) {
            jdbc.sql("""
                    insert into recebimento_item_embalagem (recebimento_item_id, loja_id, embalagem_id, embalagem_nome,
                                                            tipo, quantidade_embalagens, fator, custo_embalagem)
                    values (:i, :l, :e, :n, :t, :qe, :f, :c)
                    """).param("i", itemId).param("l", lojaId).param("e", c.embalagemId()).param("n", c.nome())
                    .param("t", c.tipo()).param("qe", c.quantidadeEmbalagens()).param("f", c.fator())
                    .param("c", c.custoEmbalagem()).update();
        }
        // Lote e validade (quando informados) viram um lote rastreável com o saldo e o razão próprios.
        lotes.registrarEntrada(lojaId, item.produtoId(), itemId, movimentoId, item.lote(), item.validade(),
                item.quantidade());
    }

    /**
     * Converte os itens recebidos por embalagem para a unidade de venda: quantidade = embalagens x fator e custo
     * unitário = custo da embalagem / fator (4 casas, HALF_UP). Itens sem embalagem passam como vieram.
     */
    private List<ItemRecebido> converterEmbalagens(UUID lojaId, List<ItemRecebido> itens) {
        List<ItemRecebido> convertidos = new ArrayList<>();
        for (ItemRecebido i : itens) {
            if (i.embalagemId() == null) {
                convertidos.add(i);
                continue;
            }
            EmbalagemAtiva e = jdbc.sql("""
                    select nome, tipo, fator from produto_embalagem
                    where id = :e and produto_id = :p and loja_id = :l and ativo
                    """).param("e", i.embalagemId()).param("p", i.produtoId()).param("l", lojaId)
                    .query(EmbalagemAtiva.class).optional()
                    .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "EMBALAGEM_NAO_ENCONTRADA",
                            "Embalagem não encontrada, inativa ou de outro produto."));
            BigDecimal base = i.quantidade().multiply(e.fator());
            if (base.stripTrailingZeros().scale() > 3 || base.compareTo(MAX_QUANTIDADE) > 0) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "QUANTIDADE_INVALIDA",
                        "A quantidade convertida deve ter no máximo 3 casas decimais.");
            }
            BigDecimal custoBase = i.custoUnitario().divide(e.fator(), 4, java.math.RoundingMode.HALF_UP);
            convertidos.add(new ItemRecebido(i.produtoId(), base.setScale(3), custoBase, i.lote(), i.validade(),
                    i.embalagemId(), new ConversaoEmbalagem(i.embalagemId(), e.nome(), e.tipo(), i.quantidade(),
                    e.fator(), i.custoUnitario(), base.setScale(3))));
        }
        return convertidos;
    }

    /** Soma atômica no banco: recebimentos simultâneos do mesmo produto não perdem atualização. */
    public void somarSaldos(UUID lojaId, Map<UUID, BigDecimal> totais) {
        totais.forEach((produtoId, qtd) -> jdbc.sql("""
                insert into estoque_saldo (produto_id, loja_id, quantidade) values (:p, :l, :q)
                on conflict (produto_id) do update
                    set quantidade = estoque_saldo.quantidade + excluded.quantidade, atualizado_em = now()
                """).param("p", produtoId).param("l", lojaId).param("q", qtd).update());
    }

    /** A chave já existe: mesmo conteúdo devolve o original; conteúdo diferente é conflito de uso da chave. */
    private ResultadoRecebimento reenvio(UUID lojaId, String chave, String impressao, UUID fornecedorId) {
        RecebimentoLinha existente = jdbc.sql("""
                select r.id, r.chave_operacao, r.impressao, r.fornecedor_id, f.nome as fornecedor_nome,
                       r.documento_ref, r.observacao, r.operador_id, r.confirmado_em,
                       r.pedido_compra_id
                from recebimento r left join fornecedor f on f.id = r.fornecedor_id
                where r.loja_id = :l and r.chave_operacao = :c
                """).param("l", lojaId).param("c", chave).query(RecebimentoLinha.class).optional().orElse(null);
        if (existente == null) {
            // a chave não existe: o insert foi barrado pelo fornecedor inexistente, de outra loja ou inativo
            throw new NegocioException(HttpStatus.NOT_FOUND, "FORNECEDOR_NAO_ENCONTRADO",
                    "Fornecedor não encontrado, inativo ou de outra loja.");
        }
        if (!existente.impressao().equals(impressao)) {
            throw new NegocioException(HttpStatus.CONFLICT, "CHAVE_OPERACAO_REUTILIZADA",
                    "Esta chave de operação já foi usada com outro conteúdo.");
        }
        return new ResultadoRecebimento(obterRecebimento(lojaId, existente.id()), true);
    }

    @Transactional(readOnly = true)
    public Recebimento obterRecebimento(UUID lojaId, UUID id) {
        RecebimentoLinha r = jdbc.sql("""
                select r.id, r.chave_operacao, r.impressao, r.fornecedor_id, f.nome as fornecedor_nome,
                       r.documento_ref, r.observacao, r.operador_id, r.confirmado_em,
                       r.pedido_compra_id
                from recebimento r left join fornecedor f on f.id = r.fornecedor_id
                where r.id = :id and r.loja_id = :l
                """).param("id", id).param("l", lojaId).query(RecebimentoLinha.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "RECEBIMENTO_NAO_ENCONTRADO",
                        "Recebimento não encontrado."));
        return montar(lojaId, r);
    }

    @Transactional(readOnly = true)
    public List<Recebimento> listarRecebimentos(UUID lojaId, int limite, int deslocamento) {
        return jdbc.sql("""
                select r.id, r.chave_operacao, r.impressao, r.fornecedor_id, f.nome as fornecedor_nome,
                       r.documento_ref, r.observacao, r.operador_id, r.confirmado_em,
                       r.pedido_compra_id
                from recebimento r left join fornecedor f on f.id = r.fornecedor_id
                where r.loja_id = :l order by r.confirmado_em desc, r.id limit :lim offset :off
                """).param("l", lojaId).param("lim", limite(limite)).param("off", Math.max(deslocamento, 0))
                .query(RecebimentoLinha.class).list().stream().map(r -> montar(lojaId, r)).toList();
    }

    private Recebimento montar(UUID lojaId, RecebimentoLinha r) {
        List<ItemLinha> linhas = jdbc.sql("""
                select i.id, i.produto_id, p.sku, p.descricao, i.quantidade, i.custo_unitario, i.lote, i.validade,
                       i.pedido_item_id, i.divergencia, i.justificativa
                from recebimento_item i join produto p on p.id = i.produto_id
                where i.recebimento_id = :r and i.loja_id = :l order by p.sku, i.lote nulls first, i.id
                """).param("r", r.id()).param("l", lojaId).query(ItemLinha.class).list();
        Map<UUID, ConversaoEmbalagem> conversoes = new java.util.HashMap<>();
        jdbc.sql("""
                select e.recebimento_item_id, e.embalagem_id, e.embalagem_nome as nome, e.tipo,
                       e.quantidade_embalagens, e.fator, e.custo_embalagem, i.quantidade as quantidade_base
                from recebimento_item_embalagem e join recebimento_item i on i.id = e.recebimento_item_id
                where i.recebimento_id = :r and i.loja_id = :l
                """).param("r", r.id()).param("l", lojaId).query(EmbalagemLinha.class).list()
                .forEach(e -> conversoes.put(e.recebimentoItemId(), new ConversaoEmbalagem(e.embalagemId(), e.nome(),
                        e.tipo(), e.quantidadeEmbalagens(), e.fator(), e.custoEmbalagem(), e.quantidadeBase())));
        List<ItemRecebimento> itens = linhas.stream()
                .map(l -> new ItemRecebimento(l.id(), l.produtoId(), l.sku(), l.descricao(), l.quantidade(),
                        l.custoUnitario(), l.lote(), l.validade(), l.pedidoItemId(), l.divergencia(), l.justificativa(),
                        conversoes.get(l.id())))
                .toList();
        return new Recebimento(r.id(), r.chaveOperacao(), r.fornecedorId(), r.fornecedorNome(), r.documentoRef(),
                r.observacao(), r.operadorId(), r.confirmadoEm(), r.pedidoCompraId(), itens);
    }

    // ---------- saldo e movimentos ----------

    /** Saldo por produto; produto sem movimento aparece com saldo zero. Sem texto, lista a loja inteira. */
    @Transactional(readOnly = true)
    public List<Saldo> saldos(UUID lojaId, String texto, List<UUID> produtoIds, int limite, int deslocamento) {
        boolean todos = produtoIds == null || produtoIds.isEmpty();
        String termo = texto == null ? "" : texto.trim().toLowerCase();
        String like = "%" + termo.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        return jdbc.sql("""
                select p.id as produto_id, p.sku, p.descricao, p.unidade, coalesce(s.quantidade, 0) as quantidade,
                       coalesce(pol.estoque_minimo, 0) as estoque_minimo, s.atualizado_em
                from produto p left join estoque_saldo s on s.produto_id = p.id
                left join produto_estoque_politica pol on pol.produto_id = p.id
                where p.loja_id = :l and (:vazio or lower(p.descricao) like :like or lower(p.sku) like :like)
                  and (:todos or p.id in (:ids))
                order by lower(p.descricao), p.id limit :lim offset :off
                """).param("l", lojaId).param("vazio", termo.isEmpty()).param("like", like)
                .param("todos", todos).param("ids", todos ? List.of(new UUID(0, 0)) : produtoIds)
                .param("lim", limite(limite)).param("off", Math.max(deslocamento, 0))
                .query(Saldo.class).list();
    }

    @Transactional(readOnly = true)
    public Saldo saldo(UUID lojaId, UUID produtoId) {
        return jdbc.sql("""
                select p.id as produto_id, p.sku, p.descricao, p.unidade, coalesce(s.quantidade, 0) as quantidade,
                       coalesce(pol.estoque_minimo, 0) as estoque_minimo, s.atualizado_em
                from produto p left join estoque_saldo s on s.produto_id = p.id
                left join produto_estoque_politica pol on pol.produto_id = p.id
                where p.id = :p and p.loja_id = :l
                """).param("p", produtoId).param("l", lojaId).query(Saldo.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "PRODUTO_NAO_ENCONTRADO",
                        "Produto não encontrado."));
    }

    @Transactional(readOnly = true)
    public List<Movimento> movimentos(UUID lojaId, UUID produtoId, int limite, int deslocamento) {
        return jdbc.sql("""
                select id, produto_id, tipo, quantidade, origem_tipo, origem_id, operador_id, criado_em
                from estoque_movimento
                where loja_id = :l and (cast(:p as uuid) is null or produto_id = :p)
                order by criado_em desc, id limit :lim offset :off
                """).param("l", lojaId).param("p", produtoId).param("lim", limite(limite))
                .param("off", Math.max(deslocamento, 0)).query(Movimento.class).list();
    }

    // ---------- apoio ----------

    public static ItemRecebido normalizar(ItemRecebido i) {
        if (i == null || i.produtoId() == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "ITENS_INVALIDOS", "Cada item precisa de um produto.");
        }
        BigDecimal q = i.quantidade();
        if (q == null || q.signum() <= 0 || q.stripTrailingZeros().scale() > 3 || q.compareTo(MAX_QUANTIDADE) > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "QUANTIDADE_INVALIDA",
                    "A quantidade deve ser maior que zero, com no máximo 3 casas decimais.");
        }
        BigDecimal c = i.custoUnitario();
        if (c == null || c.signum() < 0 || c.stripTrailingZeros().scale() > 4 || c.compareTo(MAX_CUSTO) > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CUSTO_INVALIDO",
                    "O custo unitário não pode ser negativo e aceita no máximo 4 casas decimais.");
        }
        return new ItemRecebido(i.produtoId(), q.setScale(3), c.setScale(4),
                vazioParaNulo(i.lote(), 40, "LOTE_INVALIDO"), i.validade(), i.embalagemId(), null);
    }

    public static String vazioParaNulo(String valor, int max, String codigo) {
        if (valor == null || valor.isBlank()) {
            return null;
        }
        String v = valor.trim();
        if (v.length() > max) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, codigo, "Texto acima de " + max + " caracteres.");
        }
        return v;
    }

    /** Resumo estável do conteúdo; a ordem dos itens não altera o resultado. */
    private static String impressao(UUID fornecedorId, String doc, List<ItemRecebido> itens) {
        List<String> linhas = new ArrayList<>();
        for (ItemRecebido i : itens) {
            linhas.add(i.produtoId() + "|" + i.quantidade().toPlainString() + "|" + i.custoUnitario().toPlainString()
                    + "|" + (i.lote() == null ? "" : i.lote()) + "|" + (i.validade() == null ? "" : i.validade())
                    + "|" + (i.embalagemId() == null ? "" : i.embalagemId()));
        }
        linhas.sort(Comparator.naturalOrder());
        String base = (fornecedorId == null ? "" : fornecedorId) + "\n" + (doc == null ? "" : doc) + "\n"
                + String.join("\n", linhas);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(base.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static int limite(int limite) {
        return limite <= 0 ? LIMITE_PADRAO : Math.min(limite, LIMITE_MAXIMO);
    }
}
