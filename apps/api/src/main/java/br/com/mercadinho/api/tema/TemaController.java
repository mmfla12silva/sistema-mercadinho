package br.com.mercadinho.api.tema;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.tema.TemaService.Tema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.EnumSet;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Tema da loja (UX-02). Qualquer usuário da loja consulta (todos os canais pintam a interface); alterar exige LOJA_CONFIGURAR. */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}/tema")
@Tag(name = "Tema da loja")
public class TemaController {

    public record TemaRequisicao(@PositiveOrZero int versao, @NotBlank String corPrimaria) {
    }

    private final Acesso acesso;
    private final TemaService tema;

    public TemaController(Acesso acesso, TemaService tema) {
        this.acesso = acesso;
        this.tema = tema;
    }

    @GetMapping
    @Operation(summary = "Tema vigente da loja da sessão. Loja sem tema gravado devolve o padrão (#0F766E) com versao 0")
    public Tema obter(@PathVariable UUID lojaId) {
        acesso.exigirAlguma(lojaId, EnumSet.allOf(Permissao.class));
        return tema.obter(lojaId);
    }

    @PutMapping
    @Operation(summary = "Grava a cor primária da loja (#RRGGBB com contraste mínimo de 4,5:1 contra branco e contra #F8FAFC). "
            + "`versao` é a que o cliente leu: versão velha dá 409 VERSAO_DESATUALIZADA. Restaurar o padrão é gravar #0F766E. "
            + "Auditado com o valor anterior e o novo")
    public Tema salvar(@PathVariable UUID lojaId, @Valid @RequestBody TemaRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.LOJA_CONFIGURAR);
        return tema.salvar(sessao, r.versao(), r.corPrimaria());
    }
}
