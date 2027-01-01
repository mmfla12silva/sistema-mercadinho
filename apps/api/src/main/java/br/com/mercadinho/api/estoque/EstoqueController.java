package br.com.mercadinho.api.estoque;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.estoque.EstoqueService.ItemRecebido;
import br.com.mercadinho.api.estoque.EstoqueService.Movimento;
import br.com.mercadinho.api.estoque.EstoqueService.Recebimento;
import br.com.mercadinho.api.estoque.EstoqueService.Saldo;
import br.com.mercadinho.api.estoque.FornecedorService.Fornecedor;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.EnumSet;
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
import org.springframework.web.bind.annotation.RestController;

/**
 * Recebimentos, saldo e movimentos de estoque. Registrar exige ESTOQUE_MOVIMENTAR; consultar também aceita
 * contagem, catálogo, ajuste ou relatório. A loja da sessão deve ser a da rota.
 */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}")
@Tag(name = "Estoque")
public class EstoqueController {

    public record ItemRequisicao(
            @NotNull UUID produtoId,
            @NotNull BigDecimal quantidade,
            @NotNull BigDecimal custoUnitario,
            @Size(max = 40) String lote,
            LocalDate validade,
            UUID embalagemId) {
    }

    public record RecebimentoRequisicao(
            @NotBlank @Size(max = 80) String chaveOperacao,
            UUID fornecedorId,
            @Size(max = 60) String documentoRef,
            @Size(max = 200) String observacao,
            @NotEmpty @Size(max = EstoqueService.MAX_ITENS) List<@Valid @NotNull ItemRequisicao> itens) {
    }

    public record FornecedorRequisicao(@NotBlank @Size(max = 120) String nome, @Size(max = 20) String documento,
                                       @Size(max = 120) String contato, @Size(max = 30) String telefone,
                                       @Size(max = 120) String email, @Size(max = 200) String observacao,
                                       Boolean ativo) {
    }

    private static final Set<Permissao> LEITURA = Set.of(Permissao.ESTOQUE_MOVIMENTAR, Permissao.CONTAGEM_REGISTRAR,
            Permissao.CATALOGO_GERENCIAR, Permissao.AJUSTE_APROVAR, Permissao.RELATORIO_CONSULTAR);
    /** O PDV mostra o saldo no cartão do produto: quem opera o caixa lê o saldo, e nada mais do estoque. */
    private static final Set<Permissao> LEITURA_SALDO = EnumSet.copyOf(LEITURA);

    static {
        LEITURA_SALDO.add(Permissao.PDV_OPERAR);
    }

    private static final Set<Permissao> GESTAO_FORNECEDOR = Set.of(Permissao.ESTOQUE_MOVIMENTAR, Permissao.COMPRA_GERENCIAR);
    private static final Set<Permissao> LEITURA_FORNECEDOR = Set.of(Permissao.ESTOQUE_MOVIMENTAR, Permissao.COMPRA_GERENCIAR,
            Permissao.COMPRA_APROVAR, Permissao.CONTAGEM_REGISTRAR, Permissao.CATALOGO_GERENCIAR, Permissao.AJUSTE_APROVAR,
            Permissao.RELATORIO_CONSULTAR);

    private final Acesso acesso;
    private final EstoqueService estoque;
    private final FornecedorService fornecedores;

    public EstoqueController(Acesso acesso, EstoqueService estoque, FornecedorService fornecedores) {
        this.acesso = acesso;
        this.estoque = estoque;
        this.fornecedores = fornecedores;
    }

    @PostMapping("/estoque/recebimentos")
    @Operation(summary = "Confirma um recebimento. 201 na primeira vez; reenvio com a mesma chaveOperacao devolve "
            + "200 com o recebimento original, sem nova entrada. Item com embalagemId: quantidade e custoUnitario "
            + "são por embalagem e a API converte pelo fator para a unidade de venda")
    public ResponseEntity<Recebimento> receber(@PathVariable UUID lojaId, @Valid @RequestBody RecebimentoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.ESTOQUE_MOVIMENTAR);
        var itens = r.itens().stream()
                .map(i -> new ItemRecebido(i.produtoId(), i.quantidade(), i.custoUnitario(), i.lote(), i.validade(),
                        i.embalagemId(), null))
                .toList();
        var resultado = estoque.receber(sessao, r.chaveOperacao(), r.fornecedorId(), r.documentoRef(), r.observacao(), itens);
        return ResponseEntity.status(resultado.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(resultado.recebimento());
    }

    @GetMapping("/estoque/recebimentos")
    @Operation(summary = "Lista recebimentos confirmados, do mais recente ao mais antigo")
    public List<Recebimento> recebimentos(@PathVariable UUID lojaId, @RequestParam(defaultValue = "50") int limite,
                                          @RequestParam(defaultValue = "0") int deslocamento) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return estoque.listarRecebimentos(lojaId, limite, deslocamento);
    }

    @GetMapping("/estoque/recebimentos/{recebimentoId}")
    @Operation(summary = "Consulta um recebimento com seus itens")
    public Recebimento recebimento(@PathVariable UUID lojaId, @PathVariable UUID recebimentoId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return estoque.obterRecebimento(lojaId, recebimentoId);
    }

    @GetMapping("/estoque/saldos")
    @Operation(summary = "Saldo por produto (por descrição ou SKU); produto sem movimento tem saldo zero")
    public List<Saldo> saldos(@PathVariable UUID lojaId, @RequestParam(required = false) String q,
                              @RequestParam(name = "produtoId", required = false) List<UUID> produtoIds,
                              @RequestParam(defaultValue = "50") int limite, @RequestParam(defaultValue = "0") int deslocamento) {
        acesso.exigirAlguma(lojaId, LEITURA_SALDO);
        return estoque.saldos(lojaId, q, produtoIds, limite, deslocamento);
    }

    @GetMapping("/estoque/saldos/{produtoId}")
    @Operation(summary = "Saldo de um produto")
    public Saldo saldo(@PathVariable UUID lojaId, @PathVariable UUID produtoId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return estoque.saldo(lojaId, produtoId);
    }

    @GetMapping("/estoque/movimentos")
    @Operation(summary = "Movimentos de estoque (razão), opcionalmente de um produto")
    public List<Movimento> movimentos(@PathVariable UUID lojaId, @RequestParam(required = false) UUID produtoId,
                                      @RequestParam(defaultValue = "50") int limite, @RequestParam(defaultValue = "0") int deslocamento) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return estoque.movimentos(lojaId, produtoId, limite, deslocamento);
    }

    @PostMapping("/fornecedores")
    @org.springframework.web.bind.annotation.ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Cadastra fornecedor (nome único na loja)")
    public Fornecedor criarFornecedor(@PathVariable UUID lojaId, @Valid @RequestBody FornecedorRequisicao r) {
        var sessao = acesso.exigirAlguma(lojaId, GESTAO_FORNECEDOR);
        return fornecedores.criar(sessao, dados(r));
    }

    @PutMapping("/fornecedores/{fornecedorId}")
    @Operation(summary = "Altera dados e situação (ativo) do fornecedor; inativo não recebe novos pedidos")
    public Fornecedor atualizarFornecedor(@PathVariable UUID lojaId, @PathVariable UUID fornecedorId,
                                          @Valid @RequestBody FornecedorRequisicao r) {
        var sessao = acesso.exigirAlguma(lojaId, GESTAO_FORNECEDOR);
        return fornecedores.atualizar(sessao, fornecedorId, dados(r), r.ativo() == null || r.ativo());
    }

    @GetMapping("/fornecedores/{fornecedorId}")
    @Operation(summary = "Consulta um fornecedor")
    public Fornecedor fornecedor(@PathVariable UUID lojaId, @PathVariable UUID fornecedorId) {
        acesso.exigirAlguma(lojaId, LEITURA_FORNECEDOR);
        return fornecedores.obter(lojaId, fornecedorId);
    }

    @GetMapping("/fornecedores")
    @Operation(summary = "Lista fornecedores da loja")
    public List<Fornecedor> fornecedores(@PathVariable UUID lojaId, @RequestParam(required = false) String q) {
        acesso.exigirAlguma(lojaId, LEITURA_FORNECEDOR);
        return fornecedores.listar(lojaId, q);
    }

    private static FornecedorService.Dados dados(FornecedorRequisicao r) {
        return new FornecedorService.Dados(r.nome(), r.documento(), r.contato(), r.telefone(), r.email(), r.observacao());
    }
}
