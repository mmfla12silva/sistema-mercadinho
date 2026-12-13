package br.com.mercadinho.api.catalogo;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.catalogo.BalancaService.Leitura;
import br.com.mercadinho.api.catalogo.BalancaService.Perfil;
import br.com.mercadinho.api.catalogo.BalancaService.TipoValor;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Perfis de etiqueta de balança e leitura de etiqueta. Cadastrar perfil exige CATALOGO_GERENCIAR; interpretar uma
 * etiqueta aceita as mesmas permissões de consulta do catálogo. A loja da sessão deve ser a da rota.
 */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}/balanca")
@Tag(name = "Catálogo")
public class BalancaController {

    public record PerfilRequisicao(
            @NotBlank @Size(max = 60) String nome,
            @NotBlank @Size(max = 80) String equipamento,
            @NotBlank @Size(max = 4) String prefixo,
            int tamanhoCodigo,
            int tamanhoValor,
            @NotNull TipoValor tipoValor,
            String unidadePeso,
            int casasValor,
            Boolean digitoEan,
            Boolean ativo) {
    }

    public record EtiquetaRequisicao(@NotBlank @Size(max = 64) String codigo) {
    }

    private static final Set<Permissao> LEITURA = Set.of(
            Permissao.CATALOGO_GERENCIAR, Permissao.PDV_OPERAR, Permissao.ESTOQUE_MOVIMENTAR, Permissao.CONTAGEM_REGISTRAR);

    private final Acesso acesso;
    private final BalancaService balanca;

    public BalancaController(Acesso acesso, BalancaService balanca) {
        this.acesso = acesso;
        this.balanca = balanca;
    }

    @GetMapping("/perfis")
    @Operation(summary = "Lista os perfis de etiqueta de balança da loja")
    public List<Perfil> perfis(@PathVariable UUID lojaId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return balanca.perfis(lojaId);
    }

    @PostMapping("/perfis")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Cadastra o layout de etiqueta de um equipamento homologado")
    public Perfil criar(@PathVariable UUID lojaId, @Valid @RequestBody PerfilRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.CATALOGO_GERENCIAR);
        return balanca.criarPerfil(sessao, perfil(r));
    }

    @PutMapping("/perfis/{perfilId}")
    @Operation(summary = "Altera ou inativa um perfil de etiqueta")
    public Perfil alterar(@PathVariable UUID lojaId, @PathVariable UUID perfilId, @Valid @RequestBody PerfilRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.CATALOGO_GERENCIAR);
        return balanca.alterarPerfil(sessao, perfilId, perfil(r));
    }

    @PostMapping("/etiquetas/interpretar")
    @Operation(summary = "Interpreta uma etiqueta de balança: produto, quantidade, total, preço vigente e saldo. "
            + "404 ETIQUETA_NAO_RECONHECIDA quando o código não é de etiqueta (trate como código de barras comum)")
    public Leitura interpretar(@PathVariable UUID lojaId, @Valid @RequestBody EtiquetaRequisicao r) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return balanca.interpretar(lojaId, r.codigo());
    }

    private static Perfil perfil(PerfilRequisicao r) {
        return new Perfil(null, r.nome(), r.equipamento(), r.prefixo(), r.tamanhoCodigo(), r.tamanhoValor(),
                r.tipoValor(), r.unidadePeso(), r.casasValor(), r.digitoEan() == null || r.digitoEan(),
                r.ativo() == null || r.ativo());
    }
}
