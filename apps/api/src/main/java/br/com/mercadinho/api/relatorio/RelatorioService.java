package br.com.mercadinho.api.relatorio;

import br.com.mercadinho.api.configuracao.FusoDaLoja;
import br.com.mercadinho.api.comum.NegocioException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Relatórios de operação (REL-01): vendas por período e meio de pagamento, posição de estoque e fechamentos de
 * turno. Todos leem direto os registros imutáveis do banco (vendas, devoluções, restituições, saldos e
 * fechamentos), sempre filtrados pela loja da sessão, de modo que o total do relatório é a soma dos lançamentos.
 *
 * <p><b>Período:</b> datas inclusivas no fuso da loja ({@link br.com.mercadinho.api.configuracao.FusoDaLoja}); internamente o intervalo é
 * {@code [de 00:00, ate+1 00:00)}. Venda entra pelo momento em que foi concluída; devolução e cancelamento entram
 * pelo momento do evento, não pelo da venda original; fechamento entra pelo momento em que o turno foi fechado.
 */
@Service
@Transactional(readOnly = true)
public class RelatorioService {

    /** Limite para evitar consultas gigantes por engano; períodos maiores devem ser quebrados. */
    static final int MAXIMO_DIAS = 366;

    public enum Meio { DINHEIRO, CARTAO_DEBITO, CARTAO_CREDITO, PIX }

    public record Periodo(LocalDate de, LocalDate ate, String fuso) {
    }

    public record TotaisVendas(long quantidadeVendas, BigDecimal bruto, BigDecimal descontos, BigDecimal vendido,
                               long quantidadeDevolucoes, BigDecimal devolvido, BigDecimal liquido) {
    }

    /** `recebido` do dinheiro já desconta o troco; `restituido` é o que voltou ao cliente nesse meio. */
    public record LinhaMeio(Meio meio, BigDecimal recebido, BigDecimal restituido, BigDecimal liquido) {
    }

    public record LinhaDia(LocalDate dia, long quantidadeVendas, BigDecimal vendido, BigDecimal devolvido,
                           BigDecimal liquido) {
    }

    /**
     * `diferencaMeios` = vendido - soma dos meios recebidos; `diferencaRestituicoes` = devolvido - soma dos meios
     * restituídos - o abatido do saldo de fiado. Ambas devem ser zero: é a conferência de que o relatório fecha por dentro.
     */
    public record Conferencia(BigDecimal diferencaMeios, BigDecimal diferencaRestituicoes) {
    }

    public record RelatorioVendas(Periodo periodo, TotaisVendas totais, List<LinhaMeio> porMeio, List<LinhaDia> porDia,
                                  Conferencia conferencia) {
    }

    public record LinhaEstoque(UUID produtoId, String sku, String descricao, String unidade, boolean ativo,
                               BigDecimal saldo, BigDecimal precoAtual, BigDecimal valorVenda) {
    }

    public record TotaisEstoque(long produtos, long comSaldoNegativo, long semSaldo, BigDecimal valorVenda) {
    }

    /** Posição atual (agora), não histórica: o saldo é a soma dos movimentos do razão até este instante. */
    public record RelatorioEstoque(OffsetDateTime posicaoEm, TotaisEstoque totais, List<LinhaEstoque> itens) {
    }

    public record LinhaFechamento(UUID fechamentoId, UUID turnoId, String terminal, UUID operadorId, String operador,
                                  OffsetDateTime abertoEm, OffsetDateTime fechadoEm, BigDecimal fundoInicial,
                                  BigDecimal vendasDinheiro, BigDecimal suprimentos, BigDecimal sangrias,
                                  BigDecimal devolucoes, BigDecimal recebimentos, BigDecimal esperado,
                                  BigDecimal contado, BigDecimal diferenca, String justificativa, BigDecimal cartaoDebito, BigDecimal cartaoCredito,
                                  BigDecimal pix) {
    }

    public record TotaisFechamentos(long quantidade, BigDecimal esperado, BigDecimal contado, BigDecimal diferenca,
                                    BigDecimal vendasDinheiro, BigDecimal cartaoDebito, BigDecimal cartaoCredito,
                                    BigDecimal pix, long comDiferenca) {
    }

    /** `turnosAbertos`: turnos iniciados até o fim do período e ainda não fechados (ficam fora dos totais). */
    public record RelatorioFechamentos(Periodo periodo, TotaisFechamentos totais, long turnosAbertos,
                                       List<LinhaFechamento> fechamentos) {
    }

    private final JdbcClient jdbc;
    private final FusoDaLoja fusos;

    public RelatorioService(JdbcClient jdbc, FusoDaLoja fusos) {
        this.jdbc = jdbc;
        this.fusos = fusos;
    }

    // ---------- período ----------

    record Intervalo(Periodo periodo, OffsetDateTime inicio, OffsetDateTime fim) {
    }

    Intervalo intervalo(UUID lojaId, LocalDate de, LocalDate ate) {
        if (de == null || ate == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PERIODO_OBRIGATORIO", "Informe as datas inicial e final do período.");
        }
        if (ate.isBefore(de)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PERIODO_INVALIDO", "A data final não pode ser anterior à inicial.");
        }
        if (ChronoUnit.DAYS.between(de, ate) + 1 > MAXIMO_DIAS) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PERIODO_MUITO_LONGO",
                    "O período máximo é de " + MAXIMO_DIAS + " dias. Divida a consulta.");
        }
        ZoneId fuso = fusos.de(lojaId);
        return new Intervalo(new Periodo(de, ate, fuso.getId()),
                de.atStartOfDay(fuso).toOffsetDateTime(), ate.plusDays(1).atStartOfDay(fuso).toOffsetDateTime());
    }

    private static BigDecimal zero(BigDecimal v) {
        return v == null ? BigDecimal.ZERO.setScale(2) : v;
    }

    // ---------- vendas ----------

    public RelatorioVendas vendas(UUID lojaId, LocalDate de, LocalDate ate) {
        Intervalo iv = intervalo(lojaId, de, ate);

        record Soma(long quantidade, BigDecimal subtotal, BigDecimal desconto, BigDecimal total) {
        }
        Soma v = jdbc.sql("""
                select count(*) as quantidade, coalesce(sum(subtotal), 0) as subtotal,
                       coalesce(sum(desconto_total), 0) as desconto, coalesce(sum(total), 0) as total
                from venda where loja_id = :l and criado_em >= :ini and criado_em < :fim
                """).param("l", lojaId).param("ini", iv.inicio()).param("fim", iv.fim()).query(Soma.class).single();

        record Dev(long quantidade, BigDecimal valor) {
        }
        Dev d = jdbc.sql("""
                select count(*) as quantidade, coalesce(sum(valor_total), 0) as valor
                from venda_devolucao where loja_id = :l and criado_em >= :ini and criado_em < :fim
                """).param("l", lojaId).param("ini", iv.inicio()).param("fim", iv.fim()).query(Dev.class).single();

        // Recebido por meio: dinheiro é o entregue menos o troco da venda (o troco nunca é receita).
        record PorMeio(String meio, BigDecimal valor) {
        }
        Map<Meio, BigDecimal> recebido = new EnumMap<>(Meio.class);
        Map<Meio, BigDecimal> restituido = new EnumMap<>(Meio.class);
        for (Meio m : Meio.values()) {
            recebido.put(m, BigDecimal.ZERO.setScale(2));
            restituido.put(m, BigDecimal.ZERO.setScale(2));
        }
        jdbc.sql("""
                select p.meio as meio, sum(p.valor) as valor
                from venda_pagamento p join venda v on v.id = p.venda_id and v.loja_id = p.loja_id
                where p.loja_id = :l and v.criado_em >= :ini and v.criado_em < :fim
                group by p.meio
                """).param("l", lojaId).param("ini", iv.inicio()).param("fim", iv.fim()).query(PorMeio.class).list()
                .forEach(r -> recebido.put(Meio.valueOf(r.meio()), r.valor()));
        BigDecimal troco = jdbc.sql("""
                select coalesce(sum(troco), 0) from venda where loja_id = :l and criado_em >= :ini and criado_em < :fim
                """).param("l", lojaId).param("ini", iv.inicio()).param("fim", iv.fim()).query(BigDecimal.class).single();
        recebido.merge(Meio.DINHEIRO, troco, BigDecimal::subtract);
        jdbc.sql("""
                select r.meio as meio, sum(r.valor) as valor
                from venda_devolucao_restituicao r join venda_devolucao e on e.id = r.devolucao_id and e.loja_id = r.loja_id
                where r.loja_id = :l and e.criado_em >= :ini and e.criado_em < :fim
                group by r.meio
                """).param("l", lojaId).param("ini", iv.inicio()).param("fim", iv.fim()).query(PorMeio.class).list()
                .forEach(r -> restituido.put(Meio.valueOf(r.meio()), r.valor()));

        // Devolução de venda com fiado: a parte que baixou o saldo do título não sai por meio de pagamento algum.
        BigDecimal abatidoFiado = jdbc.sql("""
                select coalesce(sum(a.valor), 0) from venda_devolucao_abatimento a
                join venda_devolucao e on e.id = a.devolucao_id and e.loja_id = a.loja_id
                where a.loja_id = :l and e.criado_em >= :ini and e.criado_em < :fim
                """).param("l", lojaId).param("ini", iv.inicio()).param("fim", iv.fim()).query(BigDecimal.class).single();

        List<LinhaMeio> meios = new ArrayList<>();
        BigDecimal somaRecebido = BigDecimal.ZERO;
        BigDecimal somaRestituido = BigDecimal.ZERO;
        for (Meio m : Meio.values()) {
            meios.add(new LinhaMeio(m, recebido.get(m), restituido.get(m), recebido.get(m).subtract(restituido.get(m))));
            somaRecebido = somaRecebido.add(recebido.get(m));
            somaRestituido = somaRestituido.add(restituido.get(m));
        }

        // Série diária no fuso da loja (só dias com movimento).
        record DiaVenda(LocalDate dia, long quantidade, BigDecimal valor) {
        }
        record DiaDev(LocalDate dia, BigDecimal valor) {
        }
        Map<LocalDate, BigDecimal[]> dias = new TreeMap<>();
        Map<LocalDate, Long> quantidades = new TreeMap<>();
        jdbc.sql("""
                select (criado_em at time zone :fuso)::date as dia, count(*) as quantidade, sum(total) as valor
                from venda where loja_id = :l and criado_em >= :ini and criado_em < :fim group by 1
                """).param("fuso", iv.periodo().fuso()).param("l", lojaId).param("ini", iv.inicio()).param("fim", iv.fim())
                .query(DiaVenda.class).list().forEach(r -> {
                    dias.computeIfAbsent(r.dia(), k -> novoDia())[0] = r.valor();
                    quantidades.put(r.dia(), r.quantidade());
                });
        jdbc.sql("""
                select (criado_em at time zone :fuso)::date as dia, sum(valor_total) as valor
                from venda_devolucao where loja_id = :l and criado_em >= :ini and criado_em < :fim group by 1
                """).param("fuso", iv.periodo().fuso()).param("l", lojaId).param("ini", iv.inicio()).param("fim", iv.fim())
                .query(DiaDev.class).list().forEach(r -> dias.computeIfAbsent(r.dia(), k -> novoDia())[1] = r.valor());
        List<LinhaDia> porDia = new ArrayList<>();
        dias.forEach((dia, valores) -> porDia.add(new LinhaDia(dia, quantidades.getOrDefault(dia, 0L), valores[0],
                valores[1], valores[0].subtract(valores[1]))));

        TotaisVendas totais = new TotaisVendas(v.quantidade(), v.subtotal(), v.desconto(), v.total(), d.quantidade(),
                d.valor(), v.total().subtract(d.valor()));
        return new RelatorioVendas(iv.periodo(), totais, meios, porDia,
                new Conferencia(v.total().subtract(somaRecebido), d.valor().subtract(somaRestituido).subtract(abatidoFiado)));
    }

    private static BigDecimal[] novoDia() {
        return new BigDecimal[] {BigDecimal.ZERO.setScale(2), BigDecimal.ZERO.setScale(2)};
    }

    // ---------- estoque ----------

    public RelatorioEstoque estoque(UUID lojaId, String busca, boolean incluirInativos) {
        String q = busca == null || busca.isBlank() ? null : "%" + busca.trim().toLowerCase() + "%";
        List<LinhaEstoque> itens = jdbc.sql("""
                select p.id as produto_id, p.sku, p.descricao, p.unidade, p.ativo,
                       coalesce(s.quantidade, 0::numeric(14,3)) as saldo, p.preco_atual,
                       round(coalesce(s.quantidade, 0::numeric(14,3)) * p.preco_atual, 2) as valor_venda
                from produto p left join estoque_saldo s on s.produto_id = p.id and s.loja_id = p.loja_id
                where p.loja_id = :l and (p.ativo or :inativos)
                  and (cast(:q as text) is null or lower(p.descricao) like :q or lower(p.sku) like :q)
                order by lower(p.descricao), p.sku
                """).param("l", lojaId).param("inativos", incluirInativos).param("q", q)
                .query(LinhaEstoque.class).list();
        BigDecimal valor = BigDecimal.ZERO.setScale(2);
        long negativos = 0;
        long semSaldo = 0;
        for (LinhaEstoque i : itens) {
            valor = valor.add(i.valorVenda());
            if (i.saldo().signum() < 0) {
                negativos++;
            }
            if (i.saldo().signum() == 0) {
                semSaldo++;
            }
        }
        return new RelatorioEstoque(OffsetDateTime.now(), new TotaisEstoque(itens.size(), negativos, semSaldo, valor), itens);
    }

    // ---------- fechamentos ----------

    public RelatorioFechamentos fechamentos(UUID lojaId, LocalDate de, LocalDate ate) {
        Intervalo iv = intervalo(lojaId, de, ate);
        List<LinhaFechamento> linhas = jdbc.sql("""
                select f.id as fechamento_id, f.turno_id, t.terminal, f.operador_id, u.nome as operador,
                       t.aberto_em, f.fechado_em, f.fundo_inicial, f.total_vendas as vendas_dinheiro,
                       f.total_suprimentos as suprimentos, f.total_sangrias as sangrias,
                       f.total_devolucoes as devolucoes, f.total_recebimentos as recebimentos, f.esperado, f.contado, f.diferenca, f.justificativa,
                       f.total_cartao_debito as cartao_debito, f.total_cartao_credito as cartao_credito,
                       f.total_pix as pix
                from fechamento_turno f
                join turno_caixa t on t.id = f.turno_id and t.loja_id = f.loja_id
                join usuario u on u.id = f.operador_id
                where f.loja_id = :l and f.fechado_em >= :ini and f.fechado_em < :fim
                order by f.fechado_em, f.id
                """).param("l", lojaId).param("ini", iv.inicio()).param("fim", iv.fim()).query(LinhaFechamento.class).list();
        BigDecimal esperado = BigDecimal.ZERO.setScale(2);
        BigDecimal contado = BigDecimal.ZERO.setScale(2);
        BigDecimal diferenca = BigDecimal.ZERO.setScale(2);
        BigDecimal dinheiro = BigDecimal.ZERO.setScale(2);
        BigDecimal debito = BigDecimal.ZERO.setScale(2);
        BigDecimal credito = BigDecimal.ZERO.setScale(2);
        BigDecimal pix = BigDecimal.ZERO.setScale(2);
        long comDiferenca = 0;
        for (LinhaFechamento f : linhas) {
            esperado = esperado.add(f.esperado());
            contado = contado.add(f.contado());
            diferenca = diferenca.add(f.diferenca());
            dinheiro = dinheiro.add(f.vendasDinheiro());
            debito = debito.add(f.cartaoDebito());
            credito = credito.add(f.cartaoCredito());
            pix = pix.add(f.pix());
            if (f.diferenca().signum() != 0) {
                comDiferenca++;
            }
        }
        long abertos = jdbc.sql("""
                select count(*) from turno_caixa where loja_id = :l and status = 'ABERTO' and aberto_em < :fim
                """).param("l", lojaId).param("fim", iv.fim()).query(Long.class).single();
        return new RelatorioFechamentos(iv.periodo(),
                new TotaisFechamentos(linhas.size(), esperado, contado, diferenca, dinheiro, debito, credito, pix, comDiferenca),
                abertos, linhas);
    }
}
