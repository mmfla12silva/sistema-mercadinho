package br.com.mercadinho.api.financeiro;

import br.com.mercadinho.api.configuracao.FusoDaLoja;
import br.com.mercadinho.api.comum.NegocioException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Apuração financeira e margem gerencial (FIN-04). Para um período, calcula por loja:
 * <ul>
 *   <li><b>Competência</b>: receita (vendas menos devoluções e cancelamentos, na data do registro), custo da
 *   mercadoria vendida pelo custo histórico, taxas, perdas e despesas classificadas, até o resultado gerencial;</li>
 *   <li><b>Caixa</b>: o que entrou e saiu de fato (dinheiro das vendas, recebimentos e pagamentos pela data efetiva),
 *   separado da competência;</li>
 *   <li><b>Conferências</b>: cada valor da competência contra a sua contrapartida em caixa e títulos.</li>
 * </ul>
 * Tudo sai de lançamentos imutáveis (vendas, devoluções, baixas, razão de estoque), de modo que a mesma apuração
 * repetida dá o mesmo resultado. O custo só é calculado com o critério definido pela loja.
 */
@Service
public class ApuracaoFinanceiraService {

    public static final int MAX_DIAS = 366;

    public record Valor(String chave, String descricao, BigDecimal valor) {
    }

    /** Competência: nulos em custo, lucro e resultado indicam critério de custo ainda não definido. */
    public record Competencia(BigDecimal vendas, BigDecimal devolucoes, BigDecimal ajustesReceita,
                              BigDecimal receitaLiquida, BigDecimal custoMercadoria, BigDecimal lucroBruto,
                              BigDecimal margemBrutaPercentual, BigDecimal taxas, List<Valor> perdas,
                              BigDecimal totalPerdas, BigDecimal contribuicao, BigDecimal contribuicaoPercentual,
                              List<Valor> despesas, BigDecimal totalDespesas, BigDecimal resultado) {
    }

    public record Caixa(BigDecimal vendasDinheiro, BigDecimal devolucoesDinheiro, BigDecimal recebimentos,
                        BigDecimal estornosRecebimentos, BigDecimal pagamentos, BigDecimal estornosPagamentos,
                        BigDecimal entradas, BigDecimal saidas, BigDecimal saldoMovimento) {
    }

    /** {@code diferenca = esperado - apurado}; qualquer diferença exige aceite justificado para fechar. */
    public record Conferencia(String codigo, String descricao, BigDecimal esperado, BigDecimal apurado,
                              BigDecimal diferenca) {
    }

    /** Impedimento que nenhuma justificativa supera: o fechamento só acontece depois de resolvido. */
    public record Pendencia(String codigo, String mensagem) {
    }

    public record Produto(UUID produtoId, String sku, String descricao, BigDecimal quantidade, BigDecimal receita,
                          BigDecimal custo, BigDecimal lucro, BigDecimal margemPercentual) {
    }

    public record AjusteLancado(UUID id, UUID fechamentoId, String classe, BigDecimal valor, String descricao,
                                LocalDate dataLancamento) {
    }

    public record Apuracao(LocalDate de, LocalDate ate, String criterioCusto, boolean custoCompleto,
                           Competencia competencia, Caixa caixa, List<Conferencia> conferencias,
                           List<Pendencia> pendencias, List<Produto> produtos, List<AjusteLancado> ajustes,
                           boolean semDivergencias, boolean aptoParaFechar) {
    }

    private record Janela(UUID lojaId, LocalDate de, LocalDate ate, OffsetDateTime ini, OffsetDateTime fim) {
    }

    private record MeioValor(String meio, BigDecimal valor) {
    }

    private record TipoValor(String tipo, BigDecimal valor) {
    }

    private record BaixaMeio(String meio, String tipo, BigDecimal valor) {
    }

    private record CategoriaValor(String categoria, BigDecimal valor) {
    }

    private record Par(BigDecimal a, BigDecimal b) {
    }

    private record ItemVenda(UUID id, UUID produtoId, String sku, String descricao, BigDecimal quantidade,
                             BigDecimal total) {
    }

    private record ItemDevolvido(UUID id, UUID vendaItemId, UUID produtoId, String sku, String descricao,
                                 BigDecimal quantidade, BigDecimal valor, String destino) {
    }

    private record MovimentoPerda(UUID id, String tipo, BigDecimal quantidade, String motivo) {
    }

    private static final class Acumulado {
        final String sku;
        final String descricao;
        BigDecimal quantidade = BigDecimal.ZERO;
        BigDecimal receita = BigDecimal.ZERO;
        BigDecimal custo = BigDecimal.ZERO;

        Acumulado(String sku, String descricao) {
            this.sku = sku;
            this.descricao = descricao;
        }
    }

    private static final String VENDA_NO_PERIODO = " v.loja_id = :l and v.criado_em >= :ini and v.criado_em < :fim ";

    private final JdbcClient jdbc;
    private final FusoDaLoja fusos;

    public ApuracaoFinanceiraService(JdbcClient jdbc,
                                     FusoDaLoja fusos) {
        this.jdbc = jdbc;
        this.fusos = fusos;
    }

    /** O dia da loja: o período só fecha depois que o último dia terminou. */
    public LocalDate hoje(UUID lojaId) {
        return fusos.hoje(lojaId);
    }

    public static void validarPeriodo(LocalDate de, LocalDate ate) {
        if (de == null || ate == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PERIODO_INVALIDO", "Informe o início e o fim do período.");
        }
        if (de.isAfter(ate)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PERIODO_INVALIDO", "O início do período é depois do fim.");
        }
        if (ChronoUnit.DAYS.between(de, ate) + 1 > MAX_DIAS) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PERIODO_INVALIDO",
                    "O período pode ter no máximo " + MAX_DIAS + " dias.");
        }
    }

    @Transactional(readOnly = true)
    public Apuracao apurar(UUID lojaId, LocalDate de, LocalDate ate) {
        validarPeriodo(de, ate);
        ZoneId fuso = fusos.de(lojaId);
        Janela j = new Janela(lojaId, de, ate, de.atStartOfDay(fuso).toOffsetDateTime(),
                ate.plusDays(1).atStartOfDay(fuso).toOffsetDateTime());
        String criterio = jdbc.sql("select criterio_custo from financeiro_politica where loja_id = :l")
                .param("l", lojaId).query(String.class).optional().orElse(CustoHistorico.CUSTO_MEDIO);
        List<Conferencia> conferencias = new ArrayList<>();
        List<Pendencia> pendencias = new ArrayList<>();

        // ---------- vendas, meios e devoluções ----------
        BigDecimal vendas = um("select coalesce(sum(v.total), 0) from venda v where" + VENDA_NO_PERIODO, j);
        BigDecimal itens = um("""
                select coalesce(sum(i.total), 0) from venda_item i join venda v on v.id = i.venda_id and v.loja_id = i.loja_id
                where""" + VENDA_NO_PERIODO, j);
        BigDecimal troco = um("select coalesce(sum(v.troco), 0) from venda v where" + VENDA_NO_PERIODO, j);
        Map<String, BigDecimal> meios = mapa(lista(MeioValor.class, """
                select p.meio, coalesce(sum(p.valor), 0) as valor
                from venda_pagamento p join venda v on v.id = p.venda_id and v.loja_id = p.loja_id
                where""" + VENDA_NO_PERIODO + "group by p.meio", j));
        BigDecimal fiado = um("""
                select coalesce(sum(c.valor_bruto), 0) from conta_receber c
                join venda v on v.id = c.venda_id and v.loja_id = c.loja_id
                where c.origem = 'FIADO' and""" + VENDA_NO_PERIODO, j);
        BigDecimal dinheiroVendas = meios.getOrDefault("DINHEIRO", BigDecimal.ZERO).subtract(troco);
        BigDecimal cartaoPix = meios.getOrDefault("CARTAO_DEBITO", BigDecimal.ZERO)
                .add(meios.getOrDefault("CARTAO_CREDITO", BigDecimal.ZERO)).add(meios.getOrDefault("PIX", BigDecimal.ZERO));
        BigDecimal devolucoes = um("""
                select coalesce(sum(d.valor_total), 0) from venda_devolucao d
                where d.loja_id = :l and d.criado_em >= :ini and d.criado_em < :fim""", j);
        Map<String, BigDecimal> restituicoes = mapa(lista(MeioValor.class, """
                select r.meio, coalesce(sum(r.valor), 0) as valor
                from venda_devolucao_restituicao r join venda_devolucao d on d.id = r.devolucao_id and d.loja_id = r.loja_id
                where d.loja_id = :l and d.criado_em >= :ini and d.criado_em < :fim group by r.meio""", j));
        BigDecimal restituidoTotal = restituicoes.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        // Devolução de venda com fiado: a parte que baixou o saldo do título não é restituída ao cliente.
        BigDecimal abatidoFiado = um("""
                select coalesce(sum(a.valor), 0) from venda_devolucao_abatimento a
                join venda_devolucao d on d.id = a.devolucao_id and d.loja_id = a.loja_id
                where d.loja_id = :l and d.criado_em >= :ini and d.criado_em < :fim""", j);
        BigDecimal restituidoDinheiro = restituicoes.getOrDefault("DINHEIRO", BigDecimal.ZERO);

        // ---------- caixa e títulos ----------
        Map<String, BigDecimal> caixaMov = mapa(lista(MeioValor.class, """
                select tipo as meio, coalesce(sum(valor), 0) as valor from caixa_movimento
                where loja_id = :l and status = 'CONFIRMADO' and tipo in ('VENDA', 'DEVOLUCAO', 'RECEBIMENTO', 'ESTORNO_RECEB')
                  and criado_em >= :ini and criado_em < :fim group by tipo""", j));
        List<BaixaMeio> baixasReceber = lista(BaixaMeio.class, """
                select meio, tipo, coalesce(sum(valor), 0) as valor from conta_receber_baixa
                where loja_id = :l and data_efetiva between :de and :ate group by meio, tipo""", j);
        BigDecimal recebimentos = baixas(baixasReceber, null, "RECEBIMENTO");
        BigDecimal estornosRec = baixas(baixasReceber, null, "ESTORNO");
        BigDecimal recebimentoDinheiro = baixas(baixasReceber, "DINHEIRO", "RECEBIMENTO")
                .subtract(baixas(baixasReceber, "DINHEIRO", "ESTORNO"));
        Map<String, BigDecimal> baixasPagar = mapa(lista(MeioValor.class, """
                select tipo as meio, coalesce(sum(valor), 0) as valor from conta_pagar_baixa
                where loja_id = :l and data_efetiva between :de and :ate group by tipo""", j));
        BigDecimal pagamentos = baixasPagar.getOrDefault("PAGAMENTO", BigDecimal.ZERO);
        BigDecimal estornosPag = baixasPagar.getOrDefault("ESTORNO", BigDecimal.ZERO);
        BigDecimal titulosCartaoPix = um("""
                select coalesce(sum(c.valor_bruto), 0) from conta_receber c
                join venda v on v.id = c.venda_id and v.loja_id = c.loja_id
                where c.origem in ('CARTAO', 'PIX') and""" + VENDA_NO_PERIODO, j);
        // A taxa é reconhecida quando o título (com a agenda da adquirente) é registrado: um título criado depois do
        // fechamento não reescreve o período fechado, a taxa entra no período em que o título nasce.
        BigDecimal taxas = um("""
                select coalesce(sum(taxa_total), 0) from conta_receber
                where loja_id = :l and origem in ('CARTAO', 'PIX') and criado_em >= :ini and criado_em < :fim""", j);
        Par saldoReceber = jdbc.sql("""
                select coalesce(sum(p.valor_recebido), 0) as a, coalesce(sum(coalesce(b.liquido, 0)), 0) as b
                from conta_receber_parcela p
                left join (select parcela_id, sum(case when tipo = 'RECEBIMENTO' then valor else -valor end) as liquido
                           from conta_receber_baixa where loja_id = :l group by parcela_id) b on b.parcela_id = p.id
                where p.loja_id = :l and p.id in (select parcela_id from conta_receber_baixa
                                                   where loja_id = :l and data_efetiva between :de and :ate)
                """).param("l", lojaId).param("de", de).param("ate", ate).query(Par.class).single();
        Par saldoPagar = jdbc.sql("""
                select coalesce(sum(p.valor_pago), 0) as a, coalesce(sum(coalesce(b.liquido, 0)), 0) as b
                from conta_pagar_parcela p
                left join (select parcela_id, sum(case when tipo = 'PAGAMENTO' then valor else -valor end) as liquido
                           from conta_pagar_baixa where loja_id = :l group by parcela_id) b on b.parcela_id = p.id
                where p.loja_id = :l and p.id in (select parcela_id from conta_pagar_baixa
                                                   where loja_id = :l and data_efetiva between :de and :ate)
                """).param("l", lojaId).param("de", de).param("ate", ate).query(Par.class).single();
        BigDecimal comprasRecebidas = m(um("""
                select coalesce(sum(i.quantidade * i.custo_unitario), 0) from recebimento_item i
                join recebimento r on r.id = i.recebimento_id and r.loja_id = i.loja_id
                where r.loja_id = :l and r.confirmado_em >= :ini and r.confirmado_em < :fim
                  and r.id not in (select recebimento_id from documento_compra where loja_id = :l and recebimento_id is not null)""", j));
        BigDecimal obrigacoesCompra = um("""
                select coalesce(sum(valor_total), 0) from conta_pagar
                where loja_id = :l and origem = 'COMPRA' and criado_em >= :ini and criado_em < :fim
                  and id not in (select conta_pagar_id from documento_compra where loja_id = :l and conta_pagar_id is not null)""", j);
        // Documento de compra: a entrega é conferida e justificada no próprio documento (frete, entrega menor, devolução),
        // então o que se confere aqui é o total do documento contra a obrigação gerada por ele (#125).
        BigDecimal documentosConferidos = um("""
                select coalesce(sum(valor_total), 0) from documento_compra
                where loja_id = :l and status = 'CONFERIDO' and conferido_em >= :ini and conferido_em < :fim""", j);
        BigDecimal obrigacoesDeDocumentos = um("""
                select coalesce(sum(c.valor_total), 0) from documento_compra d
                join conta_pagar c on c.id = d.conta_pagar_id and c.loja_id = d.loja_id
                where d.loja_id = :l and d.status = 'CONFERIDO' and d.conferido_em >= :ini and d.conferido_em < :fim""", j);

        conferir(conferencias, "VENDA_MEIOS", "Total das vendas contra a soma dos meios de pagamento (dinheiro líquido do troco, cartão, Pix e fiado)",
                vendas, dinheiroVendas.add(cartaoPix).add(fiado));
        conferir(conferencias, "VENDA_ITENS", "Total das vendas contra a soma dos itens vendidos", vendas, itens);
        conferir(conferencias, "CAIXA_VENDAS_DINHEIRO", "Dinheiro líquido das vendas contra as vendas lançadas no numerário dos turnos",
                dinheiroVendas, caixaMov.getOrDefault("VENDA", BigDecimal.ZERO));
        conferir(conferencias, "CAIXA_DEVOLUCOES_DINHEIRO", "Devoluções restituídas em dinheiro contra as saídas do numerário",
                restituidoDinheiro, caixaMov.getOrDefault("DEVOLUCAO", BigDecimal.ZERO));
        conferir(conferencias, "CAIXA_RECEBIMENTOS_DINHEIRO", "Recebimentos de títulos em dinheiro contra as entradas do numerário",
                recebimentoDinheiro, caixaMov.getOrDefault("RECEBIMENTO", BigDecimal.ZERO)
                        .subtract(caixaMov.getOrDefault("ESTORNO_RECEB", BigDecimal.ZERO)));
        conferir(conferencias, "DEVOLUCOES_RESTITUIDAS", "Devoluções e cancelamentos contra o valor restituído por meio de pagamento "
                + "mais o abatido do saldo de fiado", devolucoes, restituidoTotal.add(abatidoFiado));
        conferir(conferencias, "TITULOS_CARTAO_PIX", "Vendas em cartão e Pix contra os títulos a receber gerados",
                cartaoPix, titulosCartaoPix);
        conferir(conferencias, "SALDO_TITULOS_RECEBER", "Recebido nas parcelas contra as baixas dos títulos a receber",
                saldoReceber.a(), saldoReceber.b());
        conferir(conferencias, "SALDO_TITULOS_PAGAR", "Pago nas parcelas contra as baixas das contas a pagar",
                saldoPagar.a(), saldoPagar.b());
        conferir(conferencias, "COMPRAS_OBRIGACOES", "Compras recebidas por pedido contra as obrigações a pagar geradas dos pedidos",
                comprasRecebidas, obrigacoesCompra);
        conferir(conferencias, "DOCUMENTOS_OBRIGACOES", "Documentos de compra conferidos contra as obrigações a pagar geradas por eles "
                + "(diferença: documento conferido sem obrigação gerada)", documentosConferidos, obrigacoesDeDocumentos);

        // ---------- custo histórico, margem e perdas ----------
        ResultadoCusto rc = custos(j, criterio);
        BigDecimal custo = rc.custo();
        List<Valor> perdas = rc.perdas();
        List<Produto> produtos = rc.produtos();
        boolean custoCompleto = rc.semCusto() == 0;
        conferir(conferencias, "ITENS_SEM_CUSTO", "Linhas de venda, devolução, perda ou ajuste sem custo conhecido "
                + "(saldo sem recebimento anterior); a margem fica incompleta", BigDecimal.ZERO, BigDecimal.valueOf(rc.semCusto()));

        // ---------- despesas classificadas e ajustes ----------
        Map<String, String> classes = new TreeMap<>();
        jdbc.sql("select categoria, classe from financeiro_despesa_classe where loja_id = :l").param("l", lojaId)
                .query((rs, i) -> Map.entry(rs.getString("categoria"), rs.getString("classe"))).list()
                .forEach(e -> classes.put(e.getKey(), e.getValue()));
        List<CategoriaValor> despesasPorCategoria = jdbc.sql("""
                select coalesce(lower(trim(categoria)), '') as categoria, coalesce(sum(valor_total), 0) as valor
                from conta_pagar
                where loja_id = :l and origem = 'DESPESA'
                  and id not in (select conta_pagar_id from documento_compra where loja_id = :l and conta_pagar_id is not null)
                  and coalesce(competencia, (criado_em at time zone :fuso)::date) between :de and :ate
                group by 1 order by 1
                """).param("l", lojaId).param("de", de).param("ate", ate).param("fuso", fusos.de(lojaId).getId())
                .query(CategoriaValor.class).list();
        Map<String, BigDecimal> despesaPorClasse = new LinkedHashMap<>();
        List<String> semClasse = new ArrayList<>();
        for (CategoriaValor c : despesasPorCategoria) {
            String classe = classes.get(c.categoria());
            if (classe == null) {
                semClasse.add(c.categoria().isEmpty() ? "(sem categoria)" : c.categoria());
            } else {
                despesaPorClasse.merge(classe, c.valor(), BigDecimal::add);
            }
        }
        if (!semClasse.isEmpty()) {
            pendencias.add(new Pendencia("DESPESAS_NAO_CLASSIFICADAS",
                    "Classifique as categorias de despesa antes de fechar: " + String.join(", ", semClasse) + "."));
        }
        List<AjusteLancado> ajustes = jdbc.sql("""
                select id, fechamento_id, classe, valor, descricao, data_lancamento from fechamento_financeiro_ajuste
                where loja_id = :l and data_lancamento between :de and :ate order by criado_em, id
                """).param("l", lojaId).param("de", de).param("ate", ate).query(AjusteLancado.class).list();
        BigDecimal ajusteReceita = BigDecimal.ZERO;
        BigDecimal ajusteCusto = BigDecimal.ZERO;
        BigDecimal ajusteTaxa = BigDecimal.ZERO;
        BigDecimal ajustePerda = BigDecimal.ZERO;
        for (AjusteLancado a : ajustes) {
            switch (a.classe()) {
                case "RECEITA" -> ajusteReceita = ajusteReceita.add(a.valor());
                case "CUSTO_MERCADORIA" -> ajusteCusto = ajusteCusto.add(a.valor());
                case "TAXA" -> ajusteTaxa = ajusteTaxa.add(a.valor());
                case "PERDA" -> ajustePerda = ajustePerda.add(a.valor());
                default -> despesaPorClasse.merge(a.classe().substring("DESPESA_".length()), a.valor(), BigDecimal::add);
            }
        }

        // ---------- turnos em aberto e período em curso ----------
        int turnosAbertos = jdbc.sql("select count(*) from turno_caixa where loja_id = :l and status = 'ABERTO' and aberto_em < :fim")
                .param("l", lojaId).param("fim", j.fim()).query(Integer.class).single();
        if (turnosAbertos > 0) {
            pendencias.add(new Pendencia("TURNO_ABERTO_NO_PERIODO",
                    "Há " + turnosAbertos + " turno(s) de caixa ainda aberto(s) no período: feche-os para conciliar o numerário."));
        }
        if (!ate.isBefore(hoje(j.lojaId()))) {
            pendencias.add(new Pendencia("PERIODO_NAO_ENCERRADO",
                    "O período inclui hoje ou dias futuros: só se fecha depois do último dia."));
        }

        // ---------- montagem ----------
        BigDecimal taxasTotal = m(taxas.add(ajusteTaxa));
        BigDecimal receitaLiquida = m(vendas.subtract(devolucoes).add(ajusteReceita));
        List<Valor> despesas = new ArrayList<>();
        despesaPorClasse.forEach((classe, valor) -> despesas.add(new Valor(classe, "Despesa " + classe.toLowerCase(), m(valor))));
        BigDecimal totalDespesas = despesas.stream().map(Valor::valor).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal custoTotal = m(custo.add(ajusteCusto));
        if (ajustePerda.signum() != 0) {
            perdas = new ArrayList<>(perdas);
            perdas.add(new Valor("AJUSTE_POSTERIOR", "Ajuste auditado de perdas", m(ajustePerda)));
        }
        BigDecimal perdasTotal = perdas.stream().map(Valor::valor).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal lucro = receitaLiquida.subtract(custoTotal);
        BigDecimal contribuicao = lucro.subtract(taxasTotal).subtract(perdasTotal);
        BigDecimal resultado = contribuicao.subtract(totalDespesas);
        Competencia competencia = new Competencia(m(vendas), m(devolucoes), m(ajusteReceita), receitaLiquida, custoTotal,
                lucro, percentual(lucro, receitaLiquida), taxasTotal, perdas, perdasTotal, contribuicao,
                percentual(contribuicao, receitaLiquida), despesas, m(totalDespesas), resultado);
        BigDecimal entradas = m(dinheiroVendas.subtract(restituidoDinheiro).add(recebimentos).subtract(estornosRec));
        BigDecimal saidas = m(pagamentos.subtract(estornosPag));
        Caixa caixa = new Caixa(m(dinheiroVendas), m(restituidoDinheiro), m(recebimentos), m(estornosRec), m(pagamentos),
                m(estornosPag), entradas, saidas, entradas.subtract(saidas));
        boolean semDivergencias = conferencias.stream().allMatch(c -> c.diferenca().signum() == 0);
        return new Apuracao(de, ate, criterio, custoCompleto, competencia, caixa, conferencias, pendencias, produtos,
                ajustes, semDivergencias, pendencias.isEmpty());
    }

    // ---------- custo da mercadoria vendida ----------

    private record ResultadoCusto(BigDecimal custo, List<Valor> perdas, List<Produto> produtos, int semCusto) {
    }

    /**
     * Custo da mercadoria vendida do período pelo custo histórico: cada linha vendida leva o custo unitário vigente no
     * instante da venda; a devolução reverte pelo custo da venda original (e o descarte vira perda); perdas e ajustes
     * saem pelo custo vigente do movimento.
     */
    private ResultadoCusto custos(Janela j, String criterio) {
        List<CustoHistorico.Movimento> movimentos = jdbc.sql("""
                select m.id, m.produto_id, m.tipo, m.quantidade, m.origem_tipo, m.origem_id,
                       ri.custo_unitario as custo_entrada, di.venda_item_id as venda_item_origem
                from estoque_movimento m
                left join recebimento_item ri on m.origem_tipo = 'RECEBIMENTO_ITEM' and ri.id = m.origem_id and ri.loja_id = m.loja_id
                left join venda_devolucao_item di on m.origem_tipo = 'DEVOLUCAO_ITEM' and di.id = m.origem_id and di.loja_id = m.loja_id
                where m.loja_id = :l and m.criado_em < :fim
                  and m.produto_id in (
                      select produto_id from estoque_movimento
                      where loja_id = :l and tipo in ('VENDA', 'PERDA', 'AJUSTE', 'DEVOLUCAO_CLIENTE')
                        and criado_em >= :ini and criado_em < :fim
                      union
                      select di2.produto_id from venda_devolucao_item di2
                      join venda_devolucao d2 on d2.id = di2.devolucao_id and d2.loja_id = di2.loja_id
                      where d2.loja_id = :l and d2.criado_em >= :ini and d2.criado_em < :fim)
                order by m.produto_id, m.criado_em, m.id
                """).param("l", j.lojaId()).param("ini", j.ini()).param("fim", j.fim())
                .query(CustoHistorico.Movimento.class).list();
        CustoHistorico.Resultado custos = CustoHistorico.calcular(criterio, movimentos);
        int semCusto = 0;
        BigDecimal cmv = BigDecimal.ZERO;
        Map<UUID, Acumulado> porProduto = new LinkedHashMap<>();

        List<ItemVenda> vendidos = jdbc.sql("""
                select i.id, i.produto_id, p.sku, p.descricao, i.quantidade, i.total
                from venda_item i join venda v on v.id = i.venda_id and v.loja_id = i.loja_id
                join produto p on p.id = i.produto_id and p.loja_id = i.loja_id
                where""" + VENDA_NO_PERIODO + "order by v.criado_em, i.id")
                .param("l", j.lojaId()).param("ini", j.ini()).param("fim", j.fim()).query(ItemVenda.class).list();
        for (ItemVenda i : vendidos) {
            BigDecimal linha = valorLinha(i.quantidade(), custos.porItemVenda().get(i.id()));
            Acumulado a = porProduto.computeIfAbsent(i.produtoId(), k -> new Acumulado(i.sku(), i.descricao()));
            a.quantidade = a.quantidade.add(i.quantidade());
            a.receita = a.receita.add(i.total());
            if (linha == null) {
                semCusto++;
            } else {
                cmv = cmv.add(linha);
                a.custo = a.custo.add(linha);
            }
        }

        Map<String, BigDecimal> perdas = new TreeMap<>();
        List<ItemDevolvido> devolvidos = jdbc.sql("""
                select di.id, di.venda_item_id, di.produto_id, p.sku, p.descricao, di.quantidade, di.valor, di.destino
                from venda_devolucao_item di join venda_devolucao d on d.id = di.devolucao_id and d.loja_id = di.loja_id
                join produto p on p.id = di.produto_id and p.loja_id = di.loja_id
                where d.loja_id = :l and d.criado_em >= :ini and d.criado_em < :fim order by d.criado_em, di.id
                """).param("l", j.lojaId()).param("ini", j.ini()).param("fim", j.fim()).query(ItemDevolvido.class).list();
        for (ItemDevolvido d : devolvidos) {
            BigDecimal linha = valorLinha(d.quantidade(), custos.porItemVenda().get(d.vendaItemId()));
            Acumulado a = porProduto.computeIfAbsent(d.produtoId(), k -> new Acumulado(d.sku(), d.descricao()));
            a.quantidade = a.quantidade.subtract(d.quantidade());
            a.receita = a.receita.subtract(d.valor());
            if (linha == null) {
                semCusto++;
                continue;
            }
            cmv = cmv.subtract(linha);
            a.custo = a.custo.subtract(linha);
            if ("DESCARTE".equals(d.destino())) {
                // A mercadoria devolvida e descartada não volta ao estoque: o custo deixa o CMV e vira perda.
                perdas.merge("DEVOLUCAO_DESCARTE", linha, BigDecimal::add);
            }
        }

        List<MovimentoPerda> movimentosPerda = jdbc.sql("""
                select m.id, m.tipo, m.quantidade, ep.motivo
                from estoque_movimento m left join estoque_perda ep on ep.movimento_id = m.id
                where m.loja_id = :l and m.tipo in ('PERDA', 'AJUSTE') and m.criado_em >= :ini and m.criado_em < :fim
                order by m.criado_em, m.id
                """).param("l", j.lojaId()).param("ini", j.ini()).param("fim", j.fim()).query(MovimentoPerda.class).list();
        for (MovimentoPerda p : movimentosPerda) {
            BigDecimal linha = valorLinha(p.quantidade().negate(), custos.porMovimento().get(p.id()));
            if (linha == null) {
                semCusto++;
                continue;
            }
            String chave = p.motivo() != null ? "PERDA_" + p.motivo() : "PERDA".equals(p.tipo()) ? "PERDA_APROVADA" : "AJUSTE_INVENTARIO";
            perdas.merge(chave, linha, BigDecimal::add);
        }

        List<Valor> valoresPerda = new ArrayList<>();
        perdas.forEach((chave, valor) -> valoresPerda.add(new Valor(chave, descricaoPerda(chave), m(valor))));
        List<Produto> produtos = porProduto.entrySet().stream().map(e -> {
            Acumulado a = e.getValue();
            BigDecimal lucro = m(a.receita).subtract(m(a.custo));
            return new Produto(e.getKey(), a.sku, a.descricao, a.quantidade, m(a.receita), m(a.custo), lucro,
                    percentual(lucro, m(a.receita)));
        }).sorted(Comparator.comparing(Produto::receita).reversed().thenComparing(Produto::sku)).toList();
        return new ResultadoCusto(m(cmv), valoresPerda, produtos, semCusto);
    }

    private static String descricaoPerda(String chave) {
        return switch (chave) {
            case "DEVOLUCAO_DESCARTE" -> "Devolução descartada (avaria ou validade)";
            case "PERDA_APROVADA" -> "Perda aprovada em ajuste de estoque";
            case "AJUSTE_INVENTARIO" -> "Ajuste de inventário (contagem), líquido";
            default -> "Perda registrada (" + chave.substring("PERDA_".length()).toLowerCase() + ")";
        };
    }

    // ---------- auxiliares ----------

    private BigDecimal um(String sql, Janela j) {
        return m(jdbc.sql(sql).param("l", j.lojaId()).param("ini", j.ini()).param("fim", j.fim()).param("de", j.de())
                .param("ate", j.ate()).query(BigDecimal.class).single());
    }

    private <T> List<T> lista(Class<T> tipo, String sql, Janela j) {
        return jdbc.sql(sql).param("l", j.lojaId()).param("ini", j.ini()).param("fim", j.fim()).param("de", j.de())
                .param("ate", j.ate()).query(tipo).list();
    }

    private static Map<String, BigDecimal> mapa(List<MeioValor> linhas) {
        Map<String, BigDecimal> mapa = new LinkedHashMap<>();
        linhas.forEach(l -> mapa.merge(l.meio(), l.valor(), BigDecimal::add));
        return mapa;
    }

    private static BigDecimal baixas(List<BaixaMeio> linhas, String meio, String tipo) {
        return linhas.stream().filter(l -> l.tipo().equals(tipo) && (meio == null || l.meio().equals(meio)))
                .map(BaixaMeio::valor).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static void conferir(List<Conferencia> lista, String codigo, String descricao, BigDecimal esperado,
                                 BigDecimal apurado) {
        lista.add(new Conferencia(codigo, descricao, m(esperado), m(apurado), m(esperado.subtract(apurado))));
    }

    /** Quantidade x custo unitário, arredondado a centavos (meio para cima); sem custo conhecido, nulo. */
    private static BigDecimal valorLinha(BigDecimal quantidade, BigDecimal custoUnitario) {
        return custoUnitario == null ? null : quantidade.multiply(custoUnitario).setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal percentual(BigDecimal parte, BigDecimal base) {
        if (parte == null || base == null || base.signum() <= 0) {
            return null;
        }
        return parte.multiply(BigDecimal.valueOf(100)).divide(base, 2, RoundingMode.HALF_UP);
    }

    static BigDecimal m(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP);
    }
}
