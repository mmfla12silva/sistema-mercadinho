package br.com.mercadinho.api.fiscal;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Padrão até a loja definir o cenário fiscal (DISC-02): nenhuma emissão acontece e a API recusa o pedido com
 * FISCAL_NAO_CONFIGURADO, sem fingir que existe documento autorizado.
 */
@Component
@ConditionalOnProperty(name = "mercadinho.fiscal.emissor", havingValue = "desativado", matchIfMissing = true)
public class EmissorFiscalDesativado implements EmissorFiscal {

    @Override
    public boolean configurado() {
        return false;
    }

    @Override
    public Resposta emitir(Pedido pedido) {
        throw naoConfigurado();
    }

    @Override
    public Resposta consultar(String correlacao) {
        throw naoConfigurado();
    }

    @Override
    public Resposta cancelar(String correlacao, String motivo) {
        throw naoConfigurado();
    }

    private static IllegalStateException naoConfigurado() {
        return new IllegalStateException("Emissor fiscal não configurado");
    }
}
