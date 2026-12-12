package br.com.mercadinho.api.fiscal;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.fiscal.FiscalService.Documento;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Documento fiscal da venda. Emitir exige PDV_OPERAR; cancelar exige ESTORNO_APROVAR (Gerente e Administrador);
 * consultar o emissor aceita as duas; ler o documento aceita também relatórios. Sempre na loja da sessão.
 */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}/vendas/{vendaId}/fiscal")
@Tag(name = "Fiscal")
public class FiscalController {

    public record CancelamentoRequisicao(@NotBlank @Size(min = 3, max = 200) String motivo) {
    }

    private static final Set<Permissao> LEITURA = Set.of(Permissao.PDV_OPERAR, Permissao.RELATORIO_CONSULTAR,
            Permissao.ESTORNO_APROVAR);
    private static final Set<Permissao> RECONCILIAR = Set.of(Permissao.PDV_OPERAR, Permissao.ESTORNO_APROVAR);

    private final Acesso acesso;
    private final FiscalService fiscal;

    public FiscalController(Acesso acesso, FiscalService fiscal) {
        this.acesso = acesso;
        this.fiscal = fiscal;
    }

    @GetMapping
    @Operation(summary = "Documento fiscal da venda com a situação e o histórico de eventos (404 se ainda não houve emissão)")
    public Documento obter(@PathVariable UUID lojaId, @PathVariable UUID vendaId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return fiscal.documento(lojaId, vendaId);
    }

    @PostMapping("/emissao")
    @Operation(summary = "Emite (ou reprocessa) o documento da venda. Há um documento por venda: repetir não cria outro. "
            + "Rejeição do emissor volta 200 com situacao REJEITADO (corrija e repita). Retorno perdido volta 202 com "
            + "situacao INCERTO: a API consulta o emissor antes de qualquer novo envio. "
            + "409: FISCAL_NAO_CONFIGURADO, VENDA_CANCELADA, EMISSAO_EM_ANDAMENTO, RETORNO_INCERTO")
    public ResponseEntity<Documento> emitir(@PathVariable UUID lojaId, @PathVariable UUID vendaId) {
        var sessao = acesso.exigir(lojaId, Permissao.PDV_OPERAR);
        return resposta(fiscal.emitir(sessao, vendaId));
    }

    @PostMapping("/consulta")
    @Operation(summary = "Consulta o emissor pela correlação e reconcilia um documento com retorno incerto "
            + "(sem reenviar nada). Em estado estável apenas registra a consulta")
    public ResponseEntity<Documento> consultar(@PathVariable UUID lojaId, @PathVariable UUID vendaId) {
        var sessao = acesso.exigirAlguma(lojaId, RECONCILIAR);
        return resposta(fiscal.consultar(sessao, vendaId));
    }

    @PostMapping("/cancelamento")
    @Operation(summary = "Cancela o documento autorizado de uma venda já cancelada no PDV. Recusa do emissor mantém o "
            + "documento autorizado (200, com o motivo no histórico); retorno perdido volta 202 e exige consulta antes de "
            + "repetir. 409: CANCELAMENTO_EXIGE_VENDA_CANCELADA, DOCUMENTO_NAO_AUTORIZADO, EMISSAO_INCERTA, RETORNO_INCERTO")
    public ResponseEntity<Documento> cancelar(@PathVariable UUID lojaId, @PathVariable UUID vendaId,
                                              @Valid @RequestBody CancelamentoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.ESTORNO_APROVAR);
        return resposta(fiscal.cancelar(sessao, vendaId, r.motivo()));
    }

    private static ResponseEntity<Documento> resposta(Documento d) {
        boolean incerto = d.situacao().equals("INCERTO") || d.situacao().equals("CANCELAMENTO_INCERTO");
        return ResponseEntity.status(incerto ? HttpStatus.ACCEPTED : HttpStatus.OK).body(d);
    }
}
