package br.com.mercadinho.api.contingencia;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.contingencia.ContingenciaService.Politica;
import br.com.mercadinho.api.contingencia.ContingenciaService.PoliticaPedido;
import br.com.mercadinho.api.contingencia.ContingenciaService.Situacao;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Contingência do caixa offline (PDV-04). Consultar a situação do terminal vale para quem opera PDV ou configura a
 * loja (o cliente a guarda para usar sem rede); gravar a política exige LOJA_CONFIGURAR.
 */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}/contingencia")
@Tag(name = "Contingência do caixa")
public class ContingenciaController {

    public record PoliticaRequisicao(
            @PositiveOrZero int versao,
            boolean vendaAvulsa,
            boolean cartaoPix,
            @Size(max = ContingenciaService.MAX_TERMINAIS) List<String> terminais) {
    }

    private static final Set<Permissao> LEITURA = Set.of(Permissao.PDV_OPERAR, Permissao.CAIXA_OPERAR, Permissao.LOJA_CONFIGURAR);

    private final Acesso acesso;
    private final ContingenciaService contingencia;

    public ContingenciaController(Acesso acesso, ContingenciaService contingencia) {
        this.acesso = acesso;
        this.contingencia = contingencia;
    }

    @GetMapping
    @Operation(summary = "Situação do terminal na política de contingência vigente: se a venda sem rede é permitida, "
            + "em quais meios e qual a versão da regra. Sem política gravada, nada é permitido. O fechamento do turno "
            + "com pendências segue 'MANTER_TURNO_ABERTO' até a loja decidir o fechamento provisório (#30, #34)")
    public Situacao situacao(@PathVariable UUID lojaId, @RequestParam(required = false) String terminal) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return contingencia.situacao(lojaId, terminal);
    }

    @GetMapping("/politica")
    @Operation(summary = "Política de contingência da loja, com a lista de terminais autorizados")
    public Politica politica(@PathVariable UUID lojaId) {
        acesso.exigir(lojaId, Permissao.LOJA_CONFIGURAR);
        return contingencia.politica(lojaId);
    }

    @PutMapping("/politica")
    @Operation(summary = "Grava a política de contingência (versão enviada = a que o cliente viu; 409 VERSAO_DESATUALIZADA "
            + "se outra pessoa alterou). Venda avulsa em contingência exige ao menos um terminal; cartão e Pix só valem "
            + "com a venda avulsa permitida. Cada gravação gera histórico imutável e auditoria")
    public Politica atualizar(@PathVariable UUID lojaId, @Valid @RequestBody PoliticaRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.LOJA_CONFIGURAR);
        return contingencia.atualizar(sessao, new PoliticaPedido(r.versao(), r.vendaAvulsa(), r.cartaoPix(), r.terminais()));
    }
}
