package br.com.mercadinho.api.comum;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RotaSeguraTest {

    @Test
    void mascaraDocumentoNaRotaComOuSemPontuacao() {
        assertThat(RequisicaoLogFilter.rotaSegura("/api/v1/lojas/abc/clientes/documento/52998224725"))
                .isEqualTo("/api/v1/lojas/abc/clientes/documento/***");
        assertThat(RequisicaoLogFilter.rotaSegura("/api/v1/lojas/abc/clientes/documento/529.982.247-25"))
                .isEqualTo("/api/v1/lojas/abc/clientes/documento/***");
        assertThat(RequisicaoLogFilter.rotaSegura("/api/v1/lojas/abc/x/11222333000181")).endsWith("/x/***");
    }

    @Test
    void preservaRotasSemDadosPessoais() {
        String uuid = "/api/v1/lojas/4f1c2d3e-0000-4000-8000-123456789abc/clientes/4f1c2d3e-0000-4000-8000-123456789abd/fiado";
        assertThat(RequisicaoLogFilter.rotaSegura(uuid)).isEqualTo(uuid);
        assertThat(RequisicaoLogFilter.rotaSegura("/api/v1/saude")).isEqualTo("/api/v1/saude");
        assertThat(RequisicaoLogFilter.rotaSegura("/api/v1/lojas/abc/produtos/codigo/7891234")).endsWith("/codigo/7891234");
    }
}
