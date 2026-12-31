package br.com.mercadinho.api.estoque;

import br.com.mercadinho.api.configuracao.FusoDaLoja;
import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.catalogo.Unidade;
import br.com.mercadinho.api.comum.NegocioException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Lotes, validade e perdas (EST-03). O saldo por lote acompanha o saldo do produto: todo movimento que altera um
 * lote o faz na mesma transação e sob a trava da linha do saldo do produto, e grava o razão por lote
 * (`estoque_movimento_lote`). A saída escolhe o lote de menor validade (primeiro vencimento); com a política de
 * bloqueio ligada, lote vencido não sai por venda.
 *
 * <p>Produto sem lote nem validade segue como antes: o saldo do produto é a soma dos lotes mais o estoque sem lote.
 */
@Service
public class LoteService {

    /** Quanto de um lote entrou (devolução, recebimento) ou saiu (venda, perda). Sempre positivo. */
    public record Alocacao(UUID loteId, BigDecimal quantidade) {
    }

    public record PoliticaValidade(boolean bloquearVencido, int diasAlerta, OffsetDateTime atualizadaEm) {
    }

    public record PoliticaProduto(UUID produtoId, BigDecimal estoqueMinimo, boolean controlaValidade,
                                  OffsetDateTime atualizadoEm) {
    }

    /** `situacao`: SEM_VALIDADE, VENCIDO, A_VENCER (dentro dos dias de alerta) ou VALIDO. */
    public record Lote(UUID id, UUID produtoId, String sku, String descricao, String lote, LocalDate validade,
                       BigDecimal quantidadeInicial, BigDecimal quantidade, String situacao, Long diasParaVencer,
                       UUID recebimentoItemId, OffsetDateTime criadoEm) {
    }

    /** Plano de saída pelo primeiro vencimento: `retiradas` lista de onde tirar, na ordem. */
    public record SugestaoSaida(UUID produtoId, BigDecimal quantidade, boolean bloquearVencido,
                                List<Retirada> retiradas, BigDecimal semLote, BigDecimal vencidoBloqueado,
                                boolean completa) {
    }

    public record Retirada(UUID loteId, String lote, LocalDate validade, BigDecimal quantidade) {
    }

    public record MovimentoLote(UUID movimentoId, String tipo, BigDecimal quantidade, String origemTipo,
                                UUID origemId, UUID operadorId, OffsetDateTime criadoEm) {
    }

    public record Perda(UUID id, String chaveOperacao, UUID produtoId, String sku, String descricao, UUID loteId,
                        String lote, BigDecimal quantidade, String motivo, String observacao, UUID movimentoId,
                        UUID operadorId, OffsetDateTime criadoEm) {
    }

    /** `repetido` é verdadeiro quando a chave já tinha uma perda registrada (reenvio): nada novo foi gravado. */
    public record ResultadoPerda(Perda perda, boolean repetido) {
    }

    private record LoteLinha(UUID id, String lote, LocalDate validade, BigDecimal quantidade) {
    }

    private record PerdaLinha(UUID id, String impressao) {
    }

    public static final Set<String> MOTIVOS_PERDA = Set.of("VENCIMENTO", "AVARIA", "QUEBRA", "EXTRAVIO", "OUTRO");
    public static final int PADRAO_DIAS_ALERTA = 7;
    private static final BigDecimal MAX_QUANTIDADE = new BigDecimal("99999999999.999");
    private static final BigDecimal MAX_MINIMO = new BigDecimal("99999999999.999");
    private static final int LIMITE_PADRAO = 50;
    private static final int LIMITE_MAXIMO = 200;

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;
    private final FusoDaLoja fusos;

    public LoteService(JdbcClient jdbc, AuditoriaService auditoria,
                       FusoDaLoja fusos) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
        this.fusos = fusos;
    }

    /** O dia da loja: a validade vale até o fim do dia indicado. */
    public LocalDate hoje(UUID lojaId) {
        return fusos.hoje(lojaId);
    }

    /** Início do dia (no fuso da loja) como instante, para filtrar movimentos por data. */
    public OffsetDateTime inicioDoDia(UUID lojaId, LocalDate dia) {
        return dia.atStartOfDay(fusos.de(lojaId)).toOffsetDateTime();
    }

    // ---------- política ----------

    @Transactional(readOnly = true)
    public PoliticaValidade politica(UUID lojaId) {
        return jdbc.sql("""
                select bloquear_vencido, dias_alerta, atualizada_em from loja_politica_validade where loja_id = :l
                """).param("l", lojaId).query(PoliticaValidade.class).optional()
                .orElse(new PoliticaValidade(true, PADRAO_DIAS_ALERTA, null));
    }

    @Transactional
    public PoliticaValidade definirPolitica(SessaoUsuario ator, boolean bloquearVencido, int diasAlerta) {
        if (diasAlerta < 0 || diasAlerta > 365) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "DIAS_ALERTA_INVALIDO",
                    "Os dias de alerta devem ficar entre 0 e 365.");
        }
        jdbc.sql("""
                insert into loja_politica_validade (loja_id, bloquear_vencido, dias_alerta, atualizada_por)
                values (:l, :b, :d, :op)
                on conflict (loja_id) do update set bloquear_vencido = :b, dias_alerta = :d, atualizada_em = now(),
                    atualizada_por = :op
                """).param("l", ator.lojaId()).param("b", bloquearVencido).param("d", diasAlerta)
                .param("op", ator.usuarioId()).update();
        auditoria.registrar(ator.lojaId(), ator.usuarioId(), "POLITICA_VALIDADE_ALTERADA", "LOJA",
                ator.lojaId().toString(), "bloquearVencido=" + bloquearVencido + " diasAlerta=" + diasAlerta);
        return politica(ator.lojaId());
    }

    @Transactional(readOnly = true)
    public PoliticaProduto politicaProduto(UUID lojaId, UUID produtoId) {
        conferirProduto(lojaId, produtoId);
        return jdbc.sql("""
                select produto_id, estoque_minimo, controla_validade, atualizado_em
                from produto_estoque_politica where produto_id = :p and loja_id = :l
                """).param("p", produtoId).param("l", lojaId).query(PoliticaProduto.class).optional()
                .orElse(new PoliticaProduto(produtoId, BigDecimal.ZERO.setScale(3), false, null));
    }

    @Transactional
    public PoliticaProduto definirPoliticaProduto(SessaoUsuario ator, UUID produtoId, BigDecimal minimo,
                                                  boolean controlaValidade) {
        Unidade unidade = conferirProduto(ator.lojaId(), produtoId);
        if (minimo == null || minimo.signum() < 0 || minimo.stripTrailingZeros().scale() > 3
                || minimo.compareTo(MAX_MINIMO) > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "ESTOQUE_MINIMO_INVALIDO",
                    "O estoque mínimo não pode ser negativo e aceita no máximo 3 casas decimais.");
        }
        if (unidade.inteira() && minimo.stripTrailingZeros().scale() > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "ESTOQUE_MINIMO_INVALIDO",
                    "Produtos em " + unidade + " aceitam apenas estoque mínimo inteiro.");
        }
        jdbc.sql("""
                insert into produto_estoque_politica (produto_id, loja_id, estoque_minimo, controla_validade, atualizado_por)
                values (:p, :l, :m, :c, :op)
                on conflict (produto_id) do update set estoque_minimo = :m, controla_validade = :c,
                    atualizado_em = now(), atualizado_por = :op
                """).param("p", produtoId).param("l", ator.lojaId()).param("m", minimo.setScale(3))
                .param("c", controlaValidade).param("op", ator.usuarioId()).update();
        auditoria.registrar(ator.lojaId(), ator.usuarioId(), "POLITICA_ESTOQUE_PRODUTO_ALTERADA", "PRODUTO",
                produtoId.toString(), "estoqueMinimo=" + minimo.toPlainString() + " controlaValidade=" + controlaValidade);
        return politicaProduto(ator.lojaId(), produtoId);
    }

    private Unidade conferirProduto(UUID lojaId, UUID produtoId) {
        return jdbc.sql("select unidade from produto where id = :p and loja_id = :l")
                .param("p", produtoId).param("l", lojaId).query(String.class).optional().map(Unidade::valueOf)
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "PRODUTO_NAO_ENCONTRADO",
                        "Produto não encontrado."));
    }

    // ---------- entrada ----------

    /** Produto que controla validade não é recebido sem a data. Chamado antes de gravar o item do recebimento. */
    public void validarEntrada(UUID lojaId, UUID produtoId, LocalDate validade) {
        if (validade != null) {
            return;
        }
        boolean exige = jdbc.sql("select coalesce((select controla_validade from produto_estoque_politica "
                        + "where produto_id = :p and loja_id = :l), false)")
                .param("p", produtoId).param("l", lojaId).query(Boolean.class).single();
        if (exige) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "VALIDADE_OBRIGATORIA",
                    "Este produto controla validade: informe a validade do item recebido.");
        }
    }

    /**
     * Cria o lote do item recebido (quando há lote ou validade) e grava a entrada no razão por lote. Cada item de
     * recebimento vira um lote próprio: o recebimento só insere, e a atualização de quantidades só ocorre sob a
     * trava do saldo, sem risco de impasse com vendas.
     */
    public void registrarEntrada(UUID lojaId, UUID produtoId, UUID itemId, UUID movimentoId, String lote,
                                 LocalDate validade, BigDecimal quantidade) {
        if (lote == null && validade == null) {
            return;
        }
        UUID loteId = UUID.randomUUID();
        jdbc.sql("""
                insert into estoque_lote (id, loja_id, produto_id, lote, validade, quantidade_inicial, quantidade,
                                          recebimento_item_id)
                values (:id, :l, :p, :lote, :val, :q, :q, :item)
                """).param("id", loteId).param("l", lojaId).param("p", produtoId).param("lote", lote)
                .param("val", validade).param("q", quantidade).param("item", itemId).update();
        gravarRazao(lojaId, movimentoId, List.of(new Alocacao(loteId, quantidade)), 1);
    }

    // ---------- saída ----------

    /**
     * Aloca saídas do produto pelos lotes, do menor vencimento ao maior (lote sem validade por último), e já baixa a
     * quantidade dos lotes. Cada posição de `quantidades` (uma linha de venda, por exemplo) recebe a sua lista de
     * alocações; o chamador grava o razão com {@link #gravarRazao} depois de lançar o movimento.
     *
     * <p>Com `bloquearVencidos`, lote vencido não sai: se a quantidade pedida não couber nos lotes válidos e no estoque
     * sem lote, e existir estoque vencido, a saída é recusada (409 ITEM_VENCIDO). Sem estoque vencido, o que passar
     * dos lotes sai do saldo sem lote, e a política de saldo negativo decide o resto (como antes).
     *
     * <p>Trava a linha do saldo do produto: deve ser chamado antes de qualquer outra alteração do saldo.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<List<Alocacao>> alocarSaida(UUID lojaId, UUID produtoId, List<BigDecimal> quantidades,
                                            boolean bloquearVencidos) {
        BigDecimal saldo = travarSaldo(lojaId, produtoId);
        List<LoteLinha> lotes = new ArrayList<>(jdbc.sql("""
                select id, lote, validade, quantidade from estoque_lote
                where loja_id = :l and produto_id = :p and quantidade > 0
                order by validade nulls last, criado_em, id
                for update
                """).param("l", lojaId).param("p", produtoId).query(LoteLinha.class).list());
        List<List<Alocacao>> resultado = new ArrayList<>();
        if (lotes.isEmpty()) {
            quantidades.forEach(q -> resultado.add(List.of()));
            return resultado;
        }
        LocalDate hoje = hoje(lojaId);
        BigDecimal[] restante = lotes.stream().map(LoteLinha::quantidade).toArray(BigDecimal[]::new);
        BigDecimal somaLotes = BigDecimal.ZERO;
        for (BigDecimal r : restante) {
            somaLotes = somaLotes.add(r);
        }
        BigDecimal semLote = saldo.subtract(somaLotes).max(BigDecimal.ZERO);
        for (BigDecimal quantidade : quantidades) {
            BigDecimal falta = quantidade;
            List<Alocacao> linha = new ArrayList<>();
            for (int i = 0; i < lotes.size() && falta.signum() > 0; i++) {
                LoteLinha l = lotes.get(i);
                if (restante[i].signum() == 0 || (bloquearVencidos && vencido(l, hoje))) {
                    continue;
                }
                BigDecimal tira = falta.min(restante[i]);
                restante[i] = restante[i].subtract(tira);
                falta = falta.subtract(tira);
                linha.add(new Alocacao(l.id(), tira));
            }
            if (falta.signum() > 0) {
                BigDecimal vencidoBloqueado = BigDecimal.ZERO;
                LoteLinha primeiro = null;
                if (bloquearVencidos) {
                    for (int i = 0; i < lotes.size(); i++) {
                        if (restante[i].signum() > 0 && vencido(lotes.get(i), hoje)) {
                            vencidoBloqueado = vencidoBloqueado.add(restante[i]);
                            primeiro = primeiro == null ? lotes.get(i) : primeiro;
                        }
                    }
                }
                if (vencidoBloqueado.signum() > 0 && falta.compareTo(semLote) > 0) {
                    throw itemVencido(lojaId, produtoId, primeiro, vencidoBloqueado);
                }
                semLote = semLote.subtract(falta).max(BigDecimal.ZERO);
            }
            resultado.add(linha);
        }
        for (int i = 0; i < lotes.size(); i++) {
            BigDecimal tirado = lotes.get(i).quantidade().subtract(restante[i]);
            if (tirado.signum() > 0) {
                jdbc.sql("update estoque_lote set quantidade = :q where id = :id and loja_id = :l")
                        .param("q", restante[i]).param("id", lotes.get(i).id()).param("l", lojaId).update();
            }
        }
        return resultado;
    }

    private NegocioException itemVencido(UUID lojaId, UUID produtoId, LoteLinha lote, BigDecimal vencidoBloqueado) {
        String sku = jdbc.sql("select sku from produto where id = :p and loja_id = :l").param("p", produtoId)
                .param("l", lojaId).query(String.class).single();
        String qual = (lote.lote() == null ? "sem número" : lote.lote()) + ", venceu em " + lote.validade();
        return new NegocioException(HttpStatus.CONFLICT, "ITEM_VENCIDO", "O produto " + sku + " só tem estoque vencido ("
                + qual + "; " + vencidoBloqueado.stripTrailingZeros().toPlainString() + " em lotes vencidos) e a política "
                + "da loja bloqueia a saída. Registre a perda do lote vencido.");
    }

    private static boolean vencido(LoteLinha l, LocalDate hoje) {
        return l.validade() != null && l.validade().isBefore(hoje);
    }

    /**
     * Devolve ao(s) lote(s) de origem o que a venda tirou, na ordem dos lotes (menor vencimento primeiro), sem passar
     * do que a venda tirou de cada lote menos o que já foi devolvido. O que não veio de lote volta ao saldo sem lote.
     * Deve ser chamado depois que a linha do saldo do produto foi travada.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<Alocacao> devolver(UUID lojaId, UUID vendaItemId, BigDecimal quantidade) {
        List<Alocacao> disponiveis = jdbc.sql("""
                select ml.lote_id, -sum(ml.quantidade) - coalesce((
                           select sum(d.quantidade) from estoque_movimento_lote d
                           join estoque_movimento dm on dm.id = d.movimento_id
                           join venda_devolucao_item di on di.id = dm.origem_id and di.loja_id = dm.loja_id
                           where dm.tipo = 'DEVOLUCAO_CLIENTE' and dm.origem_tipo = 'DEVOLUCAO_ITEM'
                             and di.venda_item_id = :vi and d.lote_id = ml.lote_id), 0) as quantidade
                from estoque_movimento_lote ml
                join estoque_movimento m on m.id = ml.movimento_id
                join estoque_lote l on l.id = ml.lote_id
                where m.loja_id = :l and m.tipo = 'VENDA' and m.origem_tipo = 'VENDA_ITEM' and m.origem_id = :vi
                group by ml.lote_id, l.validade, l.criado_em
                order by l.validade nulls last, l.criado_em, ml.lote_id
                """).param("l", lojaId).param("vi", vendaItemId).query(Alocacao.class).list();
        List<Alocacao> volta = new ArrayList<>();
        BigDecimal falta = quantidade;
        for (Alocacao a : disponiveis) {
            if (falta.signum() <= 0) {
                break;
            }
            BigDecimal repor = falta.min(a.quantidade());
            if (repor.signum() <= 0) {
                continue;
            }
            jdbc.sql("update estoque_lote set quantidade = quantidade + :q where id = :id and loja_id = :l")
                    .param("q", repor).param("id", a.loteId()).param("l", lojaId).update();
            volta.add(new Alocacao(a.loteId(), repor));
            falta = falta.subtract(repor);
        }
        return volta;
    }

    /** Grava no razão por lote o que o movimento fez em cada lote. `sinal` é +1 (entrada) ou -1 (saída). */
    public void gravarRazao(UUID lojaId, UUID movimentoId, List<Alocacao> alocacoes, int sinal) {
        for (Alocacao a : alocacoes) {
            jdbc.sql("""
                    insert into estoque_movimento_lote (id, loja_id, movimento_id, lote_id, quantidade)
                    values (:id, :l, :m, :lote, :q)
                    """).param("id", UUID.randomUUID()).param("l", lojaId).param("m", movimentoId)
                    .param("lote", a.loteId()).param("q", a.quantidade().multiply(BigDecimal.valueOf(sinal))).update();
        }
    }

    /** Garante a linha do saldo e a trava até o fim da transação; devolve o saldo atual. */
    private BigDecimal travarSaldo(UUID lojaId, UUID produtoId) {
        jdbc.sql("insert into estoque_saldo (produto_id, loja_id, quantidade) values (:p, :l, 0) on conflict (produto_id) do nothing")
                .param("p", produtoId).param("l", lojaId).update();
        return jdbc.sql("select quantidade from estoque_saldo where produto_id = :p and loja_id = :l for update")
                .param("p", produtoId).param("l", lojaId).query(BigDecimal.class).single();
    }

    // ---------- perda (descarte) ----------

    /**
     * Registra a perda: baixa o saldo e o lote, grava o movimento PERDA, o razão por lote e a auditoria. Com `loteId`
     * a perda sai daquele lote (descarte de um lote vencido, por exemplo); sem ele, sai pelo primeiro vencimento. A
     * perda nunca passa do saldo. Reenviar a mesma chave devolve a perda original, sem nova baixa.
     */
    @Transactional
    public ResultadoPerda registrarPerda(SessaoUsuario ator, String chave, UUID produtoId, UUID loteId,
                                         BigDecimal quantidade, String motivo, String observacao) {
        UUID lojaId = ator.lojaId();
        String chaveNorm = chave == null ? "" : chave.trim();
        if (chaveNorm.isEmpty() || chaveNorm.length() > 80) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CHAVE_OPERACAO_INVALIDA",
                    "Informe a chave da operação (até 80 caracteres), gerada uma vez por perda.");
        }
        if (produtoId == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PRODUTO_INVALIDO", "Informe o produto da perda.");
        }
        String motivoNorm = motivo == null ? "" : motivo.trim().toUpperCase();
        if (!MOTIVOS_PERDA.contains(motivoNorm)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "MOTIVO_INVALIDO",
                    "Motivo inválido. Use um destes: " + String.join(", ", MOTIVOS_PERDA.stream().sorted().toList()) + ".");
        }
        String obs = EstoqueService.vazioParaNulo(observacao, 200, "OBSERVACAO_INVALIDA");
        if ((motivoNorm.equals("EXTRAVIO") || motivoNorm.equals("OUTRO")) && (obs == null || obs.length() < 3)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "OBSERVACAO_OBRIGATORIA",
                    "Perda por " + motivoNorm + " exige uma observação de pelo menos 3 caracteres.");
        }
        if (quantidade == null || quantidade.signum() <= 0 || quantidade.stripTrailingZeros().scale() > 3
                || quantidade.compareTo(MAX_QUANTIDADE) > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "QUANTIDADE_INVALIDA",
                    "A quantidade deve ser maior que zero, com no máximo 3 casas decimais.");
        }
        BigDecimal qtd = quantidade.setScale(3);
        Unidade unidade = conferirProduto(lojaId, produtoId);
        if (unidade.inteira() && qtd.stripTrailingZeros().scale() > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "QUANTIDADE_INVALIDA",
                    "Produtos em " + unidade + " aceitam apenas quantidade inteira.");
        }
        String impressao = impressao(produtoId, loteId, qtd, motivoNorm, obs);

        if (loteId != null) {
            boolean existe = jdbc.sql("select exists (select 1 from estoque_lote where id = :id and loja_id = :l and produto_id = :p)")
                    .param("id", loteId).param("l", lojaId).param("p", produtoId).query(Boolean.class).single();
            if (!existe) {
                throw new NegocioException(HttpStatus.NOT_FOUND, "LOTE_NAO_ENCONTRADO",
                        "Lote não encontrado para este produto nesta loja.");
            }
        }
        UUID id = UUID.randomUUID();
        UUID movimentoId = UUID.randomUUID();
        // A trava do saldo do produto vem primeiro, antes de qualquer outra trava (lote, chave): vendas, devoluções e
        // perdas do mesmo produto se serializam nela e nunca esperam umas pelas outras em ordem inversa (impasse).
        BigDecimal saldo = travarSaldo(lojaId, produtoId);
        PerdaLinha anterior = perdaDaChave(lojaId, chaveNorm);
        if (anterior != null) {
            return reenvioPerda(lojaId, anterior, impressao);
        }
        // Reserva a chave antes de qualquer baixa; o índice único (loja, chave) é a garantia final.
        int criado = jdbc.sql("""
                insert into estoque_perda (id, loja_id, chave_operacao, impressao, produto_id, lote_id, quantidade, motivo,
                                           observacao, movimento_id, operador_id)
                values (:id, :l, :chave, :imp, :p, :lote, :q, :mot, :obs, :mov, :op)
                on conflict (loja_id, chave_operacao) do nothing
                """).param("id", id).param("l", lojaId).param("chave", chaveNorm).param("imp", impressao)
                .param("p", produtoId).param("lote", loteId).param("q", qtd).param("mot", motivoNorm).param("obs", obs)
                .param("mov", movimentoId).param("op", ator.usuarioId()).update();
        if (criado == 0) {
            return reenvioPerda(lojaId, perdaDaChave(lojaId, chaveNorm), impressao);
        }
        if (qtd.compareTo(saldo) > 0) {
            throw new NegocioException(HttpStatus.CONFLICT, "SALDO_INSUFICIENTE", "A perda de "
                    + qtd.stripTrailingZeros().toPlainString() + " passa do saldo de "
                    + saldo.stripTrailingZeros().toPlainString() + ".");
        }
        List<Alocacao> alocacoes;
        if (loteId != null) {
            LoteLinha lote = jdbc.sql("""
                    select id, lote, validade, quantidade from estoque_lote
                    where id = :id and loja_id = :l and produto_id = :p for update
                    """).param("id", loteId).param("l", lojaId).param("p", produtoId).query(LoteLinha.class).optional()
                    .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "LOTE_NAO_ENCONTRADO",
                            "Lote não encontrado para este produto nesta loja."));
            if (qtd.compareTo(lote.quantidade()) > 0) {
                throw new NegocioException(HttpStatus.CONFLICT, "LOTE_SALDO_INSUFICIENTE", "O lote tem "
                        + lote.quantidade().stripTrailingZeros().toPlainString() + " e a perda pede "
                        + qtd.stripTrailingZeros().toPlainString() + ".");
            }
            if (motivoNorm.equals("VENCIMENTO") && !vencido(lote, hoje(lojaId))) {
                throw new NegocioException(HttpStatus.CONFLICT, "LOTE_NAO_VENCIDO",
                        "O lote ainda está dentro da validade; use outro motivo (AVARIA, QUEBRA...).");
            }
            jdbc.sql("update estoque_lote set quantidade = quantidade - :q where id = :id and loja_id = :l")
                    .param("q", qtd).param("id", loteId).param("l", lojaId).update();
            alocacoes = List.of(new Alocacao(loteId, qtd));
        } else {
            alocacoes = alocarSaida(lojaId, produtoId, List.of(qtd), false).get(0);
        }
        jdbc.sql("update estoque_saldo set quantidade = quantidade - :q, atualizado_em = now() where produto_id = :p and loja_id = :l")
                .param("q", qtd).param("p", produtoId).param("l", lojaId).update();
        jdbc.sql("""
                insert into estoque_movimento (id, loja_id, produto_id, tipo, quantidade, origem_tipo, origem_id, operador_id)
                values (:id, :l, :p, 'PERDA', :q, 'PERDA', :o, :op)
                """).param("id", movimentoId).param("l", lojaId).param("p", produtoId).param("q", qtd.negate())
                .param("o", id).param("op", ator.usuarioId()).update();
        gravarRazao(lojaId, movimentoId, alocacoes, -1);
        auditoria.registrar(lojaId, ator.usuarioId(), "PERDA_REGISTRADA", "PERDA", id.toString(),
                "produto=" + produtoId + " lote=" + loteId + " quantidade=" + qtd.toPlainString() + " motivo=" + motivoNorm
                        + " movimento=" + movimentoId + " chave=" + chaveNorm);
        return new ResultadoPerda(obterPerda(lojaId, id), false);
    }

    private PerdaLinha perdaDaChave(UUID lojaId, String chave) {
        return jdbc.sql("select id, impressao from estoque_perda where loja_id = :l and chave_operacao = :c")
                .param("l", lojaId).param("c", chave).query(PerdaLinha.class).optional().orElse(null);
    }

    /** A chave já existe: mesmo conteúdo devolve o original; conteúdo diferente é conflito de uso da chave. */
    private ResultadoPerda reenvioPerda(UUID lojaId, PerdaLinha existente, String impressao) {
        if (!existente.impressao().equals(impressao)) {
            throw new NegocioException(HttpStatus.CONFLICT, "CHAVE_OPERACAO_REUTILIZADA",
                    "Esta chave de operação já foi usada com outro conteúdo.");
        }
        return new ResultadoPerda(obterPerda(lojaId, existente.id()), true);
    }

    @Transactional(readOnly = true)
    public Perda obterPerda(UUID lojaId, UUID id) {
        return jdbc.sql(SELECT_PERDA + " where pe.id = :id and pe.loja_id = :l").param("id", id).param("l", lojaId)
                .query(Perda.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "PERDA_NAO_ENCONTRADA", "Perda não encontrada."));
    }

    @Transactional(readOnly = true)
    public List<Perda> listarPerdas(UUID lojaId, UUID produtoId, int limite, int deslocamento) {
        return jdbc.sql(SELECT_PERDA + """
                 where pe.loja_id = :l and (cast(:p as uuid) is null or pe.produto_id = :p)
                 order by pe.criado_em desc, pe.id limit :lim offset :off
                """).param("l", lojaId).param("p", produtoId).param("lim", limite(limite))
                .param("off", Math.max(deslocamento, 0)).query(Perda.class).list();
    }

    private static final String SELECT_PERDA = """
            select pe.id, pe.chave_operacao, pe.produto_id, p.sku, p.descricao, pe.lote_id, l.lote, pe.quantidade,
                   pe.motivo, pe.observacao, pe.movimento_id, pe.operador_id, pe.criado_em
            from estoque_perda pe join produto p on p.id = pe.produto_id
            left join estoque_lote l on l.id = pe.lote_id
            """;

    // ---------- consulta de lotes ----------

    /** Lotes do produto (ou da loja) em ordem de primeiro vencimento. Por padrão só os que ainda têm saldo. */
    @Transactional(readOnly = true)
    public List<Lote> lotes(UUID lojaId, UUID produtoId, boolean incluirZerados, int limite, int deslocamento) {
        if (produtoId != null) {
            conferirProduto(lojaId, produtoId);
        }
        PoliticaValidade pol = politica(lojaId);
        LocalDate hoje = hoje(lojaId);
        return jdbc.sql(SELECT_LOTE + """
                 where l.loja_id = :l and (cast(:p as uuid) is null or l.produto_id = :p)
                   and (:zerados or l.quantidade > 0)
                 order by l.validade nulls last, l.criado_em, l.id limit :lim offset :off
                """).param("l", lojaId).param("p", produtoId).param("zerados", incluirZerados)
                .param("lim", limite(limite)).param("off", Math.max(deslocamento, 0)).query(LoteBruto.class).list()
                .stream().map(b -> b.paraLote(hoje, pol.diasAlerta())).toList();
    }

    @Transactional(readOnly = true)
    public Lote lote(UUID lojaId, UUID loteId) {
        PoliticaValidade pol = politica(lojaId);
        return jdbc.sql(SELECT_LOTE + " where l.id = :id and l.loja_id = :l").param("id", loteId).param("l", lojaId)
                .query(LoteBruto.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "LOTE_NAO_ENCONTRADO", "Lote não encontrado."))
                .paraLote(hoje(lojaId), pol.diasAlerta());
    }

    /** Razão do lote: cada movimento que o alterou (recebimento, venda, devolução, perda, ajuste). */
    @Transactional(readOnly = true)
    public List<MovimentoLote> movimentosDoLote(UUID lojaId, UUID loteId) {
        lote(lojaId, loteId);
        return jdbc.sql("""
                select m.id as movimento_id, m.tipo, ml.quantidade, m.origem_tipo, m.origem_id, m.operador_id, m.criado_em
                from estoque_movimento_lote ml join estoque_movimento m on m.id = ml.movimento_id
                where ml.lote_id = :lote and ml.loja_id = :l order by m.criado_em, m.id
                """).param("lote", loteId).param("l", lojaId).query(MovimentoLote.class).list();
    }

    /**
     * Sugere de onde tirar `quantidade` do produto: lotes pelo primeiro vencimento, sem os vencidos quando a política
     * bloqueia. `semLote` é o estoque do produto que não pertence a lote algum; `vencidoBloqueado`, o que está
     * parado em lotes vencidos.
     */
    @Transactional(readOnly = true)
    public SugestaoSaida sugerirSaida(UUID lojaId, UUID produtoId, BigDecimal quantidade) {
        conferirProduto(lojaId, produtoId);
        if (quantidade == null || quantidade.signum() <= 0 || quantidade.stripTrailingZeros().scale() > 3
                || quantidade.compareTo(MAX_QUANTIDADE) > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "QUANTIDADE_INVALIDA",
                    "A quantidade deve ser maior que zero, com no máximo 3 casas decimais.");
        }
        boolean bloquear = politica(lojaId).bloquearVencido();
        LocalDate hoje = hoje(lojaId);
        List<LoteLinha> lotes = jdbc.sql("""
                select id, lote, validade, quantidade from estoque_lote
                where loja_id = :l and produto_id = :p and quantidade > 0
                order by validade nulls last, criado_em, id
                """).param("l", lojaId).param("p", produtoId).query(LoteLinha.class).list();
        BigDecimal saldo = jdbc.sql("select coalesce((select quantidade from estoque_saldo where produto_id = :p and loja_id = :l), 0)")
                .param("p", produtoId).param("l", lojaId).query(BigDecimal.class).single();
        BigDecimal somaLotes = lotes.stream().map(LoteLinha::quantidade).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal semLote = saldo.subtract(somaLotes).max(BigDecimal.ZERO);
        BigDecimal vencidoBloqueado = BigDecimal.ZERO;
        BigDecimal falta = quantidade;
        List<Retirada> retiradas = new ArrayList<>();
        for (LoteLinha l : lotes) {
            if (bloquear && vencido(l, hoje)) {
                vencidoBloqueado = vencidoBloqueado.add(l.quantidade());
                continue;
            }
            if (falta.signum() > 0) {
                BigDecimal tira = falta.min(l.quantidade());
                retiradas.add(new Retirada(l.id(), l.lote(), l.validade(), tira));
                falta = falta.subtract(tira);
            }
        }
        BigDecimal doSemLote = falta.min(semLote);
        falta = falta.subtract(doSemLote);
        return new SugestaoSaida(produtoId, quantidade, bloquear, retiradas, semLote, vencidoBloqueado, falta.signum() == 0);
    }

    private record LoteBruto(UUID id, UUID produtoId, String sku, String descricao, String lote, LocalDate validade,
                             BigDecimal quantidadeInicial, BigDecimal quantidade, UUID recebimentoItemId,
                             OffsetDateTime criadoEm) {
        Lote paraLote(LocalDate hoje, int diasAlerta) {
            Long dias = validade == null ? null : ChronoUnit.DAYS.between(hoje, validade);
            String situacao = dias == null ? "SEM_VALIDADE" : dias < 0 ? "VENCIDO" : dias <= diasAlerta ? "A_VENCER" : "VALIDO";
            return new Lote(id, produtoId, sku, descricao, lote, validade, quantidadeInicial, quantidade, situacao, dias,
                    recebimentoItemId, criadoEm);
        }
    }

    private static final String SELECT_LOTE = """
            select l.id, l.produto_id, p.sku, p.descricao, l.lote, l.validade, l.quantidade_inicial, l.quantidade,
                   l.recebimento_item_id, l.criado_em
            from estoque_lote l join produto p on p.id = l.produto_id
            """;

    // ---------- apoio ----------

    private static String impressao(UUID produtoId, UUID loteId, BigDecimal qtd, String motivo, String obs) {
        String base = produtoId + "|" + (loteId == null ? "" : loteId) + "|" + qtd.toPlainString() + "|" + motivo + "|"
                + (obs == null ? "" : obs);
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
