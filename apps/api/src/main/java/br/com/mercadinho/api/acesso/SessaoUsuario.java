package br.com.mercadinho.api.acesso;

import java.util.Set;
import java.util.UUID;

/** Sessão validada na requisição atual: quem é, em qual loja e o que pode fazer agora. */
public record SessaoUsuario(
        UUID sessaoId,
        UUID usuarioId,
        UUID lojaId,
        UUID perfilId,
        String perfilNome,
        Set<Permissao> permissoes) {
}
