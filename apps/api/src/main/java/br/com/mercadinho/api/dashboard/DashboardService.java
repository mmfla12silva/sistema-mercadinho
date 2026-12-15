package br.com.mercadinho.api.dashboard;

import br.com.mercadinho.api.caixa.CaixaService;
import br.com.mercadinho.api.estoque.ReposicaoService;
import br.com.mercadinho.api.financeiro.ApuracaoFinanceiraService;
import br.com.mercadinho.api.financeiro.ContaReceberService;
import br.com.mercadinho.api.relatorio.RelatorioService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Dashboard gerencial por loja (REL-02). Não guarda número nenhum: cada indicador é lido, no momento da consulta, da
 * mesma fonte do relatório de origem (relatórios de vendas, fechamentos e estoque; apuração financeira; contas a
 * pagar e a receber; alertas de estoque). Assim o total do painel é o total do relatório aberto a partir dele.
 *
 * <p>Cada fonte é consultada de forma independente: se uma falhar, só os indicadores dela ficam
 * {@link Estado#INDISPONIVEL}; os demais continuam. Falha de regra de negócio (período inválido) é validada antes e
 * volta como erro da requisição. Esta classe não abre transação própria justamente para que a falha de uma consulta
 * não contamine as outras (cada serviço de origem tem a sua).
 *
 * <p>Período: datas inclusivas no fuso da loja ({@code mercadinho.relatorio.fuso}), igual aos relatórios.
 */
@Service
public class DashboardService {

    private static final Logger LOG = LoggerFactory.getLogger(DashboardService.class);
    private static final int ITENS_DETALHE = 5;
    private static final int LIMITE_TURNOS = 200;

    public enum Estado {
        /** Há valor, calculado agora a partir da fonte. */
        DISPONIVEL,
        /** A fonte respondeu, mas não há movimento ou cadastro que gere o número (não é erro, nem zero "de verdade"). */
        SEM_DADOS,
        /** A fonte não respondeu, ou depende de uma definição da loja que ainda não existe. */
        INDISPONIVEL
    }

    public record Periodo(LocalDate de, LocalDate ate, String fuso) {
    }

    /** Qual relatório de origem abrir; o cliente reaplica {@code de} e {@code ate} do painel. */
    public record Origem(String relatorio, String rotulo) {
    }

    /**
     * `unidade`: MOEDA, QUANTIDADE ou PERCENTUAL. `valor` é nulo quando o estado não é DISPONIVEL.
     * `formula`, `fonte` e `referencia` documentam o número: como é calculado, de onde vem e a que data se refere.
     */
    public record Indicador(String chave, String grupo, String rotulo, String unidade, BigDecimal valor, Estado estado,
                            String mensagem, String formula, String fonte, String referencia, Origem origem) {
    }

    public record ItemEstoqueBaixo(UUID produtoId, String sku, String descricao, BigDecimal saldo,
                                   BigDecimal estoqueMinimo, BigDecimal falta) {
    }

    public record ItemVencimento(UUID loteId, String sku, String descricao, String lote, LocalDate validade,
                                 BigDecimal quantidade, Long diasParaVencer) {
    }

    public record Detalhes(List<ItemEstoqueBaixo> estoqueBaixo, List<ItemVencimento> vencidos,
                           List<ItemVencimento> aVencer) {
    }

    /** `diferenca = esperado - apurado`; zero em todas, é o painel fechando por dentro com as demais fontes. */
    public record Conferencia(String codigo, String descricao, BigDecimal esperado, BigDecimal apurado,
                              BigDecimal diferenca) {
    }

    public record Dashboard(UUID lojaId, Periodo periodo, OffsetDateTime atualizadoEm, List<Indicador> indicadores,
                            Detalhes detalhes, List<Conferencia> conferencias) {
    }

    private final RelatorioService relatorios;
    private final ApuracaoFinanceiraService apuracoes;
    private final ReposicaoService reposicao;
    private final ContaReceberService contasReceber;
    private final CaixaService caixa;
    private final JdbcClient jdbc;
    private final ZoneId fuso;

    public DashboardService(RelatorioService relatorios, ApuracaoFinanceiraService apuracoes, ReposicaoService reposicao,
                            ContaReceberService contasReceber, CaixaService caixa, JdbcClient jdbc,
                            @Value("${mercadinho.relatorio.fuso:America/Sao_Paulo}") String fuso) {
        this.relatorios = relatorios;
        this.apuracoes = apuracoes;
        this.reposicao = reposicao;
        this.contasReceber = contasReceber;
        this.caixa = caixa;
        this.jdbc = jdbc;
        this.fuso = ZoneId.of(fuso);
    }

    /** Resultado de uma fonte: o dado, ou o motivo de não haver. */
    private record Fonte<T>(T dado, String falha) {
        boolean ok() {
            return dado != null;
        }
    }

    private <T> Fonte<T> ler(String nome, Supplier<T> consulta) {
        try {
            return new Fonte<>(consulta.get(), null);
        } catch (RuntimeException e) {
            // Só o tipo da falha vai para o log: a mensagem pode carregar valores da loja.
            LOG.warn("Fonte do dashboard indisponível: {} ({})", nome, e.getClass().getSimpleName());
            return new Fonte<>(null, "A fonte \"" + nome + "\" não respondeu. Tente novamente em instantes.");
        }
    }

    public Dashboard consultar(UUID lojaId, LocalDate de, LocalDate ate) {
        ApuracaoFinanceiraService.validarPeriodo(de, ate);
        String periodo = "Período " + de + " a " + ate + ", fuso " + fuso.getId();
        LocalDate hoje = LocalDate.now(fuso);
        OffsetDateTime inicio = OffsetDateTime.now();

        Fonte<RelatorioService.RelatorioVendas> vendas = ler("Relatório de vendas", () -> relatorios.vendas(lojaId, de, ate));
        Fonte<RelatorioService.RelatorioFechamentos> fechamentos = ler("Relatório de fechamentos", () -> relatorios.fechamentos(lojaId, de, ate));
        Fonte<ApuracaoFinanceiraService.Apuracao> apuracao = ler("Apuração financeira", () -> apuracoes.apurar(lojaId, de, ate));
        Fonte<ReposicaoService.Alertas> alertas = ler("Alertas de estoque", () -> reposicao.alertas(lojaId, null));
        Fonte<ContaReceberService.Faixas> receber = ler("Contas a receber", () -> contasReceber.faixasDeAtraso(lojaId, null, null));
        Fonte<ContaReceberService.Faixas> fiado = ler("Contas a receber (fiado)", () -> contasReceber.faixasDeAtraso(lojaId, "FIADO", null));
        Fonte<SaldoPagar> pagar = ler("Contas a pagar", () -> saldoAPagar(lojaId, hoje));
        Fonte<PosicaoCaixa> posicao = ler("Caixa", () -> posicaoDoCaixa(lojaId));

        List<Indicador> ind = new ArrayList<>();
        indicadoresDeVendas(ind, vendas, apuracao, periodo);
        indicadoresDeCaixa(ind, posicao, apuracao, fechamentos, periodo);
        indicadoresDeEstoque(ind, alertas, hoje);
        indicadoresFinanceiros(ind, pagar, receber, fiado, hoje);

        Detalhes detalhes = alertas.ok() ? detalhes(alertas.dado()) : new Detalhes(List.of(), List.of(), List.of());
        return new Dashboard(lojaId, new Periodo(de, ate, fuso.getId()), inicio, ind, detalhes,
                conferencias(vendas, apuracao));
    }

    // ---------- vendas ----------

    private void indicadoresDeVendas(List<Indicador> ind, Fonte<RelatorioService.RelatorioVendas> vendas,
                                     Fonte<ApuracaoFinanceiraService.Apuracao> apuracao, String periodo) {
        Origem origem = new Origem("VENDAS", "Relatório de vendas");
        String fonte = "Vendas, devoluções e cancelamentos da loja (relatório de vendas)";
        String ref = periodo + ". Venda pela data da conclusão; devolução e cancelamento pela data do evento.";
        if (!vendas.ok()) {
            for (String[] i : new String[][] {{"vendas_liquidas", "Vendas líquidas", "MOEDA"},
                    {"numero_vendas", "Número de vendas", "QUANTIDADE"}, {"ticket_medio", "Tíquete médio", "MOEDA"}}) {
                ind.add(indisponivel(i[0], "VENDAS", i[1], i[2], vendas.falha(), "", fonte, ref, origem));
            }
        } else {
            RelatorioService.TotaisVendas t = vendas.dado().totais();
            boolean semMovimento = t.quantidadeVendas() == 0 && t.quantidadeDevolucoes() == 0;
            String vazio = "Nenhuma venda, devolução ou cancelamento no período.";
            ind.add(valor("vendas_liquidas", "VENDAS", "Vendas líquidas", "MOEDA", t.liquido(), semMovimento, vazio,
                    "vendido - devolvido (cancelamento conta como devolução)", fonte, ref, origem));
            ind.add(valor("numero_vendas", "VENDAS", "Número de vendas", "QUANTIDADE", BigDecimal.valueOf(t.quantidadeVendas()),
                    t.quantidadeVendas() == 0, vazio, "quantidade de vendas concluídas no período", fonte, ref, origem));
            BigDecimal ticket = t.quantidadeVendas() == 0 ? null
                    : t.liquido().divide(BigDecimal.valueOf(t.quantidadeVendas()), 2, RoundingMode.HALF_UP);
            ind.add(valor("ticket_medio", "VENDAS", "Tíquete médio", "MOEDA", ticket, ticket == null, vazio,
                    "vendas líquidas ÷ número de vendas (arredondado em 2 casas)", fonte, ref, origem));
        }

        Origem origemMargem = new Origem("APURACAO", "Apuração e margem");
        String fonteMargem = "Apuração financeira (custo histórico das mercadorias vendidas)";
        String formulaMargem = "(receita líquida - custo da mercadoria vendida) ÷ receita líquida";
        if (!apuracao.ok()) {
            ind.add(indisponivel("margem_bruta", "VENDAS", "Margem bruta", "PERCENTUAL", apuracao.falha(), formulaMargem,
                    fonteMargem, ref, origemMargem));
            return;
        }
        ApuracaoFinanceiraService.Apuracao a = apuracao.dado();
        BigDecimal margem = a.competencia().margemBrutaPercentual();
        if (a.criterioCusto() == null) {
            ind.add(indisponivel("margem_bruta", "VENDAS", "Margem bruta", "PERCENTUAL",
                    "A loja ainda não definiu o critério de custo; sem ele a margem não é calculada.", formulaMargem,
                    fonteMargem, ref, origemMargem));
        } else if (!a.custoCompleto() || margem == null) {
            ind.add(indisponivel("margem_bruta", "VENDAS", "Margem bruta", "PERCENTUAL",
                    "Há produtos vendidos sem custo conhecido; a margem ficaria incompleta e não é exibida.", formulaMargem,
                    fonteMargem, ref, origemMargem));
        } else {
            ind.add(valor("margem_bruta", "VENDAS", "Margem bruta", "PERCENTUAL", margem,
                    a.competencia().receitaLiquida().signum() == 0, "Sem receita no período para calcular a margem.",
                    formulaMargem + "; critério de custo " + a.criterioCusto(), fonteMargem, ref, origemMargem));
        }
    }

    // ---------- caixa ----------

    private record PosicaoCaixa(int turnosAbertos, BigDecimal esperado) {
    }

    private PosicaoCaixa posicaoDoCaixa(UUID lojaId) {
        List<CaixaService.Turno> abertos = caixa.listarTurnos(lojaId, "ABERTO", null, null, LIMITE_TURNOS, 0);
        BigDecimal esperado = BigDecimal.ZERO.setScale(2);
        for (CaixaService.Turno t : abertos) {
            esperado = esperado.add(caixa.conciliar(lojaId, t.id()).esperado());
        }
        return new PosicaoCaixa(abertos.size(), esperado);
    }

    private void indicadoresDeCaixa(List<Indicador> ind, Fonte<PosicaoCaixa> posicao,
                                    Fonte<ApuracaoFinanceiraService.Apuracao> apuracao,
                                    Fonte<RelatorioService.RelatorioFechamentos> fechamentos, String periodo) {
        Origem porTurno = new Origem("FECHAMENTOS", "Fechamentos de turno");
        String fonteTurno = "Movimentos confirmados dos turnos abertos (conciliação do caixa)";
        String refAgora = "Posição no momento da consulta, independente do período.";
        if (!posicao.ok()) {
            ind.add(indisponivel("caixa_posicao", "CAIXA", "Dinheiro esperado nos turnos abertos", "MOEDA", posicao.falha(),
                    "", fonteTurno, refAgora, porTurno));
        } else {
            PosicaoCaixa p = posicao.dado();
            String msg = p.turnosAbertos() == 0 ? "Nenhum turno aberto agora."
                    : p.turnosAbertos() + (p.turnosAbertos() == 1 ? " turno aberto." : " turnos abertos.");
            Indicador i = valor("caixa_posicao", "CAIXA", "Dinheiro esperado nos turnos abertos", "MOEDA", p.esperado(),
                    p.turnosAbertos() == 0, msg, "soma, por turno aberto, de fundo + vendas em dinheiro + suprimentos - sangrias "
                            + "- devoluções + recebimentos em dinheiro", fonteTurno, refAgora, porTurno);
            ind.add(p.turnosAbertos() == 0 ? i : new Indicador(i.chave(), i.grupo(), i.rotulo(), i.unidade(), i.valor(),
                    i.estado(), msg, i.formula(), i.fonte(), i.referencia(), i.origem()));
        }

        Origem origemFech = new Origem("FECHAMENTOS", "Fechamentos de turno");
        String refFech = periodo + ". Turno pela data do fechamento; os abertos ficam fora.";
        String fonteFech = "Fechamentos de turno da loja (relatório de fechamentos)";
        if (!fechamentos.ok()) {
            ind.add(indisponivel("caixa_diferenca", "CAIXA", "Diferença nos fechamentos", "MOEDA", fechamentos.falha(),
                    "", fonteFech, refFech, origemFech));
        } else {
            RelatorioService.TotaisFechamentos t = fechamentos.dado().totais();
            ind.add(valor("caixa_diferenca", "CAIXA", "Diferença nos fechamentos", "MOEDA", t.diferenca(),
                    t.quantidade() == 0, "Nenhum turno fechado no período.", "soma de (contado - esperado) dos turnos fechados",
                    fonteFech, refFech, origemFech));
        }

        Origem origemCaixa = new Origem("APURACAO", "Apuração financeira (caixa)");
        String fonteCaixa = "Movimentos de caixa e baixas (apuração financeira, bloco Caixa)";
        String refCaixa = periodo + ". Pela data em que o dinheiro entrou ou saiu.";
        String[][] defs = {
                {"caixa_entradas", "Entradas de caixa", "dinheiro das vendas + recebimentos de títulos (fiado, cartão, Pix), líquidos de estornos"},
                {"caixa_saidas", "Saídas de caixa", "devoluções em dinheiro + pagamentos de contas a pagar, líquidos de estornos"},
                {"caixa_recebimentos", "Liquidação de títulos no caixa", "baixas de contas a receber (inclui fiado) menos estornos; não entra em vendas"}};
        if (!apuracao.ok()) {
            for (String[] d : defs) {
                ind.add(indisponivel(d[0], "CAIXA", d[1], "MOEDA", apuracao.falha(), d[2], fonteCaixa, refCaixa, origemCaixa));
            }
            return;
        }
        ApuracaoFinanceiraService.Caixa c = apuracao.dado().caixa();
        BigDecimal[] valores = {c.entradas(), c.saidas(), c.recebimentos().subtract(c.estornosRecebimentos())};
        boolean vazio = c.entradas().signum() == 0 && c.saidas().signum() == 0 && c.recebimentos().signum() == 0;
        for (int i = 0; i < defs.length; i++) {
            ind.add(valor(defs[i][0], "CAIXA", defs[i][1], "MOEDA", valores[i], vazio, "Nenhum movimento de caixa no período.",
                    defs[i][2], fonteCaixa, refCaixa, origemCaixa));
        }
    }

    // ---------- estoque ----------

    private void indicadoresDeEstoque(List<Indicador> ind, Fonte<ReposicaoService.Alertas> alertas, LocalDate hoje) {
        Origem origem = new Origem("ALERTAS_ESTOQUE", "Alertas de estoque");
        String fonte = "Saldo do razão de estoque e lotes com validade (alertas de estoque)";
        String ref = "Posição de " + hoje + ", independente do período.";
        String[][] defs = {
                {"estoque_baixo", "Produtos abaixo do mínimo", "produtos com saldo menor que o estoque mínimo definido"},
                {"vencimentos_proximos", "Lotes a vencer", "lotes com saldo que vencem dentro dos dias de alerta da loja"},
                {"vencimentos_vencidos", "Lotes vencidos", "lotes com saldo e validade anterior a hoje"}};
        if (!alertas.ok()) {
            for (String[] d : defs) {
                ind.add(indisponivel(d[0], "ESTOQUE", d[1], "QUANTIDADE", alertas.falha(), d[2], fonte, ref, origem));
            }
            return;
        }
        ReposicaoService.Alertas a = alertas.dado();
        int[] qtd = {a.abaixoDoMinimo().size(), a.aVencer().size(), a.vencidos().size()};
        String[] vazio = {"Nenhum produto com estoque mínimo definido está abaixo dele.",
                "Nenhum lote vence nos próximos " + a.diasAlerta() + " dias.", "Nenhum lote vencido com saldo."};
        for (int i = 0; i < defs.length; i++) {
            // Zero é um resultado válido (estoque em ordem), por isso fica DISPONIVEL com a explicação.
            ind.add(new Indicador(defs[i][0], "ESTOQUE", defs[i][1], "QUANTIDADE", BigDecimal.valueOf(qtd[i]), Estado.DISPONIVEL,
                    qtd[i] == 0 ? vazio[i] : (i == 1 ? "Alerta de " + a.diasAlerta() + " dias." : ""),
                    defs[i][2], fonte, ref, origem));
        }
    }

    private static Detalhes detalhes(ReposicaoService.Alertas a) {
        return new Detalhes(
                a.abaixoDoMinimo().stream().limit(ITENS_DETALHE)
                        .map(i -> new ItemEstoqueBaixo(i.produtoId(), i.sku(), i.descricao(), i.saldo(), i.estoqueMinimo(), i.falta()))
                        .toList(),
                a.vencidos().stream().limit(ITENS_DETALHE).map(DashboardService::item).toList(),
                a.aVencer().stream().limit(ITENS_DETALHE).map(DashboardService::item).toList());
    }

    private static ItemVencimento item(br.com.mercadinho.api.estoque.LoteService.Lote l) {
        return new ItemVencimento(l.id(), l.sku(), l.descricao(), l.lote(), l.validade(), l.quantidade(), l.diasParaVencer());
    }

    // ---------- financeiro ----------

    private record SaldoPagar(BigDecimal saldo, BigDecimal vencido, long parcelas) {
    }

    private SaldoPagar saldoAPagar(UUID lojaId, LocalDate hoje) {
        return jdbc.sql("""
                select coalesce(sum(valor - valor_pago), 0) as saldo,
                       coalesce(sum(valor - valor_pago) filter (where vencimento < :hoje), 0) as vencido,
                       count(*) as parcelas
                from conta_pagar_parcela where loja_id = :l and valor_pago < valor
                """).param("l", lojaId).param("hoje", hoje).query(SaldoPagar.class).single();
    }

    private void indicadoresFinanceiros(List<Indicador> ind, Fonte<SaldoPagar> pagar, Fonte<ContaReceberService.Faixas> receber,
                                        Fonte<ContaReceberService.Faixas> fiado, LocalDate hoje) {
        String ref = "Posição de " + hoje + ", independente do período.";
        Origem origemPagar = new Origem("CONTAS_PAGAR", "Contas a pagar (fluxo de caixa)");
        String fontePagar = "Parcelas em aberto de contas a pagar";
        if (!pagar.ok()) {
            ind.add(indisponivel("contas_pagar", "FINANCEIRO", "Contas a pagar", "MOEDA", pagar.falha(), "", fontePagar, ref, origemPagar));
            ind.add(indisponivel("contas_pagar_vencidas", "FINANCEIRO", "Contas a pagar vencidas", "MOEDA", pagar.falha(), "",
                    fontePagar, ref, origemPagar));
        } else {
            SaldoPagar p = pagar.dado();
            ind.add(valor("contas_pagar", "FINANCEIRO", "Contas a pagar", "MOEDA", p.saldo(), p.parcelas() == 0,
                    "Nenhuma parcela a pagar em aberto.", "soma de (valor da parcela - valor pago líquido de estornos) das parcelas em aberto",
                    fontePagar, ref, origemPagar));
            ind.add(valor("contas_pagar_vencidas", "FINANCEIRO", "Contas a pagar vencidas", "MOEDA", p.vencido(), p.parcelas() == 0,
                    "Nenhuma parcela a pagar em aberto.", "mesmo saldo, só das parcelas com vencimento anterior a hoje",
                    fontePagar, ref, origemPagar));
        }

        Origem origemReceber = new Origem("CONTAS_RECEBER", "Contas a receber (faixas de atraso)");
        String fonteReceber = "Parcelas em aberto de contas a receber: cartão, Pix e fiado";
        String formulaReceber = "soma de (valor - recebido - abatido) das parcelas em aberto; o fiado está incluído e a liquidação "
                + "(baixa) reduz o saldo e entra no caixa, nunca em vendas";
        if (!receber.ok()) {
            ind.add(indisponivel("contas_receber", "FINANCEIRO", "Contas a receber", "MOEDA", receber.falha(), formulaReceber,
                    fonteReceber, ref, origemReceber));
            ind.add(indisponivel("contas_receber_vencidas", "FINANCEIRO", "Contas a receber vencidas", "MOEDA", receber.falha(), "",
                    fonteReceber, ref, origemReceber));
        } else {
            ContaReceberService.Faixas f = receber.dado();
            boolean vazio = f.faixas().stream().mapToInt(ContaReceberService.FaixaAtraso::parcelas).sum() == 0;
            ind.add(valor("contas_receber", "FINANCEIRO", "Contas a receber", "MOEDA", f.saldoTotal(), vazio,
                    "Nenhuma parcela a receber em aberto.", formulaReceber, fonteReceber, ref, origemReceber));
            ind.add(valor("contas_receber_vencidas", "FINANCEIRO", "Contas a receber vencidas", "MOEDA", f.saldoVencido(), vazio,
                    "Nenhuma parcela a receber em aberto.", "mesmo saldo, só das parcelas com vencimento anterior a hoje",
                    fonteReceber, ref, origemReceber));
        }
        if (!fiado.ok()) {
            ind.add(indisponivel("fiado_em_aberto", "FINANCEIRO", "Fiado em aberto", "MOEDA", fiado.falha(), "",
                    "Parcelas em aberto de fiado", ref, origemReceber));
        } else {
            ContaReceberService.Faixas f = fiado.dado();
            boolean vazio = f.faixas().stream().mapToInt(ContaReceberService.FaixaAtraso::parcelas).sum() == 0;
            ind.add(valor("fiado_em_aberto", "FINANCEIRO", "Fiado em aberto", "MOEDA", f.saldoTotal(), vazio,
                    "Nenhum fiado em aberto.", "parte do saldo a receber cuja origem é fiado (já incluída em Contas a receber)",
                    "Parcelas em aberto de fiado", ref, origemReceber));
        }
    }

    // ---------- conferências ----------

    private List<Conferencia> conferencias(Fonte<RelatorioService.RelatorioVendas> vendas,
                                           Fonte<ApuracaoFinanceiraService.Apuracao> apuracao) {
        List<Conferencia> lista = new ArrayList<>();
        if (vendas.ok()) {
            RelatorioService.RelatorioVendas v = vendas.dado();
            BigDecimal devolvido = v.totais().devolvido();
            lista.add(conferencia("DEVOLUCOES_X_RESTITUICOES",
                    "Devolvido e cancelado contra a soma restituída por meio de pagamento mais o fiado abatido",
                    devolvido, devolvido.subtract(v.conferencia().diferencaRestituicoes())));
            if (apuracao.ok()) {
                ApuracaoFinanceiraService.Competencia c = apuracao.dado().competencia();
                lista.add(conferencia("VENDAS_X_APURACAO", "Vendas líquidas do relatório contra vendas menos devoluções da apuração financeira",
                        v.totais().liquido(), c.vendas().subtract(c.devolucoes())));
            }
        }
        if (apuracao.ok()) {
            for (ApuracaoFinanceiraService.Conferencia c : apuracao.dado().conferencias()) {
                lista.add(new Conferencia("APURACAO_" + c.codigo(), c.descricao(), c.esperado(), c.apurado(), c.diferenca()));
            }
        }
        return lista;
    }

    private static Conferencia conferencia(String codigo, String descricao, BigDecimal esperado, BigDecimal apurado) {
        return new Conferencia(codigo, descricao, esperado, apurado, esperado.subtract(apurado));
    }

    // ---------- montagem ----------

    private static Indicador valor(String chave, String grupo, String rotulo, String unidade, BigDecimal valor, boolean semDados,
                                   String mensagemSemDados, String formula, String fonte, String referencia, Origem origem) {
        if (semDados) {
            return new Indicador(chave, grupo, rotulo, unidade, null, Estado.SEM_DADOS, mensagemSemDados, formula, fonte,
                    referencia, origem);
        }
        return new Indicador(chave, grupo, rotulo, unidade, valor, Estado.DISPONIVEL, "", formula, fonte, referencia, origem);
    }

    private static Indicador indisponivel(String chave, String grupo, String rotulo, String unidade, String motivo,
                                          String formula, String fonte, String referencia, Origem origem) {
        return new Indicador(chave, grupo, rotulo, unidade, null, Estado.INDISPONIVEL, motivo, formula, fonte, referencia, origem);
    }
}
