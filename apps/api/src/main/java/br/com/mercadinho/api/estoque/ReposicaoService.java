package br.com.mercadinho.api.estoque;

import br.com.mercadinho.api.catalogo.Unidade;
import br.com.mercadinho.api.comum.NegocioException;
import br.com.mercadinho.api.estoque.LoteService.Lote;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Alertas de vencimento e de reposição, e a simulação que projeta vencimentos e falta de mercadoria (EST-03).
 * Tudo é consulta: nada aqui altera saldo, lote ou movimento.
 */
@Service
public class ReposicaoService {

    /** Produto com saldo menor que o estoque mínimo. `aReceber` é o que ainda falta chegar de pedidos de compra abertos. */
    public record ItemAbaixoDoMinimo(UUID produtoId, String sku, String descricao, Unidade unidade, BigDecimal saldo,
                                     BigDecimal estoqueMinimo, BigDecimal falta, BigDecimal aReceber,
                                     BigDecimal sugestaoCompra) {
    }

    public record Alertas(java.time.LocalDate dataBase, int diasAlerta, List<Lote> vencidos, List<Lote> aVencer,
                          List<ItemAbaixoDoMinimo> abaixoDoMinimo) {
    }

    /** Lote que, no ritmo de venda atual, não será vendido antes de vencer. */
    public record LoteEmRisco(UUID loteId, String lote, LocalDate validade, BigDecimal quantidade,
                              BigDecimal vendaPrevista, BigDecimal quantidadeEmRisco, boolean jaVencido) {
    }

    public record ProdutoSimulado(UUID produtoId, String sku, String descricao, Unidade unidade, BigDecimal saldo,
                                  BigDecimal estoqueMinimo, BigDecimal consumoDiario, BigDecimal diasDeCobertura,
                                  BigDecimal saldoProjetado, boolean abaixoDoMinimoHoje, boolean abaixoDoMinimoNoHorizonte,
                                  boolean faltaPrevista, LocalDate dataPrevistaDeFalta, BigDecimal sugestaoCompra,
                                  BigDecimal quantidadeEmRisco, List<LoteEmRisco> lotesEmRisco) {
    }

    public record ResumoSimulacao(int produtosAvaliados, int produtosComVencimento, int produtosComFalta,
                                  int produtosAbaixoDoMinimo, BigDecimal quantidadeEmRisco) {
    }

    public record Simulacao(LocalDate dataBase, int horizonteDias, int janelaConsumoDias, boolean bloqueiaVencido,
                            ResumoSimulacao resumo, List<ProdutoSimulado> produtos) {
    }

    private record SaldoLinha(UUID produtoId, String sku, String descricao, Unidade unidade, BigDecimal saldo,
                              BigDecimal estoqueMinimo) {
    }

    private record ConsumoLinha(UUID produtoId, BigDecimal quantidade) {
    }

    private record LoteSimLinha(UUID id, UUID produtoId, String lote, LocalDate validade, BigDecimal quantidade) {
    }

    private record AReceberLinha(UUID produtoId, BigDecimal quantidade) {
    }

    public static final int MAX_HORIZONTE_DIAS = 180;
    public static final int MAX_JANELA_DIAS = 180;
    private static final int LIMITE_ALERTAS = 500;

    private final JdbcClient jdbc;
    private final LoteService lotes;

    public ReposicaoService(JdbcClient jdbc, LoteService lotes) {
        this.jdbc = jdbc;
        this.lotes = lotes;
    }

    // ---------- alertas ----------

    /**
     * Lotes vencidos e que vencem em até `dias` (padrão: o alerta da política da loja) e produtos abaixo do mínimo.
     * Só entram lotes com saldo.
     */
    @Transactional(readOnly = true)
    public Alertas alertas(UUID lojaId, Integer dias) {
        int diasAlerta = dias == null ? lotes.politica(lojaId).diasAlerta() : dias;
        if (diasAlerta < 0 || diasAlerta > 365) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "DIAS_ALERTA_INVALIDO", "Os dias devem ficar entre 0 e 365.");
        }
        LocalDate hoje = lotes.hoje(lojaId);
        List<Lote> comValidade = lotes.lotes(lojaId, null, false, LIMITE_ALERTAS, 0).stream()
                .filter(l -> l.validade() != null && !l.validade().isAfter(hoje.plusDays(diasAlerta))).toList();
        List<Lote> vencidos = comValidade.stream().filter(l -> l.validade().isBefore(hoje)).toList();
        List<Lote> aVencer = comValidade.stream().filter(l -> !l.validade().isBefore(hoje)).toList();
        return new Alertas(hoje, diasAlerta, vencidos, aVencer, abaixoDoMinimo(lojaId));
    }

    @Transactional(readOnly = true)
    public List<ItemAbaixoDoMinimo> abaixoDoMinimo(UUID lojaId) {
        Map<UUID, BigDecimal> aReceber = aReceber(lojaId);
        List<ItemAbaixoDoMinimo> itens = new ArrayList<>();
        for (SaldoLinha s : saldosComPolitica(lojaId)) {
            if (s.estoqueMinimo().signum() > 0 && s.saldo().compareTo(s.estoqueMinimo()) < 0) {
                BigDecimal falta = s.estoqueMinimo().subtract(s.saldo());
                BigDecimal receber = aReceber.getOrDefault(s.produtoId(), BigDecimal.ZERO);
                itens.add(new ItemAbaixoDoMinimo(s.produtoId(), s.sku(), s.descricao(), s.unidade(), s.saldo(),
                        s.estoqueMinimo(), falta, receber, arredondar(falta.subtract(receber).max(BigDecimal.ZERO), s.unidade())));
            }
        }
        itens.sort(Comparator.comparing(ItemAbaixoDoMinimo::falta).reversed().thenComparing(ItemAbaixoDoMinimo::sku));
        return itens;
    }

    // ---------- simulação ----------

    /**
     * Projeta a loja `horizonteDias` à frente no ritmo de venda dos últimos `janelaConsumoDias` (vendas menos
     * devoluções, média por dia). Aponta (1) lotes que não serão vendidos antes de vencer, supondo saída pelo
     * primeiro vencimento, e (2) produtos que ficam abaixo do mínimo ou sem estoque dentro do horizonte, com a
     * compra sugerida. É uma estimativa para decidir compra e promoção, não um lançamento: nada é gravado.
     */
    @Transactional(readOnly = true)
    public Simulacao simular(UUID lojaId, int horizonteDias, int janelaConsumoDias) {
        if (horizonteDias < 1 || horizonteDias > MAX_HORIZONTE_DIAS) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "HORIZONTE_INVALIDO",
                    "O horizonte deve ficar entre 1 e " + MAX_HORIZONTE_DIAS + " dias.");
        }
        if (janelaConsumoDias < 1 || janelaConsumoDias > MAX_JANELA_DIAS) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "JANELA_INVALIDA",
                    "A janela de consumo deve ficar entre 1 e " + MAX_JANELA_DIAS + " dias.");
        }
        LocalDate hoje = lotes.hoje(lojaId);
        boolean bloqueia = lotes.politica(lojaId).bloquearVencido();

        Map<UUID, SaldoLinha> saldos = new LinkedHashMap<>();
        saldosComPolitica(lojaId).forEach(s -> saldos.put(s.produtoId(), s));
        Map<UUID, BigDecimal> consumo = new HashMap<>();
        jdbc.sql("""
                select produto_id, -sum(quantidade) as quantidade from estoque_movimento
                where loja_id = :l and tipo in ('VENDA', 'DEVOLUCAO_CLIENTE')
                  and criado_em >= :ini
                group by produto_id
                """)
                .param("l", lojaId).param("ini", lotes.inicioDoDia(lojaId, hoje.minusDays(janelaConsumoDias))).query(ConsumoLinha.class).list()
                .forEach(c -> consumo.put(c.produtoId(), c.quantidade().max(BigDecimal.ZERO)));
        Map<UUID, List<LoteSimLinha>> lotesPorProduto = new HashMap<>();
        jdbc.sql("""
                select id, produto_id, lote, validade, quantidade from estoque_lote
                where loja_id = :l and quantidade > 0
                order by validade nulls last, criado_em, id
                """).param("l", lojaId).query(LoteSimLinha.class).list()
                .forEach(l -> lotesPorProduto.computeIfAbsent(l.produtoId(), k -> new ArrayList<>()).add(l));
        Map<UUID, BigDecimal> aReceber = aReceber(lojaId);

        List<ProdutoSimulado> produtos = new ArrayList<>();
        int avaliados = 0;
        int comVencimento = 0;
        int comFalta = 0;
        int abaixoMinimo = 0;
        BigDecimal totalEmRisco = BigDecimal.ZERO;
        for (SaldoLinha s : saldos.values()) {
            BigDecimal diario = consumo.getOrDefault(s.produtoId(), BigDecimal.ZERO)
                    .divide(BigDecimal.valueOf(janelaConsumoDias), 6, RoundingMode.HALF_UP);
            List<LoteSimLinha> lotesDoProduto = lotesPorProduto.getOrDefault(s.produtoId(), List.of());
            boolean relevante = s.estoqueMinimo().signum() > 0 || diario.signum() > 0 || !lotesDoProduto.isEmpty();
            if (!relevante) {
                continue;
            }
            avaliados++;
            List<LoteEmRisco> risco = lotesEmRisco(lotesDoProduto, diario, hoje, horizonteDias, bloqueia, s.unidade());
            BigDecimal emRisco = risco.stream().map(LoteEmRisco::quantidadeEmRisco).reduce(BigDecimal.ZERO, BigDecimal::add);

            BigDecimal demandaHorizonte = diario.multiply(BigDecimal.valueOf(horizonteDias));
            BigDecimal projetado = s.saldo().subtract(demandaHorizonte).setScale(3, RoundingMode.HALF_UP);
            BigDecimal cobertura = diario.signum() > 0 && s.saldo().signum() > 0
                    ? s.saldo().divide(diario, 1, RoundingMode.HALF_UP) : null;
            boolean abaixoHoje = s.estoqueMinimo().signum() > 0 && s.saldo().compareTo(s.estoqueMinimo()) < 0;
            boolean abaixoHorizonte = s.estoqueMinimo().signum() > 0 && projetado.compareTo(s.estoqueMinimo()) < 0;
            // falta: o estoque acaba dentro do horizonte (ou já está zerado/negativo e há venda no ritmo atual)
            boolean falta = diario.signum() > 0 && projetado.signum() < 0;
            LocalDate dataFalta = null;
            if (diario.signum() > 0 && falta) {
                long dias = s.saldo().signum() <= 0 ? 0 : s.saldo().divide(diario, 0, RoundingMode.CEILING).longValue();
                dataFalta = hoje.plusDays(Math.min(dias, horizonteDias));
            }
            // Compra sugerida: o necessário para chegar ao fim do horizonte no mínimo, descontado o que já está a caminho.
            BigDecimal necessario = s.estoqueMinimo().add(demandaHorizonte).subtract(s.saldo())
                    .subtract(aReceber.getOrDefault(s.produtoId(), BigDecimal.ZERO)).max(BigDecimal.ZERO);
            BigDecimal sugestao = arredondar(necessario, s.unidade());

            if (!risco.isEmpty()) {
                comVencimento++;
                totalEmRisco = totalEmRisco.add(emRisco);
            }
            if (falta) {
                comFalta++;
            }
            if (abaixoHoje || abaixoHorizonte) {
                abaixoMinimo++;
            }
            if (!risco.isEmpty() || falta || abaixoHoje || abaixoHorizonte) {
                produtos.add(new ProdutoSimulado(s.produtoId(), s.sku(), s.descricao(), s.unidade(), s.saldo(),
                        s.estoqueMinimo(), diario.setScale(3, RoundingMode.HALF_UP), cobertura, projetado, abaixoHoje,
                        abaixoHorizonte, falta, dataFalta, sugestao, emRisco, risco));
            }
        }
        produtos.sort(Comparator.comparing((ProdutoSimulado p) -> !p.faltaPrevista())
                .thenComparing(p -> p.quantidadeEmRisco().signum() == 0).thenComparing(ProdutoSimulado::sku));
        return new Simulacao(hoje, horizonteDias, janelaConsumoDias, bloqueia,
                new ResumoSimulacao(avaliados, comVencimento, comFalta, abaixoMinimo, totalEmRisco), produtos);
    }

    /**
     * Saída pelo primeiro vencimento no ritmo `diario`: a demanda acumulada até a validade de cada lote, menos o que
     * os lotes anteriores já absorveram, é o que o lote consegue vender antes de vencer. O resto é perda prevista.
     * Lote já vencido vira perda inteira (com bloqueio ligado ele não é vendido; sem bloqueio, a simulação o trata da
     * mesma forma, pois não deve ser oferecido ao cliente). Só entram lotes que vencem dentro do horizonte.
     */
    private List<LoteEmRisco> lotesEmRisco(List<LoteSimLinha> lotes, BigDecimal diario, LocalDate hoje, int horizonte,
                                           boolean bloqueia, Unidade unidade) {
        List<LoteEmRisco> risco = new ArrayList<>();
        BigDecimal vendidoAntes = BigDecimal.ZERO;
        for (LoteSimLinha l : lotes) {
            if (l.validade() == null) {
                continue;
            }
            if (l.validade().isBefore(hoje)) {
                risco.add(new LoteEmRisco(l.id(), l.lote(), l.validade(), l.quantidade(), BigDecimal.ZERO.setScale(3),
                        l.quantidade(), true));
                continue;
            }
            long dias = ChronoUnit.DAYS.between(hoje, l.validade());
            BigDecimal demandaAteVencer = diario.multiply(BigDecimal.valueOf(dias));
            BigDecimal vende = demandaAteVencer.subtract(vendidoAntes).max(BigDecimal.ZERO).min(l.quantidade());
            vendidoAntes = vendidoAntes.add(vende);
            BigDecimal perde = l.quantidade().subtract(vende);
            if (dias <= horizonte && perde.compareTo(new BigDecimal("0.0005")) >= 0) {
                BigDecimal venda = arredondar(vende, unidade);
                risco.add(new LoteEmRisco(l.id(), l.lote(), l.validade(), l.quantidade(), venda,
                        l.quantidade().subtract(venda), false));
            }
        }
        return risco;
    }

    // ---------- apoio ----------

    private List<SaldoLinha> saldosComPolitica(UUID lojaId) {
        return jdbc.sql("""
                select p.id as produto_id, p.sku, p.descricao, p.unidade, coalesce(s.quantidade, 0) as saldo,
                       coalesce(pol.estoque_minimo, 0) as estoque_minimo
                from produto p
                left join estoque_saldo s on s.produto_id = p.id
                left join produto_estoque_politica pol on pol.produto_id = p.id
                where p.loja_id = :l and p.ativo
                order by lower(p.descricao), p.id
                """).param("l", lojaId).query(SaldoLinha.class).list();
    }

    /** Quanto ainda falta chegar por produto, em pedidos de compra aprovados ou com recebimento parcial. */
    private Map<UUID, BigDecimal> aReceber(UUID lojaId) {
        Map<UUID, BigDecimal> mapa = new HashMap<>();
        jdbc.sql("""
                select i.produto_id, sum(i.quantidade - i.quantidade_recebida - i.quantidade_cancelada) as quantidade
                from pedido_compra_item i join pedido_compra c on c.id = i.pedido_id and c.loja_id = i.loja_id
                where i.loja_id = :l and c.status in ('APROVADO', 'PARCIAL')
                  and i.quantidade > i.quantidade_recebida + i.quantidade_cancelada
                group by i.produto_id
                """).param("l", lojaId).query(AReceberLinha.class).list()
                .forEach(a -> mapa.put(a.produtoId(), a.quantidade()));
        return mapa;
    }

    /** Unidades inteiras (UN, CX, PCT) arredondam para cima: não se compra meia caixa. */
    private static BigDecimal arredondar(BigDecimal q, Unidade unidade) {
        return unidade.inteira() ? q.setScale(0, RoundingMode.CEILING).setScale(3) : q.setScale(3, RoundingMode.HALF_UP);
    }
}
