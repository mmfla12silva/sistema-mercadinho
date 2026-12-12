package br.com.mercadinho.api.fiscal;

import java.util.ArrayDeque;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Emissor de homologação simulado ({@code mercadinho.fiscal.emissor=simulado}). Reproduz o contrato do emissor real,
 * inclusive a idempotência por correlação e a perda de retorno, para homologar o ciclo sem emissor definido. Nunca
 * deve ser usado em produção: seus documentos não têm valor fiscal.
 */
@Component
@ConditionalOnProperty(name = "mercadinho.fiscal.emissor", havingValue = "simulado")
public class EmissorFiscalSimulado implements EmissorFiscal {

    /** Desfecho programado para a próxima chamada de emissão ou cancelamento. */
    public enum Cenario {
        /** Processa normalmente (autoriza ou cancela). */
        OK,
        /** O emissor recusa. */
        REJEITAR,
        /** A chamada se perde antes de chegar: nada é processado e o retorno não vem. */
        PERDER_ANTES,
        /** O emissor processa, mas o retorno se perde: o estado só aparece na consulta. */
        PERDER_DEPOIS
    }

    private record Registro(Situacao situacao, String numeroFiscal, String chave, String protocolo) {
    }

    private final Map<String, Registro> documentos = new ConcurrentHashMap<>();
    private final Queue<Cenario> emissoes = new ArrayDeque<>();
    private final Queue<Cenario> cancelamentos = new ArrayDeque<>();
    private boolean consultaIndisponivel;
    private int chamadasEmissao;

    public synchronized void programarEmissao(Cenario... cenarios) {
        emissoes.addAll(java.util.List.of(cenarios));
    }

    public synchronized void programarCancelamento(Cenario... cenarios) {
        cancelamentos.addAll(java.util.List.of(cenarios));
    }

    public synchronized void consultaIndisponivel(boolean valor) {
        this.consultaIndisponivel = valor;
    }

    public synchronized void reiniciar() {
        documentos.clear();
        emissoes.clear();
        cancelamentos.clear();
        consultaIndisponivel = false;
        chamadasEmissao = 0;
    }

    /** Documentos que o emissor realmente criou (independe de quantas vezes foi chamado). */
    public int documentosCriados() {
        return documentos.size();
    }

    public synchronized int chamadasEmissao() {
        return chamadasEmissao;
    }

    @Override
    public synchronized Resposta emitir(Pedido pedido) {
        chamadasEmissao++;
        Cenario c = emissoes.isEmpty() ? Cenario.OK : emissoes.poll();
        if (c == Cenario.PERDER_ANTES) {
            throw new EmissorIndisponivelException("timeout antes do emissor");
        }
        if (c == Cenario.REJEITAR) {
            return Resposta.rejeitada("Rejeição simulada: dados do documento inválidos");
        }
        // idempotente: a mesma correlação devolve o documento já criado, nunca um segundo
        Registro r = documentos.computeIfAbsent(pedido.correlacao(), k -> {
            String id = Integer.toString(documentos.size() + 1);
            return new Registro(Situacao.AUTORIZADO, id, "SIM" + k, "PROT" + id);
        });
        if (c == Cenario.PERDER_DEPOIS) {
            throw new EmissorIndisponivelException("timeout depois do emissor");
        }
        return new Resposta(r.situacao(), r.numeroFiscal(), r.chave(), r.protocolo(), null);
    }

    @Override
    public synchronized Resposta consultar(String correlacao) {
        if (consultaIndisponivel) {
            return Resposta.de(Situacao.INDETERMINADO);
        }
        Registro r = documentos.get(correlacao);
        return r == null ? Resposta.de(Situacao.NAO_ENCONTRADO)
                : new Resposta(r.situacao(), r.numeroFiscal(), r.chave(), r.protocolo(), null);
    }

    @Override
    public synchronized Resposta cancelar(String correlacao, String motivo) {
        Cenario c = cancelamentos.isEmpty() ? Cenario.OK : cancelamentos.poll();
        if (c == Cenario.PERDER_ANTES) {
            throw new EmissorIndisponivelException("timeout antes do emissor");
        }
        Registro r = documentos.get(correlacao);
        if (r == null) {
            return Resposta.rejeitada("Documento não encontrado no emissor");
        }
        if (c == Cenario.REJEITAR) {
            return Resposta.rejeitada("Cancelamento recusado: prazo do emissor excedido");
        }
        Registro cancelado = new Registro(Situacao.CANCELADO, r.numeroFiscal(), r.chave(), r.protocolo());
        documentos.put(correlacao, cancelado);
        if (c == Cenario.PERDER_DEPOIS) {
            throw new EmissorIndisponivelException("timeout depois do emissor");
        }
        return new Resposta(Situacao.CANCELADO, cancelado.numeroFiscal(), cancelado.chave(), cancelado.protocolo(), null);
    }
}
