package br.com.mercadinho.api.acesso;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Falhas de login por origem, em janela fixa. Complementa o bloqueio por conta: limita quem testa muitas contas do
 * mesmo endereço. Fica em memória (a API é um monólito com uma instância); reiniciar a API zera as contagens.
 */
@Component
public class LimiteLoginOrigem {

    private static final int MAX_ORIGENS = 10_000;

    private record Janela(long inicio, int falhas, boolean avisada) {
    }

    private final Map<String, Janela> origens = new ConcurrentHashMap<>();
    private final int maxFalhas;
    private final long duracao;
    private final LongSupplier agora;

    @Autowired
    public LimiteLoginOrigem(@Value("${mercadinho.seguranca.login-origem.max-falhas:30}") int maxFalhas,
                             @Value("${mercadinho.seguranca.login-origem.janela-minutos:15}") int janelaMinutos) {
        this(maxFalhas, Duration.ofMinutes(janelaMinutos), System::currentTimeMillis);
    }

    LimiteLoginOrigem(int maxFalhas, Duration janela, LongSupplier agora) {
        this.maxFalhas = maxFalhas;
        this.duracao = janela.toMillis();
        this.agora = agora;
    }

    /**
     * Conta a tentativa antes de conferir a senha, para pedidos simultâneos não passarem do limite. Quem não falhar
     * deve chamar {@link #devolver}.
     */
    void reservar(String origem) {
        if (maxFalhas <= 0) {
            return;
        }
        long t = agora.getAsLong();
        if (origens.size() >= MAX_ORIGENS) {
            origens.values().removeIf(j -> t - j.inicio() >= duracao);
            if (origens.size() >= MAX_ORIGENS) {
                origens.clear();
            }
        }
        MuitasTentativasException[] recusa = new MuitasTentativasException[1];
        origens.compute(origem, (o, j) -> {
            if (j == null || t - j.inicio() >= duracao) {
                return new Janela(t, 1, false);
            }
            if (j.falhas() < maxFalhas) {
                return new Janela(j.inicio(), j.falhas() + 1, j.avisada());
            }
            long segundos = (j.inicio() + duracao - t + 999) / 1000;
            recusa[0] = new MuitasTentativasException(segundos, !j.avisada());
            return new Janela(j.inicio(), j.falhas(), true);
        });
        if (recusa[0] != null) {
            throw recusa[0];
        }
    }

    void devolver(String origem) {
        origens.computeIfPresent(origem, (o, j) -> new Janela(j.inicio(), Math.max(0, j.falhas() - 1), j.avisada()));
    }
}
