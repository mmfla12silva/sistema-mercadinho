package br.com.mercadinho.api.financeiro;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.financeiro.ContaReceberService.Comprovante;
import br.com.mercadinho.api.financeiro.ContaReceberService.Conta;
import br.com.mercadinho.api.financeiro.ContaReceberService.ContaResumo;
import br.com.mercadinho.api.financeiro.ContaReceberService.Faixas;
import br.com.mercadinho.api.financeiro.ContaReceberService.ParcelaEntrada;
import br.com.mercadinho.api.financeiro.ContaReceberService.Projecao;
import br.com.mercadinho.api.financeiro.ContaReceberService.ResultadoBaixa;
import br.com.mercadinho.api.financeiro.ContaReceberService.ResultadoConta;
import br.com.mercadinho.api.financeiro.ContaReceberService.ResultadoDivergencia;
import br.com.mercadinho.api.financeiro.ContaReceberService.SituacaoFiado;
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
 * Contas a receber e agenda de liquidação (FIN-03). Gerar título de cartão ou Pix e registrar divergência exigem
 * FINANCEIRO_GERENCIAR; o título de fiado, PDV_OPERAR ou FINANCEIRO_GERENCIAR; receber (baixa), RECEBIVEL_RECEBER ou
 * FINANCEIRO_GERENCIAR; estornar, ESTORNO_APROVAR; consultar, qualquer dessas ou FINANCEIRO_CONSULTAR e
 * RELATORIO_CONSULTAR. A loja da sessão deve ser a da rota.
 */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}/financeiro")
@Tag(name = "Financeiro - contas a receber")
public class ContaReceberController {

    public record ParcelaRequisicao(@NotNull LocalDate vencimento, @NotNull BigDecimal valorBruto, BigDecimal taxa) {
    }

    public record TituloPagamentoRequisicao(
            @NotNull UUID pagamentoId,
            @NotBlank @Size(max = 80) String chaveOperacao,
            @NotBlank @Size(max = 40) String intermediario,
            boolean liquidado,
            LocalDate dataLiquidacao,
            @NotEmpty @Size(max = ContaReceberService.MAX_PARCELAS_CREDITO) List<@Valid @NotNull ParcelaRequisicao> parcelas) {
    }

    public record FiadoRequisicao(
            @NotNull UUID vendaId,
            @NotNull UUID clienteId,
            @NotBlank @Size(max = 80) String chaveOperacao,
            @NotNull BigDecimal valor,
            Integer prazoDias) {
    }

    public record RecebimentoRequisicao(
            @NotBlank @Size(max = 80) String chaveOperacao,
            @NotNull BigDecimal valor,
            LocalDate dataRecebimento,
            @NotBlank @Size(max = 15) String meio,
            @Size(max = 80) String referenciaExterna,
            UUID turnoId,
            UUID conciliacaoTransacaoId,
            @Size(max = 200) String observacao) {
    }

    public record EstornoRequisicao(@NotBlank @Size(max = 80) String chaveOperacao,
                                    @NotBlank @Size(max = 200) String motivo,
                                    UUID turnoId) {
    }

    public record DivergenciaRequisicao(@NotBlank @Size(max = 80) String chaveOperacao,
                                        @NotNull BigDecimal valorRecebido,
                                        @NotBlank @Size(max = 200) String motivo,
                                        UUID conciliacaoTransacaoId) {
    }

    public record ResolucaoRequisicao(@NotBlank @Size(max = 200) String resolucao) {
    }

    private static final Set<Permissao> GERAR_FIADO = Set.of(Permissao.PDV_OPERAR, Permissao.FINANCEIRO_GERENCIAR);
    private static final Set<Permissao> RECEBER = Set.of(Permissao.RECEBIVEL_RECEBER, Permissao.FINANCEIRO_GERENCIAR);
    private static final Set<Permissao> LEITURA = Set.of(Permissao.FINANCEIRO_GERENCIAR, Permissao.FINANCEIRO_CONSULTAR,
            Permissao.RELATORIO_CONSULTAR, Permissao.RECEBIVEL_RECEBER);
    private static final Set<Permissao> LEITURA_FIADO = Set.of(Permissao.FINANCEIRO_GERENCIAR, Permissao.FINANCEIRO_CONSULTAR,
            Permissao.RELATORIO_CONSULTAR, Permissao.RECEBIVEL_RECEBER, Permissao.PDV_OPERAR);
    private static final Set<Permissao> PROJECAO = Set.of(Permissao.FINANCEIRO_GERENCIAR, Permissao.FINANCEIRO_CONSULTAR,
            Permissao.RELATORIO_CONSULTAR);

    private final Acesso acesso;
    private final ContaReceberService contas;

    public ContaReceberController(Acesso acesso, ContaReceberService contas) {
        this.acesso = acesso;
        this.contas = contas;
    }

    @PostMapping("/contas-receber/pagamentos")
    @Operation(summary = "Gera o título de um pagamento de cartão ou Pix da venda, com a agenda de parcelas (bruto, taxa "
            + "e líquido). Um pagamento gera um único título: 201 na primeira vez; reenvio com a mesma chaveOperacao devolve "
            + "200 com o original; outra chave para o mesmo pagamento é 409 TITULO_JA_GERADO. Com liquidado=true a venda à "
            + "vista já liquidada fica registrada sem saldo em aberto. Dinheiro não gera título (422)")
    public ResponseEntity<Conta> gerarDePagamento(@PathVariable UUID lojaId, @Valid @RequestBody TituloPagamentoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.FINANCEIRO_GERENCIAR);
        return resposta(contas.gerarDePagamento(sessao, r.pagamentoId(), r.chaveOperacao(), r.intermediario(), r.liquidado(),
                r.dataLiquidacao(), parcelas(r.parcelas())));
    }

    @PostMapping("/contas-receber/fiado")
    @Operation(summary = "Gera o título de fiado da venda, ligado ao cliente, com vencimento de 15 ou 30 dias (padrão da "
            + "loja). Cliente com saldo de fiado em aberto é bloqueado (409 CLIENTE_BLOQUEADO_FIADO); reenvio com a mesma "
            + "chaveOperacao não duplica o título")
    public ResponseEntity<Conta> gerarFiado(@PathVariable UUID lojaId, @Valid @RequestBody FiadoRequisicao r) {
        var sessao = acesso.exigirAlguma(lojaId, GERAR_FIADO);
        return resposta(contas.gerarFiado(sessao, r.vendaId(), r.clienteId(), r.chaveOperacao(), r.valor(), r.prazoDias()));
    }

    @PostMapping("/contas-receber/{contaId}/parcelas/{parcelaId}/baixas")
    @Operation(summary = "Registra recebimento parcial ou total de uma parcela, com comprovante numerado. Dinheiro entra no "
            + "numerário do turno informado (do operador da sessão), sem gerar venda nem baixa de estoque; Pix e cartão "
            + "exigem a referência externa. Valor acima do saldo é 422 VALOR_ACIMA_DO_SALDO; reenvio com a mesma "
            + "chaveOperacao devolve 200 sem nova baixa. conciliacaoTransacaoId confirma o recebimento por uma transação "
            + "já conciliada (FIN-02)")
    public ResponseEntity<ResultadoBaixa> receber(@PathVariable UUID lojaId, @PathVariable UUID contaId,
                                                  @PathVariable UUID parcelaId, @Valid @RequestBody RecebimentoRequisicao r) {
        var sessao = acesso.exigirAlguma(lojaId, RECEBER);
        var resultado = contas.receber(sessao, contaId, parcelaId, r.chaveOperacao(), r.valor(), r.dataRecebimento(), r.meio(),
                r.referenciaExterna(), r.turnoId(), r.conciliacaoTransacaoId(), r.observacao());
        return ResponseEntity.status(resultado.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(resultado);
    }

    @PostMapping("/contas-receber/{contaId}/baixas/{baixaId}/estornos")
    @Operation(summary = "Estorna um recebimento: recompõe o saldo da parcela e mantém a baixa original. Cada baixa é "
            + "estornada uma vez (409 BAIXA_JA_ESTORNADA). Recebimento em dinheiro exige o turno de onde o valor sai. No "
            + "fiado, reabre o saldo e restabelece o bloqueio")
    public ResponseEntity<ResultadoBaixa> estornar(@PathVariable UUID lojaId, @PathVariable UUID contaId,
                                                   @PathVariable UUID baixaId, @Valid @RequestBody EstornoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.ESTORNO_APROVAR);
        var resultado = contas.estornar(sessao, contaId, baixaId, r.chaveOperacao(), r.motivo(), r.turnoId());
        return ResponseEntity.status(resultado.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(resultado);
    }

    @PostMapping("/contas-receber/{contaId}/parcelas/{parcelaId}/divergencias")
    @Operation(summary = "Registra a divergência de liquidação de uma parcela (esperado = saldo em aberto contra o valor "
            + "recebido). Não altera o saldo; fica aberta até ser resolvida")
    public ResponseEntity<ResultadoDivergencia> divergencia(@PathVariable UUID lojaId, @PathVariable UUID contaId,
                                                            @PathVariable UUID parcelaId,
                                                            @Valid @RequestBody DivergenciaRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.FINANCEIRO_GERENCIAR);
        var resultado = contas.registrarDivergencia(sessao, contaId, parcelaId, r.chaveOperacao(), r.valorRecebido(),
                r.motivo(), r.conciliacaoTransacaoId());
        return ResponseEntity.status(resultado.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(resultado);
    }

    @PostMapping("/contas-receber/{contaId}/divergencias/{divergenciaId}/resolucao")
    @Operation(summary = "Encerra uma divergência aberta com a decisão tomada")
    public ResultadoDivergencia resolver(@PathVariable UUID lojaId, @PathVariable UUID contaId,
                                         @PathVariable UUID divergenciaId, @Valid @RequestBody ResolucaoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.FINANCEIRO_GERENCIAR);
        return contas.resolverDivergencia(sessao, contaId, divergenciaId, r.resolucao());
    }

    @GetMapping("/contas-receber")
    @Operation(summary = "Lista títulos, do mais recente ao mais antigo; filtra por situação, origem (CARTAO, PIX, FIADO), "
            + "cliente, venda e período de vencimento das parcelas")
    public List<ContaResumo> listar(@PathVariable UUID lojaId, @RequestParam(required = false) String situacao,
                                    @RequestParam(required = false) String origem,
                                    @RequestParam(required = false) UUID clienteId,
                                    @RequestParam(required = false) UUID vendaId,
                                    @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate vencimentoDe,
                                    @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate vencimentoAte,
                                    @RequestParam(defaultValue = "50") int limite,
                                    @RequestParam(defaultValue = "0") int deslocamento) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return contas.listar(lojaId, situacao, origem, clienteId, vendaId, vencimentoDe, vencimentoAte, limite, deslocamento);
    }

    @GetMapping("/contas-receber/faixas-atraso")
    @Operation(summary = "Saldo a receber por faixa de atraso (a vencer, 1 a 30, 31 a 60, 61 a 90 e acima de 90 dias)")
    public Faixas faixas(@PathVariable UUID lojaId, @RequestParam(required = false) String origem,
                         @RequestParam(required = false) UUID clienteId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return contas.faixasDeAtraso(lojaId, origem, clienteId);
    }

    @GetMapping("/contas-receber/{contaId}")
    @Operation(summary = "Consulta o título com parcelas (bruto, taxa, líquido, saldo e atraso), baixas, estornos e divergências")
    public Conta conta(@PathVariable UUID lojaId, @PathVariable UUID contaId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return contas.obter(lojaId, contaId);
    }

    @GetMapping("/contas-receber/{contaId}/baixas/{baixaId}/comprovante")
    @Operation(summary = "Comprovante numerado de um recebimento ou estorno")
    public Comprovante comprovante(@PathVariable UUID lojaId, @PathVariable UUID contaId, @PathVariable UUID baixaId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return contas.comprovante(lojaId, contaId, baixaId);
    }

    @GetMapping("/fiado/clientes/{clienteId}")
    @Operation(summary = "Situação do fiado do cliente: saldo em aberto, vencido e se está bloqueado para nova venda a prazo")
    public SituacaoFiado fiadoDoCliente(@PathVariable UUID lojaId, @PathVariable UUID clienteId) {
        acesso.exigirAlguma(lojaId, LEITURA_FIADO);
        return contas.situacaoFiado(lojaId, clienteId);
    }

    @GetMapping("/projecao-caixa")
    @Operation(summary = "Projeção de caixa por dia: entradas (recebimentos de títulos, realizado e previsto por vencimento) "
            + "contra as saídas das contas a pagar. Padrão: de hoje a 30 dias; máximo de 366 dias")
    public Projecao projecao(@PathVariable UUID lojaId,
                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate de,
                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate ate) {
        acesso.exigirAlguma(lojaId, PROJECAO);
        return contas.projecao(lojaId, de, ate);
    }

    private static ResponseEntity<Conta> resposta(ResultadoConta r) {
        return ResponseEntity.status(r.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(r.conta());
    }

    private static List<ParcelaEntrada> parcelas(List<ParcelaRequisicao> lista) {
        return lista.stream().map(p -> new ParcelaEntrada(p.vencimento(), p.valorBruto(), p.taxa())).toList();
    }
}
