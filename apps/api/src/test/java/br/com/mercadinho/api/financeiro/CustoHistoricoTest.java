package br.com.mercadinho.api.financeiro;

import static org.assertj.core.api.Assertions.assertThat;

import br.com.mercadinho.api.financeiro.CustoHistorico.Movimento;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** FIN-04: custo histórico reconstruído do razão de estoque. Sem banco. */
class CustoHistoricoTest {

    final UUID produto = UUID.randomUUID();

    @Test
    void mediaMovelPonderaAEntradaSobreOSaldoEASaidaNaoAlteraAMedia() {
        Movimento e1 = entrada(10, "4.00");
        Movimento v1 = saida("VENDA", 5, UUID.randomUUID());
        Movimento e2 = entrada(10, "6.00");
        Movimento v2 = saida("VENDA", 5, UUID.randomUUID());

        var r = CustoHistorico.calcular(CustoHistorico.CUSTO_MEDIO, List.of(e1, v1, e2, v2));

        assertThat(r.porMovimento().get(v1.id())).isEqualByComparingTo("4.00");
        // saldo 5 a 4,00 + 10 a 6,00 = 80 / 15
        assertThat(r.porMovimento().get(v2.id())).isEqualByComparingTo("5.333333");
        assertThat(r.porItemVenda().get(v1.origemId())).isEqualByComparingTo("4.00");
        assertThat(r.porItemVenda().get(v2.origemId())).isEqualByComparingTo("5.333333");
    }

    @Test
    void ultimaCompraUsaOCustoDaEntradaMaisRecenteAteOMomentoDaSaida() {
        Movimento e1 = entrada(10, "4.00");
        Movimento v1 = saida("VENDA", 5, UUID.randomUUID());
        Movimento e2 = entrada(10, "9.00");
        Movimento v2 = saida("VENDA", 5, UUID.randomUUID());
        Movimento e3 = entrada(10, "20.00");

        var r = CustoHistorico.calcular(CustoHistorico.ULTIMA_COMPRA, List.of(e1, v1, e2, v2, e3));

        assertThat(r.porMovimento().get(v1.id())).isEqualByComparingTo("4.00");
        assertThat(r.porMovimento().get(v2.id())).isEqualByComparingTo("9.00");
    }

    @Test
    void devolucaoVoltaPeloCustoDaVendaOriginalEAjustaAMedia() {
        Movimento e1 = entrada(10, "4.00");
        Movimento v1 = saida("VENDA", 5, UUID.randomUUID());
        Movimento e2 = entrada(10, "6.00");
        Movimento v2 = saida("VENDA", 5, UUID.randomUUID());
        Movimento dev = new Movimento(UUID.randomUUID(), produto, "DEVOLUCAO_CLIENTE", new BigDecimal("1"), "DEVOLUCAO_ITEM",
                UUID.randomUUID(), null, v1.origemId());
        Movimento perda = saida("PERDA", 1, UUID.randomUUID());

        var r = CustoHistorico.calcular(CustoHistorico.CUSTO_MEDIO, List.of(e1, v1, e2, v2, dev, perda));

        assertThat(r.porMovimento().get(dev.id())).isEqualByComparingTo("4.00");
        // (10 x 5,333333 + 1 x 4,00) / 11
        assertThat(r.porMovimento().get(perda.id())).isEqualByComparingTo("5.212121");
    }

    @Test
    void saldoSemCustoConhecidoNaoGanhaCustoInventado() {
        Movimento carga = new Movimento(UUID.randomUUID(), produto, "CARGA_INICIAL", new BigDecimal("10"), "CARGA_INICIAL_ITEM",
                UUID.randomUUID(), null, null);
        Movimento v1 = saida("VENDA", 2, UUID.randomUUID());
        Movimento e1 = entrada(10, "5.00");
        Movimento v2 = saida("VENDA", 2, UUID.randomUUID());

        var r = CustoHistorico.calcular(CustoHistorico.CUSTO_MEDIO, List.of(carga, v1, e1, v2));

        assertThat(r.porMovimento()).doesNotContainKey(v1.id());
        assertThat(r.porItemVenda()).doesNotContainKey(v1.origemId());
        // a primeira entrada com custo define a média do produto
        assertThat(r.porMovimento().get(v2.id())).isEqualByComparingTo("5.00");
    }

    @Test
    void saldoNegativoOuZeradoReiniciaAMediaNaProximaEntrada() {
        Movimento e1 = entrada(5, "4.00");
        Movimento v1 = saida("VENDA", 5, UUID.randomUUID());
        Movimento e2 = entrada(5, "8.00");
        Movimento v2 = saida("VENDA", 1, UUID.randomUUID());

        var r = CustoHistorico.calcular(CustoHistorico.CUSTO_MEDIO, List.of(e1, v1, e2, v2));

        assertThat(r.porMovimento().get(v2.id())).isEqualByComparingTo("8.00");
    }

    @Test
    void produtosDiferentesTemEstadosIndependentes() {
        UUID outro = UUID.randomUUID();
        Movimento a = entrada(10, "4.00");
        Movimento b = new Movimento(UUID.randomUUID(), outro, "ENTRADA_RECEBIMENTO", new BigDecimal("10"), "RECEBIMENTO_ITEM",
                UUID.randomUUID(), new BigDecimal("7.00"), null);
        Movimento va = saida("VENDA", 1, UUID.randomUUID());
        Movimento vb = new Movimento(UUID.randomUUID(), outro, "VENDA", new BigDecimal("-1"), "VENDA_ITEM", UUID.randomUUID(), null, null);

        var r = CustoHistorico.calcular(CustoHistorico.CUSTO_MEDIO, List.of(a, va, b, vb));

        assertThat(r.porMovimento().get(va.id())).isEqualByComparingTo("4.00");
        assertThat(r.porMovimento().get(vb.id())).isEqualByComparingTo("7.00");
    }

    private Movimento entrada(int quantidade, String custo) {
        return new Movimento(UUID.randomUUID(), produto, "ENTRADA_RECEBIMENTO", new BigDecimal(quantidade), "RECEBIMENTO_ITEM",
                UUID.randomUUID(), new BigDecimal(custo), null);
    }

    private Movimento saida(String tipo, int quantidade, UUID origem) {
        return new Movimento(UUID.randomUUID(), produto, tipo, new BigDecimal(-quantidade), "VENDA".equals(tipo) ? "VENDA_ITEM" : "PERDA",
                origem, null, null);
    }
}
