package br.com.mercadinho.api.acesso;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class LimiteLoginOrigemTest {

    final AtomicLong agora = new AtomicLong(1_000_000);
    final LimiteLoginOrigem limite = new LimiteLoginOrigem(2, Duration.ofMinutes(15), agora::get);

    @Test
    void liberaQuandoAJanelaPassa() {
        limite.reservar("a");
        limite.reservar("a");
        agora.addAndGet(Duration.ofMinutes(5).toMillis());
        assertThatThrownBy(() -> limite.reservar("a"))
                .isInstanceOfSatisfying(MuitasTentativasException.class,
                        e -> assertThat(e.segundos()).isEqualTo(Duration.ofMinutes(10).toSeconds()));
        agora.addAndGet(Duration.ofMinutes(10).toMillis());
        limite.reservar("a");
    }

    @Test
    void devolverDesfazAReserva() {
        for (int i = 0; i < 10; i++) {
            limite.reservar("a");
            limite.devolver("a");
        }
        limite.reservar("a");
        limite.reservar("a");
        assertThatThrownBy(() -> limite.reservar("a")).isInstanceOf(MuitasTentativasException.class);
    }

    @Test
    void zeroDesliga() {
        LimiteLoginOrigem desligado = new LimiteLoginOrigem(0, Duration.ofMinutes(15), agora::get);
        for (int i = 0; i < 100; i++) {
            desligado.reservar("a");
        }
    }
}
