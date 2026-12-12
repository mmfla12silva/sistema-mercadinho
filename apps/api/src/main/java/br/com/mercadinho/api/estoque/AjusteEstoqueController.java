package br.com.mercadinho.api.estoque;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.estoque.AjusteEstoqueService.Ajuste;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Contagem, perdas e ajustes de estoque. Registrar exige CONTAGEM_REGISTRAR; aprovar e rejeitar exigem
 * AJUSTE_APROVAR. A loja da sessão deve ser a da rota.
 */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}/estoque/ajustes")
@Tag(name = "Estoque")
public class AjusteEstoqueController {

    public record AjusteRequisicao(
            @NotBlank @Size(max = 80) String chaveOperacao,
            @NotBlank String tipo,
            @NotNull UUID produtoId,
            @NotNull BigDecimal quantidade,
            @NotBlank @Size(max = 200) String motivo) {
    }

    public record RejeicaoRequisicao(@NotBlank @Size(max = 200) String motivo) {
    }

    private static final Set<Permissao> LEITURA = Set.of(Permissao.CONTAGEM_REGISTRAR, Permissao.AJUSTE_APROVAR,
            Permissao.RELATORIO_CONSULTAR);

    private final Acesso acesso;
    private final AjusteEstoqueService ajustes;

    public AjusteEstoqueController(Acesso acesso, AjusteEstoqueService ajustes) {
        this.acesso = acesso;
        this.ajustes = ajustes;
    }

    @PostMapping
    @Operation(summary = "Registra contagem, perda ou ajuste pendente de aprovação, com motivo. 201 na primeira vez; "
            + "reenvio com a mesma chaveOperacao devolve 200 com o pedido original. CONTAGEM: quantidade é a "
            + "quantidade física; PERDA: quantidade perdida (> 0); AJUSTE: variação com sinal (≠ 0). Não altera o saldo")
    public ResponseEntity<Ajuste> registrar(@PathVariable UUID lojaId, @Valid @RequestBody AjusteRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.CONTAGEM_REGISTRAR);
        var resultado = ajustes.registrar(sessao, r.chaveOperacao(), r.tipo(), r.produtoId(), r.quantidade(), r.motivo());
        return ResponseEntity.status(resultado.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(resultado.ajuste());
    }

    @GetMapping
    @Operation(summary = "Lista pedidos de contagem, perda e ajuste (filtros: status, produtoId), do mais recente ao mais antigo")
    public List<Ajuste> listar(@PathVariable UUID lojaId, @RequestParam(required = false) String status,
                               @RequestParam(required = false) UUID produtoId, @RequestParam(defaultValue = "50") int limite,
                               @RequestParam(defaultValue = "0") int deslocamento) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return ajustes.listar(lojaId, status, produtoId, limite, deslocamento);
    }

    @GetMapping("/{ajusteId}")
    @Operation(summary = "Consulta um pedido, com saldo do registro, saldo atual e variação")
    public Ajuste obter(@PathVariable UUID lojaId, @PathVariable UUID ajusteId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return ajustes.obter(lojaId, ajusteId);
    }

    @PostMapping("/{ajusteId}/aprovar")
    @Operation(summary = "Aprova o ajuste: grava um movimento rastreável e soma a variação ao saldo atual, preservando "
            + "vendas posteriores à contagem. 200; reenvio devolve o ajuste já aprovado sem novo movimento")
    public Ajuste aprovar(@PathVariable UUID lojaId, @PathVariable UUID ajusteId) {
        var sessao = acesso.exigir(lojaId, Permissao.AJUSTE_APROVAR);
        return ajustes.aprovar(sessao, ajusteId).ajuste();
    }

    @PostMapping("/{ajusteId}/rejeitar")
    @Operation(summary = "Rejeita o ajuste com motivo, sem alterar o saldo")
    public Ajuste rejeitar(@PathVariable UUID lojaId, @PathVariable UUID ajusteId, @Valid @RequestBody RejeicaoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.AJUSTE_APROVAR);
        return ajustes.rejeitar(sessao, ajusteId, r.motivo()).ajuste();
    }
}
