package br.com.mercadinho.api.maquininha;

import java.math.BigDecimal;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Padrão até a loja homologar equipamento, adquirente e modalidade (#92): nenhuma cobrança acontece e a API
 * recusa o pedido com MAQUININHA_NAO_CONFIGURADA, sem fingir que existe aprovação. O registro manual de cartão da
 * venda continua como hoje.
 */
@Component
@ConditionalOnProperty(name = "mercadinho.maquininha.provedor", havingValue = "desativado", matchIfMissing = true)
public class MaquininhaDesativada implements MaquininhaProvedor {

    @Override
    public String nome() {
        return "desativado";
    }

    @Override
    public boolean configurado() {
        return false;
    }

    @Override
    public Resposta iniciar(Pedido pedido) {
        throw naoConfigurada();
    }

    @Override
    public Resposta consultar(String correlacao) {
        throw naoConfigurada();
    }

    @Override
    public Resposta cancelar(String correlacao, String motivo) {
        throw naoConfigurada();
    }

    @Override
    public Resposta estornar(String correlacao, String correlacaoEstorno, BigDecimal valor, String motivo) {
        throw naoConfigurada();
    }

    private static IllegalStateException naoConfigurada() {
        return new IllegalStateException("Maquininha não configurada");
    }
}
