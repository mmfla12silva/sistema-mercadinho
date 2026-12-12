package br.com.mercadinho.api.acesso;

import br.com.mercadinho.api.comum.ErroResposta;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Ponto de proteção da aprovação de ajustes de estoque. A regra de acesso (loja da sessão e
 * permissão AJUSTE_APROVAR) já vale; o ajuste em si será implementado em EST-02 (#8).
 */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}/estoque/ajustes")
@Tag(name = "Estoque")
public class AjusteEstoqueController {

    private final Acesso acesso;

    public AjusteEstoqueController(Acesso acesso) {
        this.acesso = acesso;
    }

    @PostMapping("/{ajusteId}/aprovar")
    @Operation(summary = "Aprova um ajuste de estoque (acesso validado; domínio pendente em EST-02)")
    public ResponseEntity<ErroResposta> aprovar(@PathVariable UUID lojaId, @PathVariable UUID ajusteId) {
        acesso.exigir(lojaId, Permissao.AJUSTE_APROVAR);
        return ResponseEntity.status(HttpStatus.NOT_IMPLEMENTED)
                .body(new ErroResposta("NAO_IMPLEMENTADO", "Aprovação de ajuste será entregue em EST-02."));
    }
}
