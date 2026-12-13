package br.com.mercadinho.api.compra;

import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.comum.NegocioException;
import br.com.mercadinho.api.compra.DocumentoCompraService.DocumentoLinha;
import br.com.mercadinho.api.estoque.EstoqueService;
import br.com.mercadinho.api.estoque.LoteService;
import br.com.mercadinho.api.estoque.LoteService.Alocacao;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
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
 * Devolução de mercadoria ao fornecedor (COM-02). Sempre referencia o documento de compra conferido e só devolve o
 * que foi entregue e ainda não foi devolvido. Numa única transação a API baixa o estoque (um movimento
 * DEVOLUCAO_FORNECEDOR por item, saldo e lote), registra a devolução e lança o crédito com o fornecedor, ligado ao
 * documento e à obrigação dele. O reenvio da mesma chave devolve a devolução original sem novo ajuste; as devoluções
 * do mesmo documento se serializam no bloqueio da linha do documento.
 */
@Service
public class DevolucaoFornecedorService {

    public static final Set<String> MOTIVOS = Set.of("DEFEITO", "VALIDADE", "AVARIA", "ENTREGA_ERRADA", "EXCESSO", "OUTRO");

    private static final BigDecimal MAX_QUANTIDADE = new BigDecimal("99999999999.999");
    private static final int LIMITE_PADRAO = 50;
    private static final int LIMITE_MAXIMO = 200;

    public record ItemDevolucaoEntrada(UUID documentoItemId, BigDecimal quantidade) {
    }

    public record ItemDevolucao(UUID id, UUID documentoItemId, UUID produtoId, String sku, String descricao,
                                BigDecimal quantidade, BigDecimal custoUnitario, BigDecimal valor) {
    }

    public record Devolucao(UUID id, String chaveOperacao, UUID documentoId, String documentoNumero,
                            UUID fornecedorId, String fornecedorNome, String motivo, String observacao,
                            BigDecimal valorTotal, UUID contaPagarId, UUID creditoId, UUID operadorId,
                            OffsetDateTime criadoEm, List<ItemDevolucao> itens) {
    }

    public record ResultadoDevolucao(Devolucao devolucao, boolean repetido) {
    }

    public record Credito(UUID id, UUID devolucaoId, UUID documentoId, UUID contaPagarId, BigDecimal valor,
                          OffsetDateTime criadoEm) {
    }

    public record SaldoCredito(UUID fornecedorId, String fornecedorNome, BigDecimal saldo, List<Credito> lancamentos) {
    }

    private record DevolucaoLinha(UUID id, String chaveOperacao, UUID documentoId, String documentoNumero,
                                  UUID fornecedorId, String fornecedorNome, String motivo, String observacao,
                                  BigDecimal valorTotal, UUID contaPagarId, UUID creditoId, UUID operadorId,
                                  OffsetDateTime criadoEm) {
    }

    private record Existente(UUID id, String impressao, UUID documentoId) {
    }

    private record ItemDocLinha(UUID id, UUID produtoId, String sku, BigDecimal custoUnitario,
                                BigDecimal quantidadeEntregue, BigDecimal quantidadeDevolvida,
                                UUID recebimentoItemId) {
    }

    private record LoteOrigem(UUID id, BigDecimal quantidade) {
    }

    private record Linha(ItemDocLinha item, BigDecimal quantidade, BigDecimal valor) {
    }

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;
    private final DocumentoCompraService documentos;
    private final LoteService lotes;

    public DevolucaoFornecedorService(JdbcClient jdbc, AuditoriaService auditoria, DocumentoCompraService documentos,
                                      LoteService lotes) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
        this.documentos = documentos;
        this.lotes = lotes;
    }

    @Transactional
    public ResultadoDevolucao devolver(SessaoUsuario ator, String chave, UUID documentoId, String motivo,
                                       String observacao, List<ItemDevolucaoEntrada> entradas) {
        UUID lojaId = ator.lojaId();
        String chaveNorm = chave == null ? "" : chave.trim();
        if (chaveNorm.isEmpty() || chaveNorm.length() > 80) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CHAVE_OPERACAO_INVALIDA",
                    "Informe a chave da operação (até 80 caracteres), gerada uma vez por devolução.");
        }
        String mot = motivo == null ? "" : motivo.trim().toUpperCase();
        if (!MOTIVOS.contains(mot)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "MOTIVO_INVALIDO",
                    "Motivo inválido. Use um destes: " + String.join(", ", new java.util.TreeSet<>(MOTIVOS)) + ".");
        }
        String obs = EstoqueService.vazioParaNulo(observacao, 200, "OBSERVACAO_INVALIDA");
        if ("OUTRO".equals(mot) && (obs == null || obs.length() < 3)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "OBSERVACAO_OBRIGATORIA",
                    "Devolução por OUTRO exige uma observação de pelo menos 3 caracteres.");
        }
        if (documentoId == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "DOCUMENTO_OBRIGATORIO",
                    "Toda devolução referencia o documento de compra de origem.");
        }
        Map<UUID, BigDecimal> pedidas = normalizar(entradas);
        String impressao = DocumentoCompraService.hash("DEVFORN\n" + documentoId + "\n" + mot + "\n"
                + (obs == null ? "" : obs) + "\n" + pedidas.entrySet().stream()
                .map(e -> e.getKey() + "|" + e.getValue().toPlainString()).sorted().collect(java.util.stream.Collectors.joining("\n")));

        // O bloqueio do documento serializa devoluções e reenvios do mesmo documento.
        DocumentoLinha doc = documentos.travar(lojaId, documentoId);
        Existente anterior = existente(lojaId, chaveNorm);
        if (anterior != null) {
            return reenvio(lojaId, anterior, impressao, documentoId);
        }
        if (!DocumentoCompraService.CONFERIDO.equals(doc.status())) {
            throw new NegocioException(HttpStatus.CONFLICT, "DOCUMENTO_NAO_CONFERIDO",
                    "Só é possível devolver mercadoria de documento conferido.");
        }

        Map<UUID, ItemDocLinha> itensDoc = new LinkedHashMap<>();
        jdbc.sql("""
                select i.id, i.produto_id, p.sku, i.custo_unitario, coalesce(i.quantidade_entregue, 0) as quantidade_entregue,
                       i.quantidade_devolvida, i.recebimento_item_id
                from documento_compra_item i join produto p on p.id = i.produto_id and p.loja_id = i.loja_id
                where i.documento_id = :d and i.loja_id = :l
                """).param("d", documentoId).param("l", lojaId).query(ItemDocLinha.class).list()
                .forEach(i -> itensDoc.put(i.id(), i));
        List<Linha> linhas = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (var e : pedidas.entrySet()) {
            ItemDocLinha item = itensDoc.get(e.getKey());
            if (item == null) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "ITEM_DOCUMENTO_INVALIDO",
                        "Item da devolução não pertence a este documento.");
            }
            BigDecimal elegivel = item.quantidadeEntregue().subtract(item.quantidadeDevolvida());
            if (e.getValue().compareTo(elegivel) > 0) {
                throw new NegocioException(HttpStatus.UNPROCESSABLE_ENTITY, "QUANTIDADE_ACIMA_DO_RECEBIDO",
                        "O item " + item.sku() + " permite devolver até " + elegivel.stripTrailingZeros().toPlainString()
                                + " (entregue " + item.quantidadeEntregue().stripTrailingZeros().toPlainString()
                                + ", já devolvido " + item.quantidadeDevolvida().stripTrailingZeros().toPlainString() + ").");
            }
            BigDecimal valor = e.getValue().multiply(item.custoUnitario()).setScale(2, RoundingMode.HALF_UP);
            linhas.add(new Linha(item, e.getValue().setScale(3), valor));
            total = total.add(valor);
        }
        if (total.signum() <= 0) {
            throw new NegocioException(HttpStatus.UNPROCESSABLE_ENTITY, "VALOR_INVALIDO",
                    "O valor da devolução precisa ser maior que zero (itens sem custo não geram crédito).");
        }

        UUID id = UUID.randomUUID();
        int criado = jdbc.sql("""
                insert into devolucao_fornecedor (id, loja_id, chave_operacao, impressao, documento_id, fornecedor_id,
                                                  motivo, observacao, valor_total, operador_id)
                values (:id, :l, :chave, :imp, :d, :f, :m, :o, :t, :u)
                on conflict (loja_id, chave_operacao) do nothing
                """).param("id", id).param("l", lojaId).param("chave", chaveNorm).param("imp", impressao)
                .param("d", documentoId).param("f", doc.fornecedorId()).param("m", mot).param("o", obs)
                .param("t", total).param("u", ator.usuarioId()).update();
        if (criado == 0) {
            return reenvio(lojaId, existente(lojaId, chaveNorm), impressao, documentoId);
        }

        // Baixa de estoque: produtos em ordem fixa e a trava do saldo antes de qualquer lote (a mesma ordem das
        // vendas e perdas), para nunca esperar em ordem inversa.
        Map<UUID, BigDecimal> porProduto = new TreeMap<>();
        linhas.forEach(l -> porProduto.merge(l.item().produtoId(), l.quantidade(), BigDecimal::add));
        Map<UUID, BigDecimal> saldos = new TreeMap<>();
        for (UUID produtoId : porProduto.keySet()) {
            BigDecimal saldo = jdbc.sql("select quantidade from estoque_saldo where produto_id = :p and loja_id = :l for update")
                    .param("p", produtoId).param("l", lojaId).query(BigDecimal.class).optional().orElse(BigDecimal.ZERO);
            saldos.put(produtoId, saldo);
            if (porProduto.get(produtoId).compareTo(saldo) > 0) {
                throw new NegocioException(HttpStatus.CONFLICT, "SALDO_INSUFICIENTE",
                        "A devolução pede " + porProduto.get(produtoId).stripTrailingZeros().toPlainString()
                                + " e o saldo é " + saldo.stripTrailingZeros().toPlainString()
                                + "; parte da mercadoria já saiu do estoque (registre perda ou ajuste).");
            }
        }
        linhas.sort(Comparator.comparing(l -> l.item().produtoId()));
        for (Linha l : linhas) {
            ItemDocLinha item = l.item();
            UUID itemId = UUID.randomUUID();
            UUID movimentoId = UUID.randomUUID();
            jdbc.sql("""
                    insert into devolucao_fornecedor_item (id, loja_id, devolucao_id, documento_item_id, produto_id,
                                                           quantidade, custo_unitario, valor)
                    values (:id, :l, :dev, :di, :p, :q, :c, :v)
                    """).param("id", itemId).param("l", lojaId).param("dev", id).param("di", item.id())
                    .param("p", item.produtoId()).param("q", l.quantidade()).param("c", item.custoUnitario())
                    .param("v", l.valor()).update();
            // Sai primeiro do lote de origem (o que veio nesta entrega); o restante, pelo menor vencimento.
            Map<UUID, BigDecimal> porLote = new LinkedHashMap<>();
            BigDecimal falta = l.quantidade();
            if (item.recebimentoItemId() != null) {
                LoteOrigem origem = jdbc.sql("""
                        select id, quantidade from estoque_lote where recebimento_item_id = :ri and loja_id = :l for update
                        """).param("ri", item.recebimentoItemId()).param("l", lojaId).query(LoteOrigem.class)
                        .optional().orElse(null);
                if (origem != null && origem.quantidade().signum() > 0) {
                    BigDecimal tira = falta.min(origem.quantidade());
                    jdbc.sql("update estoque_lote set quantidade = quantidade - :q where id = :id and loja_id = :l")
                            .param("q", tira).param("id", origem.id()).param("l", lojaId).update();
                    porLote.merge(origem.id(), tira, BigDecimal::add);
                    falta = falta.subtract(tira);
                }
            }
            if (falta.signum() > 0) {
                for (Alocacao a : lotes.alocarSaida(lojaId, item.produtoId(), List.of(falta), false).get(0)) {
                    porLote.merge(a.loteId(), a.quantidade(), BigDecimal::add);
                }
            }
            jdbc.sql("update estoque_saldo set quantidade = quantidade - :q, atualizado_em = now() where produto_id = :p and loja_id = :l")
                    .param("q", l.quantidade()).param("p", item.produtoId()).param("l", lojaId).update();
            jdbc.sql("""
                    insert into estoque_movimento (id, loja_id, produto_id, tipo, quantidade, origem_tipo, origem_id,
                                                   operador_id)
                    values (:id, :l, :p, 'DEVOLUCAO_FORNECEDOR', :q, 'DEVOLUCAO_FORNECEDOR_ITEM', :o, :op)
                    """).param("id", movimentoId).param("l", lojaId).param("p", item.produtoId())
                    .param("q", l.quantidade().negate()).param("o", itemId).param("op", ator.usuarioId()).update();
            lotes.gravarRazao(lojaId, movimentoId, porLote.entrySet().stream()
                    .map(e -> new Alocacao(e.getKey(), e.getValue())).toList(), -1);
            jdbc.sql("update documento_compra_item set quantidade_devolvida = quantidade_devolvida + :q where id = :id and loja_id = :l")
                    .param("q", l.quantidade()).param("id", item.id()).param("l", lojaId).update();
        }

        // Ajuste financeiro: um crédito com o fornecedor por devolução (o índice único por devolução impede duplicar).
        jdbc.sql("""
                insert into fornecedor_credito (id, loja_id, fornecedor_id, devolucao_id, documento_id, conta_pagar_id, valor)
                values (:id, :l, :f, :dev, :d, :c, :v)
                """).param("id", UUID.randomUUID()).param("l", lojaId).param("f", doc.fornecedorId()).param("dev", id)
                .param("d", documentoId).param("c", doc.contaPagarId()).param("v", total).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "DEVOLUCAO_FORNECEDOR", "DEVOLUCAO_FORNECEDOR", id.toString(),
                "documento=" + documentoId + " numero=" + doc.numero() + " itens=" + linhas.size() + " valor="
                        + total.toPlainString() + " motivo=" + mot + " chave=" + chaveNorm);
        return new ResultadoDevolucao(obter(lojaId, id), false);
    }

    private Existente existente(UUID lojaId, String chave) {
        return jdbc.sql("select id, impressao, documento_id from devolucao_fornecedor where loja_id = :l and chave_operacao = :c")
                .param("l", lojaId).param("c", chave).query(Existente.class).optional().orElse(null);
    }

    private ResultadoDevolucao reenvio(UUID lojaId, Existente e, String impressao, UUID documentoId) {
        if (!impressao.equals(e.impressao()) || !documentoId.equals(e.documentoId())) {
            throw new NegocioException(HttpStatus.CONFLICT, "CHAVE_OPERACAO_REUTILIZADA",
                    "Esta chave de operação já foi usada com outro conteúdo.");
        }
        return new ResultadoDevolucao(obter(lojaId, e.id()), true);
    }

    private static Map<UUID, BigDecimal> normalizar(List<ItemDevolucaoEntrada> entradas) {
        if (entradas == null || entradas.isEmpty() || entradas.size() > EstoqueService.MAX_ITENS) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "ITENS_INVALIDOS",
                    "Informe de 1 a " + EstoqueService.MAX_ITENS + " itens.");
        }
        Map<UUID, BigDecimal> mapa = new LinkedHashMap<>();
        for (ItemDevolucaoEntrada e : entradas) {
            if (e == null || e.documentoItemId() == null) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "ITENS_INVALIDOS", "Cada item precisa do item do documento.");
            }
            BigDecimal q = e.quantidade();
            if (q == null || q.signum() <= 0 || q.stripTrailingZeros().scale() > 3 || q.compareTo(MAX_QUANTIDADE) > 0) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "QUANTIDADE_INVALIDA",
                        "A quantidade deve ser maior que zero, com no máximo 3 casas decimais.");
            }
            if (mapa.put(e.documentoItemId(), q.setScale(3)) != null) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "ITEM_DUPLICADO",
                        "Cada item do documento aparece uma única vez na devolução.");
            }
        }
        return mapa;
    }

    // ---------- consulta ----------

    @Transactional(readOnly = true)
    public Devolucao obter(UUID lojaId, UUID id) {
        DevolucaoLinha d = jdbc.sql(SELECT + " where v.id = :id and v.loja_id = :l").param("id", id).param("l", lojaId)
                .query(DevolucaoLinha.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "DEVOLUCAO_NAO_ENCONTRADA",
                        "Devolução ao fornecedor não encontrada."));
        return montar(lojaId, d);
    }

    @Transactional(readOnly = true)
    public List<Devolucao> listar(UUID lojaId, UUID documentoId, UUID fornecedorId, int limite, int deslocamento) {
        int lim = limite <= 0 ? LIMITE_PADRAO : Math.min(limite, LIMITE_MAXIMO);
        return jdbc.sql(SELECT + """
                 where v.loja_id = :l and (cast(:d as uuid) is null or v.documento_id = :d)
                   and (cast(:f as uuid) is null or v.fornecedor_id = :f)
                 order by v.criado_em desc, v.id limit :lim offset :off
                """).param("l", lojaId).param("d", documentoId).param("f", fornecedorId).param("lim", lim)
                .param("off", Math.max(deslocamento, 0)).query(DevolucaoLinha.class).list().stream()
                .map(d -> montar(lojaId, d)).toList();
    }

    /** Créditos lançados com o fornecedor por devoluções; o saldo é a soma dos lançamentos. */
    @Transactional(readOnly = true)
    public SaldoCredito creditos(UUID lojaId, UUID fornecedorId) {
        String nome = jdbc.sql("select nome from fornecedor where id = :id and loja_id = :l").param("id", fornecedorId)
                .param("l", lojaId).query(String.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "FORNECEDOR_NAO_ENCONTRADO",
                        "Fornecedor não encontrado nesta loja."));
        List<Credito> lancamentos = jdbc.sql("""
                select id, devolucao_id, documento_id, conta_pagar_id, valor, criado_em from fornecedor_credito
                where fornecedor_id = :f and loja_id = :l order by criado_em desc, id
                """).param("f", fornecedorId).param("l", lojaId).query(Credito.class).list();
        BigDecimal saldo = lancamentos.stream().map(Credito::valor).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new SaldoCredito(fornecedorId, nome, saldo, lancamentos);
    }

    private static final String SELECT = """
            select v.id, v.chave_operacao, v.documento_id, d.numero as documento_numero, v.fornecedor_id,
                   f.nome as fornecedor_nome, v.motivo, v.observacao, v.valor_total, d.conta_pagar_id,
                   (select c.id from fornecedor_credito c where c.devolucao_id = v.id) as credito_id,
                   v.operador_id, v.criado_em
            from devolucao_fornecedor v
            join documento_compra d on d.id = v.documento_id and d.loja_id = v.loja_id
            join fornecedor f on f.id = v.fornecedor_id and f.loja_id = v.loja_id
            """;

    private Devolucao montar(UUID lojaId, DevolucaoLinha d) {
        List<ItemDevolucao> itens = jdbc.sql("""
                select i.id, i.documento_item_id, i.produto_id, p.sku, p.descricao, i.quantidade, i.custo_unitario, i.valor
                from devolucao_fornecedor_item i join produto p on p.id = i.produto_id and p.loja_id = i.loja_id
                where i.devolucao_id = :d and i.loja_id = :l order by p.sku, i.id
                """).param("d", d.id()).param("l", lojaId).query(ItemDevolucao.class).list();
        return new Devolucao(d.id(), d.chaveOperacao(), d.documentoId(), d.documentoNumero(), d.fornecedorId(),
                d.fornecedorNome(), d.motivo(), d.observacao(), d.valorTotal(), d.contaPagarId(), d.creditoId(),
                d.operadorId(), d.criadoEm(), itens);
    }
}
