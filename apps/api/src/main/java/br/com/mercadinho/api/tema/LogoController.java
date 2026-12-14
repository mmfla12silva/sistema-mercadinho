package br.com.mercadinho.api.tema;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.tema.LogoService.Logo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.EnumSet;
import java.util.UUID;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Logotipo da loja (UX-02). Qualquer usuário da loja consulta (todos os canais pintam o cabeçalho); alterar exige LOJA_CONFIGURAR. */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}/logo")
@Tag(name = "Logotipo da loja")
public class LogoController {

    public record LogoRequisicao(@PositiveOrZero int versao, @NotBlank String tipo, @NotBlank String dados) {
    }

    private final Acesso acesso;
    private final LogoService logo;

    public LogoController(Acesso acesso, LogoService logo) {
        this.acesso = acesso;
        this.logo = logo;
    }

    @GetMapping
    @Operation(summary = "Logotipo vigente da loja da sessão (arquivo em base64). Loja sem arquivo devolve versao 0 e tipo/dados nulos: usar a marca padrão")
    public Logo obter(@PathVariable UUID lojaId) {
        acesso.exigirAlguma(lojaId, EnumSet.allOf(Permissao.class));
        return logo.obter(lojaId);
    }

    @PutMapping
    @Operation(summary = "Grava o logotipo: `tipo` image/png ou image/svg+xml, `dados` em base64, até 512 KB (PNG até 2048 x 2048 px; SVG sem script, evento ou link externo). "
            + "`versao` é a que o cliente leu: versão velha dá 409 VERSAO_DESATUALIZADA. Auditado")
    public Logo salvar(@PathVariable UUID lojaId, @Valid @RequestBody LogoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.LOJA_CONFIGURAR);
        return logo.salvar(sessao, r.versao(), r.tipo(), r.dados());
    }

    @DeleteMapping
    @Operation(summary = "Restaura a marca padrão da loja. `versao` é a que o cliente leu (409 VERSAO_DESATUALIZADA se velha). Auditado")
    public Logo restaurarPadrao(@PathVariable UUID lojaId, @RequestParam @PositiveOrZero int versao) {
        var sessao = acesso.exigir(lojaId, Permissao.LOJA_CONFIGURAR);
        return logo.restaurarPadrao(sessao, versao);
    }
}
