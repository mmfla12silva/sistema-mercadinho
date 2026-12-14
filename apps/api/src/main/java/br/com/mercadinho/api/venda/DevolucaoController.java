package br.com.mercadinho.api.venda;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.venda.DevolucaoService.Destino;
import br.com.mercadinho.api.venda.DevolucaoService.Devolucao;
import br.com.mercadinho.api.venda.DevolucaoService.Elegibilidade;
import br.com.mercadinho.api.venda.DevolucaoService.ItemDevolucao;
import br.com.mercadinho.api.venda.DevolucaoService.Restituicao;
import br.com.mercadinho.api.venda.VendaService.Meio;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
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
import org.springframework.web.bind.annotation.RestController;

/**
 * Cancelamento e devolução de vendas. Registrar exige ESTORNO_APROVAR (Gerente e Administrador) e ser o operador do
 * turno informado, onde a restituição em dinheiro sai do numerário; consultar aceita também PDV_OPERAR e relatórios.
 */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}/vendas/{vendaId}")
@Tag(name = "Vendas")
public class DevolucaoController {

    public record ItemRequisicao(@NotNull UUID vendaItemId, @NotNull BigDecimal quantidade, @NotNull Destino destino) {
    }

    public record RestituicaoRequisicao(@NotNull Meio meio, @NotNull BigDecimal valor, @Size(max = 80) String referenciaExterna) {
    }

    public record DevolucaoRequisicao(
            @NotBlank @Size(max = 80) String chaveOperacao,
            @NotNull UUID turnoId,
            @NotBlank @Size(min = 3, max = 200) String motivo,
            @NotEmpty @Size(max = VendaService.MAX_ITENS) List<@Valid @NotNull ItemRequisicao> itens,
            @Size(max = 10) List<@Valid @NotNull RestituicaoRequisicao> restituicoes) {
    }

    public record CancelamentoRequisicao(
            @NotBlank @Size(max = 80) String chaveOperacao,
            @NotNull UUID turnoId,
            @NotBlank @Size(min = 3, max = 200) String motivo,
            Destino destino,
            @Size(max = 10) List<@Valid @NotNull RestituicaoRequisicao> restituicoes) {
    }

    private static final Set<Permissao> LEITURA = Set.of(Permissao.PDV_OPERAR, Permissao.RELATORIO_CONSULTAR,
            Permissao.ESTORNO_APROVAR);

    private final Acesso acesso;
    private final DevolucaoService devolucoes;

    public DevolucaoController(Acesso acesso, DevolucaoService devolucoes) {
        this.acesso = acesso;
        this.devolucoes = devolucoes;
    }

    @PostMapping("/devolucoes")
    @Operation(summary = "Devolve itens da venda (parcial ou total) com motivo, destino físico por item (REVENDA volta ao saldo; "
            + "DESCARTE não) e restituição por meio, que deve somar o valor devolvido (proporcional ao item, com desconto). "
            + "Dinheiro sai do numerário do turno; cartão e Pix informam a referência do estorno já confirmado. "
            + "201 na primeira vez; reenvio com a mesma chaveOperacao devolve 200 com o evento original, sem repetir efeitos. "
            + "Venda com fiado: o devolvido abate primeiro o saldo em aberto do título (valorAbatido) e as restituições somam só o "
            + "excedente; o excedente exige a política da loja (409 DEVOLUCAO_FIADO_EXCEDENTE_SEM_POLITICA, sem efeito algum). "
            + "409: DEVOLUCAO_ACIMA_DO_ELEGIVEL, RESTITUICAO_ACIMA_DO_PAGO, SALDO_CAIXA_INSUFICIENTE, TURNO_FECHADO, "
            + "REFERENCIA_RESTITUICAO_JA_REGISTRADA, CHAVE_OPERACAO_REUTILIZADA")
    public ResponseEntity<Devolucao> devolver(@PathVariable UUID lojaId, @PathVariable UUID vendaId,
                                              @Valid @RequestBody DevolucaoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.ESTORNO_APROVAR);
        var itens = r.itens().stream().map(i -> new ItemDevolucao(i.vendaItemId(), i.quantidade(), i.destino())).toList();
        var res = devolucoes.devolver(sessao, vendaId, r.chaveOperacao(), r.turnoId(), r.motivo(), itens, restituicoes(r.restituicoes()));
        return resposta(res);
    }

    @PostMapping("/cancelamento")
    @Operation(summary = "Cancela a venda inteira (devolve tudo o que resta); só vale para venda sem devolução anterior. "
            + "Mesmas regras de restituição, estoque, caixa e reenvio da devolução; `destino` vale para todos os itens "
            + "(padrão REVENDA)")
    public ResponseEntity<Devolucao> cancelar(@PathVariable UUID lojaId, @PathVariable UUID vendaId,
                                              @Valid @RequestBody CancelamentoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.ESTORNO_APROVAR);
        var res = devolucoes.cancelar(sessao, vendaId, r.chaveOperacao(), r.turnoId(), r.motivo(), r.destino(),
                restituicoes(r.restituicoes()));
        return resposta(res);
    }

    @GetMapping("/devolucoes")
    @Operation(summary = "Lista os cancelamentos e devoluções da venda, em ordem")
    public List<Devolucao> listar(@PathVariable UUID lojaId, @PathVariable UUID vendaId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return devolucoes.listar(lojaId, vendaId);
    }

    @GetMapping("/elegibilidade-devolucao")
    @Operation(summary = "Mostra o que ainda pode ser devolvido (por item e por meio de pagamento) e a situação derivada da venda "
            + "(CONCLUIDA, DEVOLVIDA_PARCIAL, DEVOLVIDA, CANCELADA)")
    public Elegibilidade elegibilidade(@PathVariable UUID lojaId, @PathVariable UUID vendaId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return devolucoes.elegibilidade(lojaId, vendaId);
    }

    private static List<Restituicao> restituicoes(List<RestituicaoRequisicao> lista) {
        return lista == null ? List.of()
                : lista.stream().map(x -> new Restituicao(x.meio(), x.valor(), x.referenciaExterna())).toList();
    }

    private static ResponseEntity<Devolucao> resposta(DevolucaoService.ResultadoDevolucao res) {
        return ResponseEntity.status(res.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(res.devolucao());
    }
}
