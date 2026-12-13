package br.com.mercadinho.api.financeiro;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.financeiro.ContaPagarService.Conta;
import br.com.mercadinho.api.financeiro.ContaPagarService.ContaResumo;
import br.com.mercadinho.api.financeiro.ContaPagarService.Fluxo;
import br.com.mercadinho.api.financeiro.ContaPagarService.ParcelaEntrada;
import br.com.mercadinho.api.financeiro.ContaPagarService.ResultadoBaixa;
import br.com.mercadinho.api.financeiro.ContaPagarService.ResultadoConta;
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
import org.springframework.format.annotation.DateTimeFormat;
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
 * Contas a pagar e fluxo de caixa (FIN-01). Gerar obrigações e pagar exigem FINANCEIRO_GERENCIAR; estornar uma
 * baixa, ESTORNO_APROVAR; consultar, FINANCEIRO_CONSULTAR ou RELATORIO_CONSULTAR. A loja da sessão deve ser a da rota.
 */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}/financeiro")
@Tag(name = "Financeiro")
public class ContaPagarController {

    public record ParcelaRequisicao(@NotNull LocalDate vencimento, @NotNull BigDecimal valor) {
    }

    public record ObrigacaoCompraRequisicao(
            @NotNull UUID pedidoId,
            @NotBlank @Size(max = 80) String chaveOperacao,
            @Size(max = 120) String descricao,
            @Size(max = 40) String categoria,
            @Size(max = 60) String documentoRef,
            @NotEmpty @Size(max = ContaPagarService.MAX_PARCELAS) List<@Valid @NotNull ParcelaRequisicao> parcelas) {
    }

    public record DespesaRequisicao(
            UUID fornecedorId,
            @NotBlank @Size(max = 80) String chaveOperacao,
            @NotBlank @Size(max = 120) String descricao,
            @Size(max = 40) String categoria,
            @Size(max = 60) String documentoRef,
            LocalDate competencia,
            @NotEmpty @Size(max = ContaPagarService.MAX_PARCELAS) List<@Valid @NotNull ParcelaRequisicao> parcelas) {
    }

    public record PagamentoRequisicao(
            @NotBlank @Size(max = 80) String chaveOperacao,
            @NotNull BigDecimal valor,
            LocalDate dataPagamento,
            @NotBlank @Size(max = 30) String meio,
            @Size(max = 200) String observacao) {
    }

    public record EstornoRequisicao(@NotBlank @Size(max = 80) String chaveOperacao,
                                    @NotBlank @Size(max = 200) String motivo) {
    }

    private static final Set<Permissao> LEITURA = Set.of(Permissao.FINANCEIRO_GERENCIAR, Permissao.FINANCEIRO_CONSULTAR,
            Permissao.RELATORIO_CONSULTAR);

    private final Acesso acesso;
    private final ContaPagarService contas;

    public ContaPagarController(Acesso acesso, ContaPagarService contas) {
        this.acesso = acesso;
        this.contas = contas;
    }

    @PostMapping("/contas-pagar/compras")
    @Operation(summary = "Gera a obrigação de um pedido de compra a prazo, com parcelas e vencimentos. Um pedido gera "
            + "uma única obrigação: 201 na primeira vez; reenvio com a mesma chaveOperacao devolve 200 com a original; "
            + "outra chave para o mesmo pedido é 409 OBRIGACAO_JA_GERADA")
    public ResponseEntity<Conta> gerarDeCompra(@PathVariable UUID lojaId, @Valid @RequestBody ObrigacaoCompraRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.FINANCEIRO_GERENCIAR);
        return resposta(contas.gerarDeCompra(sessao, r.pedidoId(), r.chaveOperacao(), r.descricao(), r.categoria(),
                r.documentoRef(), parcelas(r.parcelas())));
    }

    @PostMapping("/contas-pagar/despesas")
    @Operation(summary = "Gera a obrigação de uma despesa, com parcelas e vencimentos (idempotente pela chaveOperacao)")
    public ResponseEntity<Conta> gerarDespesa(@PathVariable UUID lojaId, @Valid @RequestBody DespesaRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.FINANCEIRO_GERENCIAR);
        return resposta(contas.gerarDespesa(sessao, r.fornecedorId(), r.chaveOperacao(), r.descricao(), r.categoria(),
                r.documentoRef(), r.competencia(), parcelas(r.parcelas())));
    }

    @PostMapping("/contas-pagar/{contaId}/parcelas/{parcelaId}/baixas")
    @Operation(summary = "Registra pagamento parcial ou total de uma parcela. Valor acima do saldo é 422 "
            + "VALOR_ACIMA_DO_SALDO; reenvio com a mesma chaveOperacao devolve 200 sem nova baixa")
    public ResponseEntity<ResultadoBaixa> pagar(@PathVariable UUID lojaId, @PathVariable UUID contaId,
                                                @PathVariable UUID parcelaId, @Valid @RequestBody PagamentoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.FINANCEIRO_GERENCIAR);
        var resultado = contas.pagar(sessao, contaId, parcelaId, r.chaveOperacao(), r.valor(), r.dataPagamento(),
                r.meio(), r.observacao());
        return ResponseEntity.status(resultado.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(resultado);
    }

    @PostMapping("/contas-pagar/{contaId}/baixas/{baixaId}/estornos")
    @Operation(summary = "Estorna um pagamento: recompõe o saldo da parcela e mantém a baixa original. Cada baixa é "
            + "estornada uma vez (409 BAIXA_JA_ESTORNADA)")
    public ResponseEntity<ResultadoBaixa> estornar(@PathVariable UUID lojaId, @PathVariable UUID contaId,
                                                   @PathVariable UUID baixaId, @Valid @RequestBody EstornoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.ESTORNO_APROVAR);
        var resultado = contas.estornar(sessao, contaId, baixaId, r.chaveOperacao(), r.motivo());
        return ResponseEntity.status(resultado.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(resultado);
    }

    @GetMapping("/contas-pagar")
    @Operation(summary = "Lista obrigações, da mais recente à mais antiga; filtra por situação, origem, fornecedor e "
            + "período de vencimento das parcelas")
    public List<ContaResumo> listar(@PathVariable UUID lojaId, @RequestParam(required = false) String situacao,
                                    @RequestParam(required = false) String origem,
                                    @RequestParam(required = false) UUID fornecedorId,
                                    @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate vencimentoDe,
                                    @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate vencimentoAte,
                                    @RequestParam(defaultValue = "50") int limite,
                                    @RequestParam(defaultValue = "0") int deslocamento) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return contas.listar(lojaId, situacao, origem, fornecedorId, vencimentoDe, vencimentoAte, limite, deslocamento);
    }

    @GetMapping("/contas-pagar/{contaId}")
    @Operation(summary = "Consulta a obrigação com parcelas, saldo, atraso e todas as baixas e estornos")
    public Conta conta(@PathVariable UUID lojaId, @PathVariable UUID contaId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return contas.obter(lojaId, contaId);
    }

    @GetMapping("/fluxo-caixa")
    @Operation(summary = "Fluxo de saídas por dia, separando o realizado (pagamentos menos estornos) do previsto "
            + "(saldo em aberto por vencimento). Padrão: de hoje a 30 dias; máximo de 366 dias")
    public Fluxo fluxo(@PathVariable UUID lojaId,
                       @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate de,
                       @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate ate) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return contas.fluxo(lojaId, de, ate);
    }

    private static ResponseEntity<Conta> resposta(ResultadoConta r) {
        return ResponseEntity.status(r.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(r.conta());
    }

    private static List<ParcelaEntrada> parcelas(List<ParcelaRequisicao> lista) {
        return lista.stream().map(p -> new ParcelaEntrada(p.vencimento(), p.valor())).toList();
    }
}
