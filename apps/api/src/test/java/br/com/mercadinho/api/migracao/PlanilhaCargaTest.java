package br.com.mercadinho.api.migracao;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import br.com.mercadinho.api.comum.NegocioException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PlanilhaCargaTest {

    @Test
    void mapeiaColunasPorSinonimoComPontoEVirgulaEBom() {
        String csv = "﻿Código;Produto;UN;Preço Venda;Estoque;EAN\r\n"
                + "A1;Arroz 5kg;UN;24,90;10;789|790\r\n"
                + ";;;;;\r\n"
                + "B2;\"Feijão; carioca\";UN;\"1.234,50\";3;\r\n";
        List<PlanilhaCarga.Linha> l = PlanilhaCarga.ler(csv, null);
        assertThat(l).hasSize(2);
        assertThat(l.get(0).sku()).isEqualTo("A1");
        assertThat(l.get(0).codigos()).isEqualTo("789|790");
        assertThat(l.get(1).numero()).isEqualTo(4); // o cabeçalho é a linha 1
        assertThat(l.get(1).descricao()).isEqualTo("Feijão; carioca");
        assertThat(PlanilhaCarga.numero(l.get(1).preco())).isEqualByComparingTo("1234.50");
    }

    @Test
    void aceitaVirgulaComoSeparadorEMapeamentoExplicito() {
        String csv = "ref,nome,medida,pv,qtd\nX,Leite,UN,5.50,2\n";
        List<PlanilhaCarga.Linha> l = PlanilhaCarga.ler(csv, Map.of("sku", "ref"));
        assertThat(l).singleElement().satisfies(x -> {
            assertThat(x.sku()).isEqualTo("X");
            assertThat(x.saldo()).isEqualTo("2");
        });
    }

    @Test
    void recusaColunaObrigatoriaAusenteEMapeamentoInvalido() {
        assertThatThrownBy(() -> PlanilhaCarga.ler("sku;descricao\nA;B\n", null))
                .isInstanceOfSatisfying(NegocioException.class, e -> assertThat(e.codigo()).isEqualTo("COLUNA_OBRIGATORIA_AUSENTE"));
        assertThatThrownBy(() -> PlanilhaCarga.ler("sku;descricao;un;preco\nA;B;UN;1\n", Map.of("saldo", "nada")))
                .isInstanceOfSatisfying(NegocioException.class, e -> assertThat(e.codigo()).isEqualTo("COLUNA_NAO_ENCONTRADA"));
        assertThatThrownBy(() -> PlanilhaCarga.ler("sku;descricao\n", null))
                .isInstanceOfSatisfying(NegocioException.class, e -> assertThat(e.codigo()).isEqualTo("PLANILHA_VAZIA"));
    }

    @Test
    void numerosEmFormatoBrasileiroEInternacional() {
        assertThat(PlanilhaCarga.numero("R$ 1.234,56")).isEqualByComparingTo("1234.56");
        assertThat(PlanilhaCarga.numero("4,5")).isEqualByComparingTo("4.5");
        assertThat(PlanilhaCarga.numero("4.5")).isEqualByComparingTo("4.5");
        assertThatThrownBy(() -> PlanilhaCarga.numero("1.234.567")).isInstanceOf(NumberFormatException.class);
        assertThatThrownBy(() -> PlanilhaCarga.numero("abc")).isInstanceOf(NumberFormatException.class);
    }
}
