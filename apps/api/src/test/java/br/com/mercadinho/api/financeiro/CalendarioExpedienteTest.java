package br.com.mercadinho.api.financeiro;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Regra aprovada pela loja: o vencimento que cai em domingo ou feriado nacional passa para o próximo dia com expediente. */
class CalendarioExpedienteTest {

    @Test
    void diaComExpedienteNaoMuda() {
        assertThat(CalendarioExpediente.proximoComExpediente(LocalDate.of(2026, 12, 18))).isEqualTo(LocalDate.of(2026, 12, 18)); // sexta
        assertThat(CalendarioExpediente.proximoComExpediente(LocalDate.of(2026, 12, 19))).isEqualTo(LocalDate.of(2026, 12, 19)); // sábado
    }

    @Test
    void domingoPassaParaSegunda() {
        assertThat(CalendarioExpediente.proximoComExpediente(LocalDate.of(2026, 12, 20))).isEqualTo(LocalDate.of(2026, 12, 21));
    }

    @Test
    void feriadoNacionalFixoEmDiaUtilPassaParaODiaSeguinte() {
        assertThat(CalendarioExpediente.proximoComExpediente(LocalDate.of(2026, 1, 1))).isEqualTo(LocalDate.of(2026, 1, 2));
        assertThat(CalendarioExpediente.proximoComExpediente(LocalDate.of(2026, 4, 21))).isEqualTo(LocalDate.of(2026, 4, 22));
        assertThat(CalendarioExpediente.proximoComExpediente(LocalDate.of(2026, 12, 25))).isEqualTo(LocalDate.of(2026, 12, 26));
    }

    @Test
    void sextaFeiraSantaMovelAcompanhaAPascoa() {
        assertThat(CalendarioExpediente.pascoa(2026)).isEqualTo(LocalDate.of(2026, 4, 5));
        assertThat(CalendarioExpediente.pascoa(2027)).isEqualTo(LocalDate.of(2027, 3, 28));
        assertThat(CalendarioExpediente.semExpediente(LocalDate.of(2026, 4, 3))).isTrue();
        assertThat(CalendarioExpediente.proximoComExpediente(LocalDate.of(2027, 3, 26))).isEqualTo(LocalDate.of(2027, 3, 27));
    }

    @Test
    void feriadoNoSabadoSeguidoDeDomingoVaiParaASegunda() {
        // 25/12/2027 é sábado (Natal) e 26/12 é domingo
        assertThat(CalendarioExpediente.proximoComExpediente(LocalDate.of(2027, 12, 25))).isEqualTo(LocalDate.of(2027, 12, 27));
    }

    @Test
    void ultimoDiaDeAnoComExpedienteNaoMuda() {
        assertThat(CalendarioExpediente.semExpediente(LocalDate.of(2026, 12, 31))).isFalse();
    }

    @Test
    void feriadoMunicipalCadastradoPelaLojaPassaParaOProximoDiaComExpediente() {
        var loja = new CalendarioExpediente.Calendario(Set.of(LocalDate.of(2026, 12, 18)), Set.of());
        assertThat(CalendarioExpediente.semExpediente(LocalDate.of(2026, 12, 18))).isFalse(); // só vale na loja que cadastrou
        assertThat(CalendarioExpediente.proximoComExpediente(LocalDate.of(2026, 12, 18), loja)).isEqualTo(LocalDate.of(2026, 12, 19));
    }

    @Test
    void diaDaSemanaSemExpedienteSomaAoDomingo() {
        var loja = new CalendarioExpediente.Calendario(Set.of(), Set.of(DayOfWeek.MONDAY));
        // sábado 19/12/2026 segue aberto; domingo 20 e segunda 21 fecham; terça 22 abre
        assertThat(CalendarioExpediente.proximoComExpediente(LocalDate.of(2026, 12, 19), loja)).isEqualTo(LocalDate.of(2026, 12, 19));
        assertThat(CalendarioExpediente.proximoComExpediente(LocalDate.of(2026, 12, 20), loja)).isEqualTo(LocalDate.of(2026, 12, 22));
    }

    @Test
    void dataCadastradaEDiaDaSemanaSeCombinam() {
        var loja = new CalendarioExpediente.Calendario(Set.of(LocalDate.of(2026, 12, 22)), Set.of(DayOfWeek.MONDAY));
        assertThat(CalendarioExpediente.proximoComExpediente(LocalDate.of(2026, 12, 20), loja)).isEqualTo(LocalDate.of(2026, 12, 23));
    }

    @Test
    void calendarioSemDiaAbertoNaoTravaABusca() {
        var tudo = new CalendarioExpediente.Calendario(Set.of(), java.util.EnumSet.allOf(DayOfWeek.class));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> CalendarioExpediente.proximoComExpediente(LocalDate.of(2026, 12, 18), tudo))
                .isInstanceOf(IllegalStateException.class);
    }
}
