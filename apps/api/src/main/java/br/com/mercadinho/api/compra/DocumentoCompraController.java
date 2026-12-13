package br.com.mercadinho.api.compra;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.compra.DevolucaoFornecedorService.Devolucao;
import br.com.mercadinho.api.compra.DevolucaoFornecedorService.ItemDevolucaoEntrada;
import br.com.mercadinho.api.compra.DevolucaoFornecedorService.SaldoCredito;
import br.com.mercadinho.api.compra.DocumentoCompraService.Documento;
import br.com.mercadinho.api.compra.DocumentoCompraService.DocumentoResumo;
import br.com.mercadinho.api.compra.DocumentoCompraService.ItemConferencia;
import br.com.mercadinho.api.compra.DocumentoCompraService.ItemDocumentoEntrada;
import br.com.mercadinho.api.estoque.EstoqueService;
import br.com.mercadinho.api.financeiro.ContaPagarService.Conta;
import br.com.mercadinho.api.financeiro.ContaPagarService.ParcelaEntrada;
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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Documentos de compra, conferência da entrega, obrigação a pagar do documento e devolução ao fornecedor (COM-02).
 * Registrar o documento exige COMPRA_GERENCIAR; conferir a entrega, ESTOQUE_MOVIMENTAR; gerar a obrigação,
 * FINANCEIRO_GERENCIAR; devolver, COMPRA_GERENCIAR e ESTOQUE_MOVIMENTAR. A loja da sessão deve ser a da rota.
 */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}")
@Tag(name = "Compras")
public class DocumentoCompraController {

    public record ItemDocumentoRequisicao(@NotNull UUID produtoId, @NotNull BigDecimal quantidade,
                                          @NotNull BigDecimal custoUnitario) {
    }

    public record DocumentoRequisicao(
            @NotNull UUID fornecedorId,
            @NotBlank @Size(max = 30) String numero,
            @Size(max = 10) String serie,
            @Size(max = 44) String chaveAcesso,
            @NotNull LocalDate emissao,
            @NotNull BigDecimal valorTotal,
            UUID pedidoId,
            @Size(max = 200) String observacao,
            @NotEmpty @Size(max = EstoqueService.MAX_ITENS) List<@Valid @NotNull ItemDocumentoRequisicao> itens) {
    }

    public record ItemConferenciaRequisicao(
            @NotNull UUID documentoItemId,
            @NotNull BigDecimal quantidadeEntregue,
            @Size(max = 40) String lote,
            LocalDate validade,
            @Size(max = 200) String justificativa) {
    }

    public record ConferenciaRequisicao(
            @Size(max = 200) String observacao,
            @Size(max = 200) String justificativaTotal,
            @NotEmpty @Size(max = EstoqueService.MAX_ITENS) List<@Valid @NotNull ItemConferenciaRequisicao> itens) {
    }

    public record ParcelaRequisicao(@NotNull LocalDate vencimento, @NotNull BigDecimal valor) {
    }

    public record ObrigacaoRequisicao(
            @Size(max = 40) String categoria,
            @NotEmpty @Size(max = 60) List<@Valid @NotNull ParcelaRequisicao> parcelas) {
    }

    public record ItemDevolucaoRequisicao(@NotNull UUID documentoItemId, @NotNull BigDecimal quantidade) {
    }

    public record DevolucaoRequisicao(
            @NotBlank @Size(max = 80) String chaveOperacao,
            @NotNull UUID documentoId,
            @NotBlank String motivo,
            @Size(max = 200) String observacao,
            @NotEmpty @Size(max = EstoqueService.MAX_ITENS) List<@Valid @NotNull ItemDevolucaoRequisicao> itens) {
    }

    private static final Set<Permissao> LEITURA = Set.of(Permissao.COMPRA_GERENCIAR, Permissao.COMPRA_APROVAR,
            Permissao.ESTOQUE_MOVIMENTAR, Permissao.FINANCEIRO_CONSULTAR, Permissao.RELATORIO_CONSULTAR);

    private final Acesso acesso;
    private final DocumentoCompraService documentos;
    private final DevolucaoFornecedorService devolucoes;

    public DocumentoCompraController(Acesso acesso, DocumentoCompraService documentos,
                                     DevolucaoFornecedorService devolucoes) {
        this.acesso = acesso;
        this.documentos = documentos;
        this.devolucoes = devolucoes;
    }

    // ---------- documento ----------

    @PostMapping("/compras/documentos")
    @Operation(summary = "Registra o documento do fornecedor (entrada manual). 201 na primeira vez; o mesmo documento "
            + "(fornecedor, número e série, ou chave de acesso) com o mesmo conteúdo responde 200 com o original, sem "
            + "duplicar; com outro conteúdo, 409 DOCUMENTO_DUPLICADO")
    public ResponseEntity<Documento> registrar(@PathVariable UUID lojaId, @Valid @RequestBody DocumentoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.COMPRA_GERENCIAR);
        var itens = r.itens().stream().map(i -> new ItemDocumentoEntrada(i.produtoId(), i.quantidade(),
                i.custoUnitario())).toList();
        var res = documentos.registrar(sessao, r.fornecedorId(), r.numero(), r.serie(), r.chaveAcesso(), r.emissao(),
                r.valorTotal(), r.pedidoId(), r.observacao(), itens);
        return ResponseEntity.status(res.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(res.documento());
    }

    @PostMapping("/compras/documentos/{documentoId}/conferencia")
    @Operation(summary = "Confere pedido, documento e entrega física: grava as divergências (com justificativa) e lança "
            + "a entrada de estoque, uma única vez por documento. 201 na primeira vez; a mesma conferência repetida "
            + "responde 200 com o original; outra conferência é 409 DOCUMENTO_JA_CONFERIDO. Divergência sem "
            + "justificativa é 422 JUSTIFICATIVA_OBRIGATORIA")
    public ResponseEntity<Documento> conferir(@PathVariable UUID lojaId, @PathVariable UUID documentoId,
                                              @Valid @RequestBody ConferenciaRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.ESTOQUE_MOVIMENTAR);
        var itens = r.itens().stream().map(i -> new ItemConferencia(i.documentoItemId(), i.quantidadeEntregue(),
                i.lote(), i.validade(), i.justificativa())).toList();
        var res = documentos.conferir(sessao, documentoId, r.observacao(), r.justificativaTotal(), itens);
        return ResponseEntity.status(res.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(res.documento());
    }

    @PostMapping("/compras/documentos/{documentoId}/obrigacao")
    @Operation(summary = "Gera a obrigação a pagar do documento conferido, uma única vez. A soma das parcelas deve ser "
            + "o total do documento; repetir a mesma divisão responde 200 com a obrigação original")
    public ResponseEntity<Conta> gerarObrigacao(@PathVariable UUID lojaId, @PathVariable UUID documentoId,
                                                @Valid @RequestBody ObrigacaoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.FINANCEIRO_GERENCIAR);
        var parcelas = r.parcelas().stream().map(p -> new ParcelaEntrada(p.vencimento(), p.valor())).toList();
        var res = documentos.gerarObrigacao(sessao, documentoId, r.categoria(), parcelas);
        return ResponseEntity.status(res.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(res.conta());
    }

    @GetMapping("/compras/documentos")
    @Operation(summary = "Lista documentos de compra; filtra por situação, fornecedor e presença de divergência")
    public List<DocumentoResumo> listar(@PathVariable UUID lojaId, @RequestParam(required = false) String status,
                                        @RequestParam(required = false) UUID fornecedorId,
                                        @RequestParam(required = false) Boolean comDivergencia,
                                        @RequestParam(defaultValue = "50") int limite,
                                        @RequestParam(defaultValue = "0") int deslocamento) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return documentos.listar(lojaId, status, fornecedorId, comDivergencia, limite, deslocamento);
    }

    @GetMapping("/compras/documentos/{documentoId}")
    @Operation(summary = "Consulta o documento com itens, entregue e devolvido por item e divergências justificadas")
    public Documento documento(@PathVariable UUID lojaId, @PathVariable UUID documentoId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return documentos.obter(lojaId, documentoId);
    }

    // ---------- devolução ao fornecedor ----------

    @PostMapping("/compras/devolucoes")
    @Operation(summary = "Devolve mercadoria ao fornecedor a partir de um documento conferido: baixa o estoque e lança o "
            + "crédito com o fornecedor numa única transação. 201 na primeira vez; reenvio com a mesma chaveOperacao "
            + "responde 200 com a devolução original, sem novo ajuste. Acima do entregue ainda não devolvido: 422")
    public ResponseEntity<Devolucao> devolver(@PathVariable UUID lojaId, @Valid @RequestBody DevolucaoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.COMPRA_GERENCIAR);
        acesso.exigir(lojaId, Permissao.ESTOQUE_MOVIMENTAR);
        var itens = r.itens().stream().map(i -> new ItemDevolucaoEntrada(i.documentoItemId(), i.quantidade())).toList();
        var res = devolucoes.devolver(sessao, r.chaveOperacao(), r.documentoId(), r.motivo(), r.observacao(), itens);
        return ResponseEntity.status(res.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(res.devolucao());
    }

    @GetMapping("/compras/devolucoes")
    @Operation(summary = "Lista devoluções ao fornecedor; filtra por documento e fornecedor")
    public List<Devolucao> listarDevolucoes(@PathVariable UUID lojaId, @RequestParam(required = false) UUID documentoId,
                                            @RequestParam(required = false) UUID fornecedorId,
                                            @RequestParam(defaultValue = "50") int limite,
                                            @RequestParam(defaultValue = "0") int deslocamento) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return devolucoes.listar(lojaId, documentoId, fornecedorId, limite, deslocamento);
    }

    @GetMapping("/compras/devolucoes/{devolucaoId}")
    @Operation(summary = "Consulta a devolução com itens, valor, documento de origem e o crédito lançado")
    public Devolucao devolucao(@PathVariable UUID lojaId, @PathVariable UUID devolucaoId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return devolucoes.obter(lojaId, devolucaoId);
    }

    @GetMapping("/fornecedores/{fornecedorId}/creditos")
    @Operation(summary = "Créditos lançados com o fornecedor por devoluções e o saldo")
    public SaldoCredito creditos(@PathVariable UUID lojaId, @PathVariable UUID fornecedorId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return devolucoes.creditos(lojaId, fornecedorId);
    }
}
