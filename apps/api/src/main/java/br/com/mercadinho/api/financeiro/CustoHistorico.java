package br.com.mercadinho.api.financeiro;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Custo histórico da mercadoria (FIN-04): reconstrói, pelo razão de movimentos do estoque em ordem de tempo, o custo
 * unitário vigente no instante de cada saída. O custo de uma venda, perda ou ajuste nunca muda depois: uma compra
 * posterior não altera a margem de uma venda anterior.
 *
 * <p>Critérios (a loja escolhe; ver {@code financeiro_politica}):
 * <ul>
 *   <li>{@code CUSTO_MEDIO}: média móvel ponderada. A entrada recalcula a média sobre o saldo existente; a saída sai
 *   pela média vigente e não a altera.</li>
 *   <li>{@code ULTIMA_COMPRA}: custo da entrada de recebimento mais recente até o instante da saída.</li>
 * </ul>
 *
 * <p>Só o recebimento traz custo. A devolução de venda volta ao estoque pelo custo da venda original. Saldo sem custo
 * conhecido (carga inicial anterior a qualquer recebimento) não ganha custo inventado: a saída fica sem custo e é
 * apontada nas conferências do fechamento. Se o saldo era nulo ou negativo, a entrada reinicia a média.
 */
final class CustoHistorico {

    static final String CUSTO_MEDIO = "CUSTO_MEDIO";
    static final String ULTIMA_COMPRA = "ULTIMA_COMPRA";
    private static final int ESCALA = 6;

    /**
     * Movimento do razão, já em ordem de tempo dentro do produto. {@code custoEntrada} só vale para
     * ENTRADA_RECEBIMENTO; {@code vendaItemOrigem} só para DEVOLUCAO_CLIENTE (o item da venda devolvido).
     */
    record Movimento(UUID id, UUID produtoId, String tipo, BigDecimal quantidade, String origemTipo, UUID origemId,
                     BigDecimal custoEntrada, UUID vendaItemOrigem) {
    }

    /**
     * Custo unitário por movimento e por item de venda. Movimento ou item ausente do mapa não tem custo conhecido.
     */
    record Resultado(Map<UUID, BigDecimal> porMovimento, Map<UUID, BigDecimal> porItemVenda) {
    }

    private static final class Estado {
        BigDecimal saldo = BigDecimal.ZERO;
        BigDecimal media;
        BigDecimal ultima;
    }

    private CustoHistorico() {
    }

    /** {@code movimentos} deve vir agrupado por produto e, dentro dele, em ordem de tempo. */
    static Resultado calcular(String criterio, List<Movimento> movimentos) {
        Map<UUID, BigDecimal> porMovimento = new HashMap<>();
        Map<UUID, BigDecimal> porItemVenda = new HashMap<>();
        Map<UUID, Estado> estados = new HashMap<>();
        for (Movimento m : movimentos) {
            Estado e = estados.computeIfAbsent(m.produtoId(), k -> new Estado());
            switch (m.tipo()) {
                case "ENTRADA_RECEBIMENTO" -> {
                    if (m.custoEntrada() != null) {
                        entrar(e, m.quantidade(), m.custoEntrada());
                        e.ultima = m.custoEntrada();
                        porMovimento.put(m.id(), m.custoEntrada());
                    } else {
                        e.saldo = e.saldo.add(m.quantidade());
                    }
                }
                case "DEVOLUCAO_CLIENTE" -> {
                    BigDecimal original = m.vendaItemOrigem() == null ? null : porItemVenda.get(m.vendaItemOrigem());
                    BigDecimal custo = original != null ? original : unitario(criterio, e);
                    if (custo != null) {
                        entrar(e, m.quantidade(), custo);
                        porMovimento.put(m.id(), custo);
                    } else {
                        e.saldo = e.saldo.add(m.quantidade());
                    }
                }
                default -> {
                    // VENDA, PERDA, AJUSTE, CARGA_INICIAL: saem (ou entram, no ajuste positivo) pelo custo vigente.
                    BigDecimal custo = unitario(criterio, e);
                    if (custo != null) {
                        porMovimento.put(m.id(), custo);
                        if ("VENDA".equals(m.tipo()) && "VENDA_ITEM".equals(m.origemTipo()) && m.origemId() != null) {
                            porItemVenda.put(m.origemId(), custo);
                        }
                    }
                    e.saldo = e.saldo.add(m.quantidade());
                }
            }
        }
        return new Resultado(porMovimento, porItemVenda);
    }

    private static BigDecimal unitario(String criterio, Estado e) {
        return ULTIMA_COMPRA.equals(criterio) ? e.ultima : e.media;
    }

    /** Entrada de {@code quantidade} a {@code custo}: recalcula a média ponderada sobre o saldo existente. */
    private static void entrar(Estado e, BigDecimal quantidade, BigDecimal custo) {
        if (e.media == null || e.saldo.signum() <= 0) {
            e.media = custo;
        } else {
            BigDecimal novoSaldo = e.saldo.add(quantidade);
            e.media = e.saldo.multiply(e.media).add(quantidade.multiply(custo))
                    .divide(novoSaldo, ESCALA, RoundingMode.HALF_UP);
        }
        e.saldo = e.saldo.add(quantidade);
    }
}
