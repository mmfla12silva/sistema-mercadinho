package br.com.mercadinho.api.maquininha;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Terminal de homologação simulado ({@code mercadinho.maquininha.provedor=simulado}). Reproduz o contrato do provedor
 * real, inclusive a idempotência por correlação e a perda de retorno, para homologar o ciclo sem equipamento. Nunca
 * deve ser usado em produção: nada aqui cobra um cartão de verdade.
 *
 * <p>Sem cenário programado, os centavos do valor escolhem o desfecho (como num ambiente de testes de adquirente):
 * {@code ,01} recusa; {@code ,02} perde a chamada antes de chegar; {@code ,03} cobra mas perde o retorno;
 * {@code ,04} desistência no terminal; qualquer outro valor aprova.
 */
@Component
@ConditionalOnProperty(name = "mercadinho.maquininha.provedor", havingValue = "simulado")
public class MaquininhaSimulada implements MaquininhaProvedor {

    /** Desfecho programado para a próxima chamada de iniciar. */
    public enum Cenario { APROVAR, RECUSAR, DESISTIR, PERDER_ANTES, PERDER_DEPOIS }

    private record Registro(Situacao situacao, String referencia, BigDecimal valor, BigDecimal estornado) {
        Registro com(Situacao nova) {
            return new Registro(nova, referencia, valor, estornado);
        }
    }

    private final Map<String, Registro> cobrancas = new ConcurrentHashMap<>();
    private final Queue<Cenario> programados = new ArrayDeque<>();
    private final Map<String, Resposta> estornos = new ConcurrentHashMap<>();
    private boolean consultaIndisponivel;
    private int chamadasIniciar;
    private long sequencia;

    public synchronized void programar(Cenario... cenarios) {
        programados.addAll(List.of(cenarios));
    }

    public synchronized void consultaIndisponivel(boolean valor) {
        this.consultaIndisponivel = valor;
    }

    public synchronized void reiniciar() {
        cobrancas.clear();
        estornos.clear();
        programados.clear();
        consultaIndisponivel = false;
        chamadasIniciar = 0;
    }

    /** Quantas vezes {@link #iniciar} foi chamado (inclui repetições). */
    public synchronized int chamadasIniciar() {
        return chamadasIniciar;
    }

    /** Cobranças aprovadas que o terminal realmente tem (independe de quantas vezes foi chamado). */
    public synchronized long aprovadasNoTerminal() {
        return cobrancas.values().stream().filter(r -> r.situacao() == Situacao.APROVADA).count();
    }

    @Override
    public String nome() {
        return "simulado";
    }

    @Override
    public synchronized Resposta iniciar(Pedido pedido) {
        chamadasIniciar++;
        Registro ja = cobrancas.get(pedido.correlacao());
        if (ja != null) { // idempotente: repetir a correlação devolve a cobrança original
            return resposta(ja);
        }
        Cenario cenario = programados.isEmpty() ? porCentavos(pedido.valor()) : programados.poll();
        switch (cenario) {
            case PERDER_ANTES -> throw new ProvedorIndisponivelException("Terminal sem resposta");
            case RECUSAR -> {
                cobrancas.put(pedido.correlacao(), new Registro(Situacao.RECUSADA, null, pedido.valor(), BigDecimal.ZERO));
                return Resposta.recusada("Transação negada pelo emissor");
            }
            case DESISTIR -> {
                cobrancas.put(pedido.correlacao(), new Registro(Situacao.CANCELADA, null, pedido.valor(), BigDecimal.ZERO));
                return new Resposta(Situacao.CANCELADA, null, null, null, "Cliente desistiu no terminal");
            }
            default -> {
                Registro r = new Registro(Situacao.APROVADA, "SIM" + (++sequencia) + "-" + pedido.correlacao().hashCode() % 100000,
                        pedido.valor(), BigDecimal.ZERO);
                cobrancas.put(pedido.correlacao(), r);
                if (cenario == Cenario.PERDER_DEPOIS) {
                    throw new ProvedorIndisponivelException("Retorno do terminal perdido");
                }
                return resposta(r);
            }
        }
    }

    @Override
    public synchronized Resposta consultar(String correlacao) {
        if (consultaIndisponivel) {
            throw new ProvedorIndisponivelException("Consulta indisponível");
        }
        Registro r = cobrancas.get(correlacao);
        return r == null ? Resposta.de(Situacao.NAO_ENCONTRADA) : resposta(r);
    }

    @Override
    public synchronized Resposta cancelar(String correlacao, String motivo) {
        Registro r = cobrancas.get(correlacao);
        if (r == null) {
            return Resposta.de(Situacao.NAO_ENCONTRADA);
        }
        if (r.situacao() == Situacao.APROVADA || r.situacao() == Situacao.CANCELADA) {
            cobrancas.put(correlacao, r.com(Situacao.CANCELADA));
            return new Resposta(Situacao.CANCELADA, r.referencia(), "SIMULADA", "0000", null);
        }
        return resposta(r);
    }

    @Override
    public synchronized Resposta estornar(String correlacao, String correlacaoEstorno, BigDecimal valor, String motivo) {
        Resposta feito = estornos.get(correlacaoEstorno);
        if (feito != null) { // idempotente: repetir o estorno devolve o original
            return feito;
        }
        Registro r = cobrancas.get(correlacao);
        if (r == null || r.situacao() != Situacao.APROVADA || r.estornado().add(valor).compareTo(r.valor()) > 0) {
            return Resposta.recusada("Estorno não permitido para esta transação");
        }
        cobrancas.put(correlacao, new Registro(Situacao.APROVADA, r.referencia(), r.valor(), r.estornado().add(valor)));
        Resposta ok = new Resposta(Situacao.ESTORNADA, r.referencia() + "-E" + (++sequencia), "SIMULADA", "0000", null);
        estornos.put(correlacaoEstorno, ok);
        return ok;
    }

    /** Estornos que o terminal realmente executou (independe de quantas vezes foi chamado). */
    public synchronized int estornosNoTerminal() {
        return estornos.size();
    }

    private static Resposta resposta(Registro r) {
        return new Resposta(r.situacao(), r.referencia(), "SIMULADA", "0000", null);
    }

    private static Cenario porCentavos(BigDecimal valor) {
        int centavos = valor.movePointRight(2).abs().remainder(BigDecimal.valueOf(100)).intValue();
        return switch (centavos) {
            case 1 -> Cenario.RECUSAR;
            case 2 -> Cenario.PERDER_ANTES;
            case 3 -> Cenario.PERDER_DEPOIS;
            case 4 -> Cenario.DESISTIR;
            default -> Cenario.APROVAR;
        };
    }
}
