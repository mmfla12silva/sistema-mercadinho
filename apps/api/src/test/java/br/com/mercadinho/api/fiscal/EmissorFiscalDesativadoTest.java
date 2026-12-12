package br.com.mercadinho.api.fiscal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Sem emissor configurado (padrão até a DISC-02), a API não finge emitir documento. */
class EmissorFiscalDesativadoTest {

    @Test
    void emissorPadraoEstaDesativadoERecusaQualquerChamada() {
        var emissor = new EmissorFiscalDesativado();
        assertThat(emissor.configurado()).isFalse();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> emissor.emitir(null)).isInstanceOf(IllegalStateException.class);
    }
}
