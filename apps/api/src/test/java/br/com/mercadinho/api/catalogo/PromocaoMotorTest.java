package br.com.mercadinho.api.catalogo;

import static org.assertj.core.api.Assertions.assertThat;

import br.com.mercadinho.api.catalogo.PromocaoMotor.Aplicada;
import br.com.mercadinho.api.catalogo.PromocaoMotor.Regra;
import br.com.mercadinho.api.catalogo.PromocaoMotor.Resultado;
import br.com.mercadinho.api.catalogo.PromocaoMotor.Tipo;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Regra de preço das promoções, sem banco: vigência, quantidade, prioridade, acúmulo e arredondamento. */
class PromocaoMotorTest {

    static final OffsetDateTime INICIO = OffsetDateTime.of(2026, 12, 14, 8, 0, 0, 0, ZoneOffset.UTC);
    static final OffsetDateTime FIM = INICIO.plusDays(7);
    static final OffsetDateTime CRIADA = INICIO.minusDays(10);
    static final BigDecimal DEZ = new BigDecimal("10.00");

    static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    static Regra regra(String nome, Tipo tipo, String valor, int prioridade, boolean acumulavel) {
        return new Regra(UUID.randomUUID(), nome, tipo, d(valor), BigDecimal.ONE, prioridade, acumulavel, INICIO, FIM, null, CRIADA);
    }

    static Resultado avaliar(String preco, String qtd, OffsetDateTime em, Regra... regras) {
        return PromocaoMotor.avaliar(d(preco), d(qtd), List.of(regras), em);
    }

    static List<String> nomes(Resultado r) {
        return r.aplicadas().stream().map(a -> a.regra().nome()).toList();
    }

    @Test
    void percentualEPrecoFixoCalculamODescontoDaLinha() {
        Resultado pct = avaliar("10.00", "3", INICIO, regra("10%", Tipo.PERCENTUAL, "10.00", 1, false));
        assertThat(pct.bruto()).isEqualByComparingTo("30.00");
        assertThat(pct.desconto()).isEqualByComparingTo("3.00");
        assertThat(pct.total()).isEqualByComparingTo("27.00");

        Resultado fixo = avaliar("10.00", "3", INICIO, regra("8,50", Tipo.PRECO_FIXO, "8.50", 1, false));
        assertThat(fixo.desconto()).isEqualByComparingTo("4.50");
        assertThat(fixo.total()).isEqualByComparingTo("25.50");
    }

    @Test
    void precoFixoQueNaoBaixaOValorNaoContaComoAplicado() {
        Resultado r = avaliar("10.00", "2", INICIO, regra("igual", Tipo.PRECO_FIXO, "10.00", 1, false),
                regra("maior", Tipo.PRECO_FIXO, "12.00", 1, false));
        assertThat(r.aplicadas()).isEmpty();
        assertThat(r.desconto()).isEqualByComparingTo("0");
    }

    @Test
    void inicioEInclusivoEFimEExclusivo() {
        Regra r = regra("vigencia", Tipo.PERCENTUAL, "10.00", 1, false);
        assertThat(avaliar("10.00", "1", INICIO.minusNanos(1), r).aplicadas()).isEmpty();
        assertThat(avaliar("10.00", "1", INICIO, r).aplicadas()).hasSize(1);
        assertThat(avaliar("10.00", "1", FIM.minusNanos(1), r).aplicadas()).hasSize(1);
        assertThat(avaliar("10.00", "1", FIM, r).aplicadas()).isEmpty();
        assertThat(avaliar("10.00", "1", FIM.plusDays(1), r).aplicadas()).isEmpty();
    }

    @Test
    void encerramentoAntecipadoVaiSoParaInstantesPosteriores() {
        OffsetDateTime corte = INICIO.plusDays(2);
        Regra r = new Regra(UUID.randomUUID(), "encerrada", Tipo.PERCENTUAL, d("10.00"), BigDecimal.ONE, 1, false, INICIO, FIM,
                corte, CRIADA);
        assertThat(avaliar("10.00", "1", corte.minusSeconds(1), r).aplicadas()).hasSize(1);
        assertThat(avaliar("10.00", "1", corte, r).aplicadas()).isEmpty();
        // cancelada antes de começar nunca vale
        Regra cancelada = new Regra(UUID.randomUUID(), "cancelada", Tipo.PERCENTUAL, d("10.00"), BigDecimal.ONE, 1, false,
                INICIO, FIM, INICIO.minusHours(1), CRIADA);
        assertThat(avaliar("10.00", "1", INICIO.plusHours(1), cancelada).aplicadas()).isEmpty();
    }

    @Test
    void quantidadeMinimaDaLinhaCondicionaARegra() {
        Regra leve3 = new Regra(UUID.randomUUID(), "leve 3", Tipo.PRECO_FIXO, d("8.00"), d("3"), 1, false, INICIO, FIM, null, CRIADA);
        assertThat(avaliar("10.00", "2", INICIO, leve3).aplicadas()).isEmpty();
        assertThat(avaliar("10.00", "2.999", INICIO, leve3).aplicadas()).isEmpty();
        Resultado tres = avaliar("10.00", "3", INICIO, leve3);
        assertThat(tres.desconto()).isEqualByComparingTo("6.00");
        assertThat(avaliar("10.00", "5", INICIO, leve3).desconto()).isEqualByComparingTo("10.00");
    }

    @Test
    void menorNumeroDePrioridadeVenceQuandoNaoAcumulam() {
        Regra fraca = regra("20% prio 2", Tipo.PERCENTUAL, "20.00", 2, false);
        Regra forte = regra("10% prio 1", Tipo.PERCENTUAL, "10.00", 1, false);
        Resultado r = avaliar("10.00", "1", INICIO, fraca, forte);
        assertThat(nomes(r)).containsExactly("10% prio 1");
        assertThat(r.desconto()).isEqualByComparingTo("1.00");
    }

    @Test
    void empateDePrioridadeVenceOMaiorDescontoEDepoisAMaisAntiga() {
        Regra menor = regra("5%", Tipo.PERCENTUAL, "5.00", 1, false);
        Regra maior = regra("15%", Tipo.PERCENTUAL, "15.00", 1, false);
        assertThat(nomes(avaliar("10.00", "1", INICIO, menor, maior))).containsExactly("15%");

        Regra antiga = new Regra(UUID.randomUUID(), "antiga", Tipo.PERCENTUAL, d("10.00"), BigDecimal.ONE, 1, false, INICIO, FIM, null,
                CRIADA);
        Regra nova = new Regra(UUID.randomUUID(), "nova", Tipo.PERCENTUAL, d("10.00"), BigDecimal.ONE, 1, false, INICIO, FIM, null,
                CRIADA.plusDays(1));
        assertThat(nomes(avaliar("10.00", "1", INICIO, nova, antiga))).containsExactly("antiga");
        // o resultado não depende da ordem em que as regras chegam
        assertThat(nomes(avaliar("10.00", "1", INICIO, antiga, nova))).containsExactly("antiga");
    }

    @Test
    void regrasAcumulaveisSomamEmSequenciaSobreOValorJaReduzido() {
        Regra a = regra("A 10%", Tipo.PERCENTUAL, "10.00", 1, true);
        Regra b = regra("B 10%", Tipo.PERCENTUAL, "10.00", 2, true);
        Resultado r = avaliar("10.00", "3", INICIO, b, a);
        assertThat(nomes(r)).containsExactly("A 10%", "B 10%");
        assertThat(r.aplicadas()).extracting(Aplicada::ordem).containsExactly(1, 2);
        assertThat(r.aplicadas().get(0).desconto()).isEqualByComparingTo("3.00");
        assertThat(r.aplicadas().get(1).desconto()).isEqualByComparingTo("2.70"); // 10% de 27,00
        assertThat(r.desconto()).isEqualByComparingTo("5.70");
        assertThat(r.total()).isEqualByComparingTo("24.30");
    }

    @Test
    void regraNaoAcumulavelImpedeOuEImpedidaDeSomar() {
        Regra acumulavel = regra("acumulavel", Tipo.PERCENTUAL, "10.00", 1, true);
        Regra isolada = regra("isolada", Tipo.PERCENTUAL, "50.00", 2, false);
        assertThat(nomes(avaliar("10.00", "1", INICIO, acumulavel, isolada))).containsExactly("acumulavel");

        Regra isoladaPrimeiro = regra("isolada", Tipo.PERCENTUAL, "50.00", 1, false);
        Regra acumulavelDepois = regra("acumulavel", Tipo.PERCENTUAL, "10.00", 2, true);
        assertThat(nomes(avaliar("10.00", "1", INICIO, acumulavelDepois, isoladaPrimeiro))).containsExactly("isolada");
    }

    @Test
    void precoFixoAcumulaComPercentualSemPassarDoValor() {
        Regra pct = regra("20%", Tipo.PERCENTUAL, "20.00", 1, true);
        Regra fixo = regra("fixo 7", Tipo.PRECO_FIXO, "7.00", 2, true);
        // 3 x 10,00 = 30,00 -> 20% = 24,00 -> fixo 21,00 -> desconto 3,00 sobre o corrente
        Resultado r = avaliar("10.00", "3", INICIO, pct, fixo);
        assertThat(r.aplicadas().get(0).desconto()).isEqualByComparingTo("6.00");
        assertThat(r.aplicadas().get(1).desconto()).isEqualByComparingTo("3.00");
        assertThat(r.total()).isEqualByComparingTo("21.00");
        // preço fixo que já foi superado pelas anteriores não entra
        Regra fixoAlto = regra("fixo 9", Tipo.PRECO_FIXO, "9.00", 2, true);
        assertThat(nomes(avaliar("10.00", "3", INICIO, pct, fixoAlto))).containsExactly("20%");
    }

    @Test
    void arredondaMeioParaCimaEmDuasCasas() {
        // 3 x 3,35 = 10,05; 15% = 1,5075 -> 1,51
        Resultado r = avaliar("3.35", "3", INICIO, regra("15%", Tipo.PERCENTUAL, "15.00", 1, false));
        assertThat(r.bruto()).isEqualByComparingTo("10.05");
        assertThat(r.desconto()).isEqualByComparingTo("1.51");
        // 0,500 kg x 3,35 = 1,675 -> 1,68
        assertThat(PromocaoMotor.bruto(d("3.35"), d("0.500"))).isEqualByComparingTo("1.68");
        // 1,5 kg a 7,25 com preço fixo 6,99: bruto 10,875 -> 10,88; promocional 10,485 -> 10,49; desconto 0,39
        Resultado f = avaliar("7.25", "1.500", INICIO, regra("fixo", Tipo.PRECO_FIXO, "6.99", 1, false));
        assertThat(f.bruto()).isEqualByComparingTo("10.88");
        assertThat(f.desconto()).isEqualByComparingTo("0.39");
    }

    @Test
    void descontoNuncaPassaDoValorDaLinha() {
        Resultado r = avaliar("0.01", "1", INICIO, regra("quase tudo", Tipo.PERCENTUAL, "99.99", 1, false));
        assertThat(r.desconto()).isLessThanOrEqualTo(r.bruto());
        assertThat(r.total().signum()).isGreaterThanOrEqualTo(0);
    }

    @Test
    void semRegrasOValorFicaIntegro() {
        Resultado r = PromocaoMotor.avaliar(DEZ, d("2"), List.of(), INICIO);
        assertThat(r.aplicadas()).isEmpty();
        assertThat(r.desconto()).isEqualByComparingTo("0");
        assertThat(r.total()).isEqualByComparingTo("20.00");
    }
}
