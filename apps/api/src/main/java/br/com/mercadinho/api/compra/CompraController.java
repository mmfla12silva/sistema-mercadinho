package br.com.mercadinho.api.compra;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.compra.CompraService.ItemEntrega;
import br.com.mercadinho.api.compra.CompraService.ItemPedidoEntrada;
import br.com.mercadinho.api.compra.CompraService.Pedido;
import br.com.mercadinho.api.compra.CompraService.PedidoResumo;
import br.com.mercadinho.api.estoque.EstoqueService;
import br.com.mercadinho.api.estoque.EstoqueService.Recebimento;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Pedidos de compra. Criar, editar e cancelar exigem COMPRA_GERENCIAR; aprovar, COMPRA_APROVAR; receber uma
 * entrega, ESTOQUE_MOVIMENTAR. A loja da sessão deve ser a da rota.
 */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}/compras/pedidos")
@Tag(name = "Compras")
public class CompraController {

    public record ItemPedidoRequisicao(@NotNull UUID produtoId, @NotNull BigDecimal quantidade,
                                       @NotNull BigDecimal custoUnitario) {
    }

    public record PedidoRequisicao(
            @NotNull UUID fornecedorId,
            LocalDate previsaoEntrega,
            @Size(max = 200) String observacao,
            @NotEmpty @Size(max = EstoqueService.MAX_ITENS) List<@Valid @NotNull ItemPedidoRequisicao> itens) {
    }

    public record CancelamentoRequisicao(@NotBlank @Size(max = 200) String motivo) {
    }

    public record ItemEntregaRequisicao(
            @NotNull UUID pedidoItemId,
            @NotNull BigDecimal quantidade,
            @NotNull BigDecimal custoUnitario,
            @Size(max = 40) String lote,
            LocalDate validade,
            @Size(max = 200) String justificativa) {
    }

    public record EntregaRequisicao(
            @NotBlank @Size(max = 80) String chaveOperacao,
            @Size(max = 60) String documentoRef,
            @Size(max = 200) String observacao,
            @NotEmpty @Size(max = EstoqueService.MAX_ITENS) List<@Valid @NotNull ItemEntregaRequisicao> itens) {
    }

    private static final Set<Permissao> LEITURA = Set.of(Permissao.COMPRA_GERENCIAR, Permissao.COMPRA_APROVAR,
            Permissao.ESTOQUE_MOVIMENTAR, Permissao.RELATORIO_CONSULTAR);

    private final Acesso acesso;
    private final CompraService compras;

    public CompraController(Acesso acesso, CompraService compras) {
        this.acesso = acesso;
        this.compras = compras;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Cria um pedido de compra em rascunho (unidade vem do produto; um item por produto)")
    public Pedido criar(@PathVariable UUID lojaId, @Valid @RequestBody PedidoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.COMPRA_GERENCIAR);
        return compras.criar(sessao, r.fornecedorId(), r.previsaoEntrega(), r.observacao(), itens(r));
    }

    @PutMapping("/{pedidoId}")
    @Operation(summary = "Edita um pedido em rascunho (substitui fornecedor, previsão, observação e itens)")
    public Pedido atualizar(@PathVariable UUID lojaId, @PathVariable UUID pedidoId, @Valid @RequestBody PedidoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.COMPRA_GERENCIAR);
        return compras.atualizar(sessao, pedidoId, r.fornecedorId(), r.previsaoEntrega(), r.observacao(), itens(r));
    }

    @PostMapping("/{pedidoId}/aprovar")
    @Operation(summary = "Aprova o pedido em rascunho para entrega")
    public Pedido aprovar(@PathVariable UUID lojaId, @PathVariable UUID pedidoId) {
        var sessao = acesso.exigir(lojaId, Permissao.COMPRA_APROVAR);
        return compras.aprovar(sessao, pedidoId);
    }

    @PostMapping("/{pedidoId}/cancelar")
    @Operation(summary = "Cancela o pedido; com entrega parcial, cancela só o saldo pendente e preserva o histórico")
    public Pedido cancelar(@PathVariable UUID lojaId, @PathVariable UUID pedidoId,
                           @Valid @RequestBody CancelamentoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.COMPRA_GERENCIAR);
        return compras.cancelar(sessao, pedidoId, r.motivo());
    }

    @PostMapping("/{pedidoId}/recebimentos")
    @Operation(summary = "Confirma uma entrega do pedido. 201 na primeira vez; reenvio com a mesma chaveOperacao devolve "
            + "200 com o recebimento original, sem nova entrada. Quantidade acima do saldo pendente ou custo diferente "
            + "do pedido exigem justificativa (422 JUSTIFICATIVA_OBRIGATORIA)")
    public ResponseEntity<Recebimento> receber(@PathVariable UUID lojaId, @PathVariable UUID pedidoId,
                                               @Valid @RequestBody EntregaRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.ESTOQUE_MOVIMENTAR);
        var entregas = r.itens().stream().map(i -> new ItemEntrega(i.pedidoItemId(), i.quantidade(), i.custoUnitario(),
                i.lote(), i.validade(), i.justificativa())).toList();
        var resultado = compras.receber(sessao, pedidoId, r.chaveOperacao(), r.documentoRef(), r.observacao(), entregas);
        return ResponseEntity.status(resultado.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(resultado.recebimento());
    }

    @GetMapping
    @Operation(summary = "Lista pedidos, do mais recente ao mais antigo; filtra por situação e fornecedor")
    public List<PedidoResumo> listar(@PathVariable UUID lojaId, @RequestParam(required = false) String status,
                                     @RequestParam(required = false) UUID fornecedorId,
                                     @RequestParam(defaultValue = "50") int limite,
                                     @RequestParam(defaultValue = "0") int deslocamento) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return compras.listar(lojaId, status, fornecedorId, limite, deslocamento);
    }

    @GetMapping("/{pedidoId}")
    @Operation(summary = "Consulta o pedido com recebido, cancelado e saldo pendente por item e as entregas vinculadas")
    public Pedido pedido(@PathVariable UUID lojaId, @PathVariable UUID pedidoId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return compras.obter(lojaId, pedidoId);
    }

    private static List<ItemPedidoEntrada> itens(PedidoRequisicao r) {
        return r.itens().stream().map(i -> new ItemPedidoEntrada(i.produtoId(), i.quantidade(), i.custoUnitario())).toList();
    }
}
