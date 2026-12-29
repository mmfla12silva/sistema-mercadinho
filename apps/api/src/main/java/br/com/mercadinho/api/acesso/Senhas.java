package br.com.mercadinho.api.acesso;

import br.com.mercadinho.api.comum.NegocioException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;

/** Regra das senhas definidas por troca ou redefinição. */
final class Senhas {

    private Senhas() {
    }

    /** De 10 a 72 caracteres; o BCrypt só considera 72 bytes, e letras acentuadas ocupam mais de um. */
    static void exigirValida(String senha) {
        if (senha == null || senha.length() < 10 || senha.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "SENHA_INVALIDA",
                    "A senha deve ter entre 10 e 72 caracteres (letras acentuadas contam em dobro no limite).");
        }
    }
}
