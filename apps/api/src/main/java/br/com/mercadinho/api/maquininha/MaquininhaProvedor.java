package br.com.mercadinho.api.maquininha;

import br.com.mercadinho.api.venda.VendaService.Meio;
import java.math.BigDecimal;
import java.util.UUID;

/**
 * Porta da maquininha de cartão. Modelo, adquirente e modalidade de integração dependem da homologação com a loja
 * (#92): cada provedor homologado entra como um adaptador novo, sem mexer na regra do ciclo
 * ({@link MaquininhaService}).
 *
 * <p><b>Contrato:</b> {@code correlacao} identifica a tentativa no provedor e torna {@link #iniciar} e os demais
 * métodos idempotentes: repetir a mesma correlação nunca gera segunda cobrança. Perda de retorno (timeout, queda)
 * é sinalizada por {@link ProvedorIndisponivelException}; nesse caso o resultado é desconhecido e só
 * {@link #consultar} o esclarece. O adaptador nunca devolve PAN completo, CVV, trilha ou segredo; a {@link Resposta}
 * ainda trunca o que vier a mais.
 */
public interface MaquininhaProvedor {

    enum Situacao { APROVADA, RECUSADA, CANCELADA, ESTORNADA, EM_ANDAMENTO, NAO_ENCONTRADA, INDETERMINADA }

    record Pedido(UUID lojaId, String terminal, String correlacao, Meio meio, BigDecimal valor, int parcelas) {
    }

    /**
     * Retorno do provedor, já saneado: guarda só os quatro últimos dígitos do cartão e mascara sequências longas de
     * dígitos no motivo, para que nenhum número de cartão chegue ao banco, aos logs ou à auditoria.
     */
    record Resposta(Situacao situacao, String referencia, String bandeira, String ultimosDigitos, String motivo) {
        public Resposta {
            referencia = limitar(referencia, 80);
            bandeira = limitar(bandeira, 20);
            ultimosDigitos = quatroUltimos(ultimosDigitos);
            motivo = limitar(mascarar(motivo), 300);
        }

        public static Resposta de(Situacao situacao) {
            return new Resposta(situacao, null, null, null, null);
        }

        public static Resposta recusada(String motivo) {
            return new Resposta(Situacao.RECUSADA, null, null, null, motivo);
        }

        static String quatroUltimos(String valor) {
            if (valor == null) {
                return null;
            }
            String digitos = valor.replaceAll("\\D", "");
            return digitos.length() < 4 ? null : digitos.substring(digitos.length() - 4);
        }

        static String mascarar(String texto) {
            return texto == null ? null : texto.replaceAll("\\d{9,}", "***");
        }

        private static String limitar(String texto, int max) {
            if (texto == null || texto.isBlank()) {
                return null;
            }
            String t = texto.trim();
            return t.length() <= max ? t : t.substring(0, max);
        }
    }

    /** Falha sem resposta confiável: o terminal pode ou não ter cobrado. */
    class ProvedorIndisponivelException extends RuntimeException {
        public ProvedorIndisponivelException(String mensagem) {
            super(mensagem);
        }
    }

    /** Nome gravado em cada tentativa, para saber por qual provedor ela passou. */
    String nome();

    /** Falso enquanto a loja não definiu o provedor: a API recusa a cobrança em vez de simular aprovação. */
    default boolean configurado() {
        return true;
    }

    /** Envia o valor ao terminal. Esperado: APROVADA, RECUSADA ou CANCELADA (desistência no terminal). */
    Resposta iniciar(Pedido pedido);

    /** Esclarece a tentativa pela correlação, sem cobrar: qualquer situação, inclusive NAO_ENCONTRADA. */
    Resposta consultar(String correlacao);

    /** Cancela tentativa em curso ou desfaz aprovação ainda não confirmada na venda. Esperado: CANCELADA. */
    Resposta cancelar(String correlacao, String motivo);

    /**
     * Estorna, total ou parcialmente, uma aprovação já usada numa venda. {@code correlacaoEstorno} identifica este
     * estorno e o torna idempotente (repetir não estorna duas vezes). Esperado: ESTORNADA ou RECUSADA.
     */
    Resposta estornar(String correlacao, String correlacaoEstorno, BigDecimal valor, String motivo);
}
