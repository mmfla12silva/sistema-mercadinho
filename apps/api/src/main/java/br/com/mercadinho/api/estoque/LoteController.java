package br.com.mercadinho.api.estoque;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.estoque.LoteService.Lote;
import br.com.mercadinho.api.estoque.LoteService.MovimentoLote;
import br.com.mercadinho.api.estoque.LoteService.Perda;
import br.com.mercadinho.api.estoque.LoteService.PoliticaProduto;
import br.com.mercadinho.api.estoque.LoteService.PoliticaValidade;
import br.com.mercadinho.api.estoque.LoteService.SugestaoSaida;
import br.com.mercadinho.api.estoque.ReposicaoService.Alertas;
import br.com.mercadinho.api.estoque.ReposicaoService.Simulacao;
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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Lotes, validade, perdas e reposição (EST-03). Registrar perda e definir a política do produto exigem
 * ESTOQUE_MOVIMENTAR (a do produto também aceita CATALOGO_GERENCIAR); a política de validade da loja exige
 * LOJA_CONFIGURAR. Consultar aceita as mesmas permissões do estoque. A loja da sessão deve ser a da rota.
 */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}/estoque")
@Tag(name = "Estoque: validade, perdas e reposição")
public class LoteController {

    public record PerdaRequisicao(
            @NotBlank @Size(max = 80) String chaveOperacao,
            @NotNull UUID produtoId,
            UUID loteId,
            @NotNull BigDecimal quantidade,
            @NotBlank @Size(max = 12) String motivo,
            @Size(max = 200) String observacao) {
    }

    public record PoliticaProdutoRequisicao(@NotNull BigDecimal estoqueMinimo, @NotNull Boolean controlaValidade) {
    }

    public record PoliticaValidadeRequisicao(@NotNull Boolean bloquearVencido, @NotNull Integer diasAlerta) {
    }

    private static final Set<Permissao> LEITURA = Set.of(Permissao.ESTOQUE_MOVIMENTAR, Permissao.CONTAGEM_REGISTRAR,
            Permissao.CATALOGO_GERENCIAR, Permissao.AJUSTE_APROVAR, Permissao.RELATORIO_CONSULTAR);
    private static final Set<Permissao> POLITICA_PRODUTO = Set.of(Permissao.ESTOQUE_MOVIMENTAR, Permissao.CATALOGO_GERENCIAR);

    private final Acesso acesso;
    private final LoteService lotes;
    private final ReposicaoService reposicao;

    public LoteController(Acesso acesso, LoteService lotes, ReposicaoService reposicao) {
        this.acesso = acesso;
        this.lotes = lotes;
        this.reposicao = reposicao;
    }

    // ---------- lotes ----------

    @GetMapping("/lotes")
    @Operation(summary = "Lotes em ordem de primeiro vencimento; por padrão só os com saldo. Filtra por produto")
    public List<Lote> lotes(@PathVariable UUID lojaId, @RequestParam(required = false) UUID produtoId,
                            @RequestParam(defaultValue = "false") boolean incluirZerados,
                            @RequestParam(defaultValue = "50") int limite, @RequestParam(defaultValue = "0") int deslocamento) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return lotes.lotes(lojaId, produtoId, incluirZerados, limite, deslocamento);
    }

    @GetMapping("/lotes/{loteId}")
    @Operation(summary = "Consulta um lote: saldo, validade e situação (VALIDO, A_VENCER, VENCIDO, SEM_VALIDADE)")
    public Lote lote(@PathVariable UUID lojaId, @PathVariable UUID loteId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return lotes.lote(lojaId, loteId);
    }

    @GetMapping("/lotes/{loteId}/movimentos")
    @Operation(summary = "Razão do lote: recebimento, venda, devolução, perda e ajuste que o alteraram")
    public List<MovimentoLote> movimentosDoLote(@PathVariable UUID lojaId, @PathVariable UUID loteId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return lotes.movimentosDoLote(lojaId, loteId);
    }

    @GetMapping("/produtos/{produtoId}/saida-sugerida")
    @Operation(summary = "Sugere de quais lotes tirar a quantidade, pelo primeiro vencimento e sem os vencidos "
            + "quando a política da loja bloqueia")
    public SugestaoSaida saidaSugerida(@PathVariable UUID lojaId, @PathVariable UUID produtoId,
                                       @RequestParam BigDecimal quantidade) {
        acesso.exigirAlguma(lojaId, Set.of(Permissao.ESTOQUE_MOVIMENTAR, Permissao.PDV_OPERAR, Permissao.CONTAGEM_REGISTRAR,
                Permissao.CATALOGO_GERENCIAR, Permissao.AJUSTE_APROVAR, Permissao.RELATORIO_CONSULTAR));
        return lotes.sugerirSaida(lojaId, produtoId, quantidade);
    }

    // ---------- perdas ----------

    @PostMapping("/perdas")
    @Operation(summary = "Registra uma perda (descarte). 201 na primeira vez; reenvio com a mesma chaveOperacao devolve "
            + "200 com a perda original, sem nova baixa")
    public ResponseEntity<Perda> registrarPerda(@PathVariable UUID lojaId, @Valid @RequestBody PerdaRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.ESTOQUE_MOVIMENTAR);
        var resultado = lotes.registrarPerda(sessao, r.chaveOperacao(), r.produtoId(), r.loteId(), r.quantidade(),
                r.motivo(), r.observacao());
        return ResponseEntity.status(resultado.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(resultado.perda());
    }

    @GetMapping("/perdas")
    @Operation(summary = "Lista perdas registradas, da mais recente à mais antiga")
    public List<Perda> perdas(@PathVariable UUID lojaId, @RequestParam(required = false) UUID produtoId,
                              @RequestParam(defaultValue = "50") int limite, @RequestParam(defaultValue = "0") int deslocamento) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return lotes.listarPerdas(lojaId, produtoId, limite, deslocamento);
    }

    @GetMapping("/perdas/{perdaId}")
    @Operation(summary = "Consulta uma perda")
    public Perda perda(@PathVariable UUID lojaId, @PathVariable UUID perdaId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return lotes.obterPerda(lojaId, perdaId);
    }

    // ---------- política ----------

    @GetMapping("/produtos/{produtoId}/politica")
    @Operation(summary = "Estoque mínimo do produto e se ele exige validade no recebimento")
    public PoliticaProduto politicaProduto(@PathVariable UUID lojaId, @PathVariable UUID produtoId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return lotes.politicaProduto(lojaId, produtoId);
    }

    @PutMapping("/produtos/{produtoId}/politica")
    @Operation(summary = "Define o estoque mínimo do produto e se ele exige validade no recebimento")
    public PoliticaProduto definirPoliticaProduto(@PathVariable UUID lojaId, @PathVariable UUID produtoId,
                                                  @Valid @RequestBody PoliticaProdutoRequisicao r) {
        var sessao = acesso.exigirAlguma(lojaId, POLITICA_PRODUTO);
        return lotes.definirPoliticaProduto(sessao, produtoId, r.estoqueMinimo(), r.controlaValidade());
    }

    @GetMapping("/politica-validade")
    @Operation(summary = "Política da loja para lote vencido (bloqueio na venda) e dias de alerta")
    public PoliticaValidade politicaValidade(@PathVariable UUID lojaId) {
        acesso.exigirAlguma(lojaId, Set.of(Permissao.ESTOQUE_MOVIMENTAR, Permissao.CONTAGEM_REGISTRAR,
                Permissao.CATALOGO_GERENCIAR, Permissao.AJUSTE_APROVAR, Permissao.RELATORIO_CONSULTAR,
                Permissao.LOJA_CONFIGURAR, Permissao.PDV_OPERAR));
        return lotes.politica(lojaId);
    }

    @PutMapping("/politica-validade")
    @Operation(summary = "Define se a venda bloqueia lote vencido e quantos dias antes o alerta de vencimento começa")
    public PoliticaValidade definirPoliticaValidade(@PathVariable UUID lojaId,
                                                    @Valid @RequestBody PoliticaValidadeRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.LOJA_CONFIGURAR);
        return lotes.definirPolitica(sessao, r.bloquearVencido(), r.diasAlerta());
    }

    // ---------- alertas e simulação ----------

    @GetMapping("/alertas")
    @Operation(summary = "Lotes vencidos e a vencer (dentro do alerta da loja, ou de `dias`) e produtos abaixo do mínimo")
    public Alertas alertas(@PathVariable UUID lojaId, @RequestParam(required = false) Integer dias) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return reposicao.alertas(lojaId, dias);
    }

    @GetMapping("/simulacao")
    @Operation(summary = "Simula o estoque à frente no ritmo de venda recente: lotes que vencem sem vender, produtos "
            + "que faltam ou ficam abaixo do mínimo e a compra sugerida. Só consulta; nada é gravado")
    public Simulacao simulacao(@PathVariable UUID lojaId, @RequestParam(defaultValue = "30") int horizonteDias,
                               @RequestParam(defaultValue = "30") int janelaConsumoDias) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return reposicao.simular(lojaId, horizonteDias, janelaConsumoDias);
    }
}
