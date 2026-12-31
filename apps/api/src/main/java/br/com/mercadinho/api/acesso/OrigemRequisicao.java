package br.com.mercadinho.api.acesso;

import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Endereço de quem fez o pedido. O cabeçalho X-Real-IP só vale quando o pedido chega do proxy confiável (o nginx da
 * Web); de qualquer outro endereço ele é ignorado, senão bastaria inventá-lo para escapar do limite.
 */
@Component
class OrigemRequisicao {

    private final List<String> proxies;

    OrigemRequisicao(@Value("${mercadinho.seguranca.proxy-confiavel:}") String proxies) {
        this.proxies = Arrays.stream(proxies.split(",")).map(String::trim).filter(p -> !p.isEmpty()).toList();
    }

    String de(HttpServletRequest pedido) {
        String remoto = pedido.getRemoteAddr();
        String real = pedido.getHeader("X-Real-IP");
        if (real == null || real.isBlank() || real.length() > 45 || !ehProxy(remoto)) {
            return remoto;
        }
        return real.trim();
    }

    /** Nomes são resolvidos a cada pedido: o endereço do contêiner da Web muda quando ele é recriado. */
    private boolean ehProxy(String remoto) {
        for (String proxy : proxies) {
            try {
                for (InetAddress a : InetAddress.getAllByName(proxy)) {
                    if (a.getHostAddress().equals(remoto)) {
                        return true;
                    }
                }
            } catch (UnknownHostException e) {
                // Web desligada ou nome errado: segue pelo endereço da conexão.
            }
        }
        return false;
    }
}
