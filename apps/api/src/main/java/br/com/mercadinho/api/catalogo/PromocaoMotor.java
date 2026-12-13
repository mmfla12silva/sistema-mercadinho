package br.com.mercadinho.api.catalogo;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Regra de preço das promoções (CAT-03), sem acesso a banco, para a venda e os testes usarem o mesmo cálculo.
 *
 * <p><b>Vigência:</b> a regra vale em {@code inicio <= instante < fim}; se foi encerrada antes, só para instantes
 * anteriores ao encerramento. <b>Quantidade:</b> a linha precisa ter ao menos {@code quantidadeMinima}.
 *
 * <p><b>Concorrência entre regras:</b> as candidatas de uma linha são ordenadas por prioridade (menor número vence),
 * depois pelo maior desconto individual sobre o valor bruto, depois pela mais antiga e, por fim, pelo id. A primeira
 * sempre entra. As seguintes só entram se ela e todas as já aplicadas forem acumuláveis e a candidata também; a
 * regra acumulável incide sobre o valor já reduzido pelas anteriores. Regra sem efeito (preço fixo que não baixa o
 * valor) não conta como aplicada.
 *
 * <p><b>Arredondamento:</b> 2 casas, meio para cima, a mesma regra da venda e da devolução.
 */
public final class PromocaoMotor {

    public enum Tipo { PERCENTUAL, PRECO_FIXO }

    public record Regra(UUID id, String nome, Tipo tipo, BigDecimal valor, BigDecimal quantidadeMinima, int prioridade,
                        boolean acumulavel, OffsetDateTime inicio, OffsetDateTime fim, OffsetDateTime encerradaEm,
                        OffsetDateTime criadaEm) {
    }

    /** Regra que entrou na linha, na ordem de aplicação (1, 2, ...), com o desconto que ela deu. */
    public record Aplicada(Regra regra, int ordem, BigDecimal desconto) {
    }

    public record Resultado(BigDecimal bruto, BigDecimal desconto, List<Aplicada> aplicadas) {
        public BigDecimal total() {
            return bruto.subtract(desconto);
        }
    }

    private PromocaoMotor() {
    }

    public static boolean vigente(Regra r, OffsetDateTime instante) {
        return !instante.isBefore(r.inicio()) && instante.isBefore(r.fim())
                && (r.encerradaEm() == null || instante.isBefore(r.encerradaEm()));
    }

    /** Valor da linha sem promoção: quantidade × preço de tabela, 2 casas. */
    public static BigDecimal bruto(BigDecimal precoUnitario, BigDecimal quantidade) {
        return quantidade.multiply(precoUnitario).setScale(2, RoundingMode.HALF_UP);
    }

    public static Resultado avaliar(BigDecimal precoUnitario, BigDecimal quantidade, List<Regra> regras,
                                    OffsetDateTime instante) {
        BigDecimal bruto = bruto(precoUnitario, quantidade);
        List<Regra> candidatas = new ArrayList<>();
        for (Regra r : regras) {
            if (vigente(r, instante) && quantidade.compareTo(r.quantidadeMinima()) >= 0
                    && descontoSobre(r, bruto, quantidade).signum() > 0) {
                candidatas.add(r);
            }
        }
        candidatas.sort(Comparator.comparingInt(Regra::prioridade)
                .thenComparing((Regra r) -> descontoSobre(r, bruto, quantidade), Comparator.reverseOrder())
                .thenComparing(Regra::criadaEm).thenComparing(r -> r.id().toString()));

        BigDecimal corrente = bruto;
        boolean todasAcumulaveis = true;
        List<Aplicada> aplicadas = new ArrayList<>();
        for (Regra r : candidatas) {
            if (!aplicadas.isEmpty() && !(todasAcumulaveis && r.acumulavel())) {
                continue;
            }
            BigDecimal d = descontoSobre(r, corrente, quantidade);
            if (d.signum() <= 0) {
                continue;
            }
            corrente = corrente.subtract(d);
            todasAcumulaveis = todasAcumulaveis && r.acumulavel();
            aplicadas.add(new Aplicada(r, aplicadas.size() + 1, d));
        }
        return new Resultado(bruto, bruto.subtract(corrente), List.copyOf(aplicadas));
    }

    /** Desconto que a regra daria sobre o valor informado (nunca passa dele). */
    static BigDecimal descontoSobre(Regra r, BigDecimal valorLinha, BigDecimal quantidade) {
        BigDecimal d;
        if (r.tipo() == Tipo.PERCENTUAL) {
            d = valorLinha.multiply(r.valor()).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        } else {
            BigDecimal promocional = quantidade.multiply(r.valor()).setScale(2, RoundingMode.HALF_UP);
            d = valorLinha.subtract(promocional);
        }
        return d.signum() <= 0 ? BigDecimal.ZERO : d.min(valorLinha).setScale(2, RoundingMode.HALF_UP);
    }
}
