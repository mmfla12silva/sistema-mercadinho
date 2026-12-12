package br.com.mercadinho.api.fiscal;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Porta do emissor fiscal. O emissor, a UF e o regime dependem da descoberta fiscal (DISC-02, #2): cada emissor
 * homologado entra como um adaptador novo, sem mexer na regra do ciclo (FiscalService).
 *
 * <p><b>Contrato:</b> {@code correlacao} identifica a operação no emissor e torna {@link #emitir} e {@link #cancelar}
 * idempotentes: repetir a mesma correlação nunca gera segundo documento. Perda de retorno (timeout, queda) é sinalizada
 * por {@link EmissorIndisponivelException}; nesse caso o resultado é desconhecido e só {@link #consultar} o esclarece.
 */
public interface EmissorFiscal {

    enum Situacao { AUTORIZADO, REJEITADO, CANCELADO, NAO_ENCONTRADO, INDETERMINADO }

    record Pedido(UUID lojaId, UUID vendaId, long numeroVenda, BigDecimal total, String correlacao) {
    }

    record Resposta(Situacao situacao, String numeroFiscal, String chaveAcesso, String protocolo, String motivo) {
        public static Resposta de(Situacao situacao) {
            return new Resposta(situacao, null, null, null, null);
        }

        public static Resposta rejeitada(String motivo) {
            return new Resposta(Situacao.REJEITADO, null, null, null, motivo);
        }
    }

    /** Falha sem resposta confiável: o emissor pode ou não ter processado o pedido. */
    class EmissorIndisponivelException extends RuntimeException {
        public EmissorIndisponivelException(String mensagem) {
            super(mensagem);
        }
    }

    /** Falso quando nenhum emissor foi configurado: a API recusa emissão em vez de simular documento. */
    default boolean configurado() {
        return true;
    }

    /** Resposta esperada: AUTORIZADO ou REJEITADO. */
    Resposta emitir(Pedido pedido);

    /** Esclarece o estado pela correlação: AUTORIZADO, REJEITADO, CANCELADO, NAO_ENCONTRADO ou INDETERMINADO. */
    Resposta consultar(String correlacao);

    /** Resposta esperada: CANCELADO ou REJEITADO (o documento continua autorizado). */
    Resposta cancelar(String correlacao, String motivo);
}
