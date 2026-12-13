package br.com.mercadinho.api.financeiro;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.financeiro.ApuracaoFinanceiraService.Apuracao;
import br.com.mercadinho.api.financeiro.FechamentoService.ClasseDespesa;
import br.com.mercadinho.api.financeiro.FechamentoService.Fechamento;
import br.com.mercadinho.api.financeiro.FechamentoService.Politica;
import br.com.mercadinho.api.financeiro.FechamentoService.ResultadoAjuste;
import br.com.mercadinho.api.financeiro.FechamentoService.ResultadoFechamento;
import br.com.mercadinho.api.financeiro.FechamentoService.Resumo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Fechamento financeiro e margem gerencial (FIN-04). Fechar, ajustar e definir o critério de custo exigem
 * FECHAMENTO_FINANCEIRO; reabrir, FECHAMENTO_REABRIR; classificar despesas, FINANCEIRO_GERENCIAR; consultar,
 * FINANCEIRO_CONSULTAR, RELATORIO_CONSULTAR ou FECHAMENTO_FINANCEIRO. A loja da sessão deve ser a da rota.
 */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}/financeiro")
@Tag(name = "Fechamento financeiro")
public class FechamentoController {

    public record CriterioRequisicao(@NotBlank String criterioCusto) {
    }

    public record ClasseRequisicao(@Size(max = 40) String categoria, @NotBlank String classe) {
    }

    public record FechamentoRequisicao(@NotNull LocalDate de, @NotNull LocalDate ate,
                                       @NotBlank @Size(max = 80) String chaveOperacao,
                                       @NotBlank @Size(max = 300) String justificativa,
                                       boolean aceitarDivergencias) {
    }

    public record ReaberturaRequisicao(@NotBlank @Size(max = 80) String chaveOperacao,
                                       @NotBlank @Size(max = 300) String justificativa) {
    }

    public record AjusteRequisicao(@NotBlank @Size(max = 80) String chaveOperacao, @NotBlank String classe,
                                   @NotNull BigDecimal valor, @NotBlank @Size(max = 120) String descricao,
                                   @NotBlank @Size(max = 300) String justificativa) {
    }

    private static final Set<Permissao> LEITURA = Set.of(Permissao.FINANCEIRO_CONSULTAR, Permissao.RELATORIO_CONSULTAR,
            Permissao.FECHAMENTO_FINANCEIRO);

    private final Acesso acesso;
    private final FechamentoService fechamentos;
    private final ApuracaoFinanceiraService apuracoes;

    public FechamentoController(Acesso acesso, FechamentoService fechamentos, ApuracaoFinanceiraService apuracoes) {
        this.acesso = acesso;
        this.fechamentos = fechamentos;
        this.apuracoes = apuracoes;
    }

    @GetMapping("/politica-custo")
    @Operation(summary = "Critério de custo da mercadoria vendida definido pela loja (nulo até a decisão do responsável)")
    public Politica politica(@PathVariable UUID lojaId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return fechamentos.politica(lojaId);
    }

    @PutMapping("/politica-custo")
    @Operation(summary = "Define o critério de custo (CUSTO_MEDIO ou ULTIMA_COMPRA) usado nas próximas apurações; "
            + "fechamentos já feitos guardam o critério com que foram fechados. Auditado")
    public Politica definirCriterio(@PathVariable UUID lojaId, @Valid @RequestBody CriterioRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.FECHAMENTO_FINANCEIRO);
        return fechamentos.definirCriterio(sessao, r.criterioCusto());
    }

    @GetMapping("/classificacao-despesas")
    @Operation(summary = "Classe (operacional, administrativa, financeira, tributária ou outra) de cada categoria de despesa")
    public List<ClasseDespesa> classes(@PathVariable UUID lojaId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return fechamentos.classes(lojaId);
    }

    @PutMapping("/classificacao-despesas")
    @Operation(summary = "Classifica uma categoria de despesa (categoria vazia vale para a despesa sem categoria). "
            + "Categoria sem classe impede o fechamento do período em que há despesa nela")
    public ClasseDespesa classificar(@PathVariable UUID lojaId, @Valid @RequestBody ClasseRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.FINANCEIRO_GERENCIAR);
        return fechamentos.classificar(sessao, r.categoria(), r.classe());
    }

    @GetMapping("/apuracao")
    @Operation(summary = "Apura o período sem fechar: competência (receita, custo histórico, margem, taxas, perdas, "
            + "despesas) separada do caixa, conferências contra caixa e títulos e pendências. Máximo de 366 dias")
    public Apuracao apuracao(@PathVariable UUID lojaId,
                             @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate de,
                             @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate ate) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return apuracoes.apurar(lojaId, de, ate);
    }

    @PostMapping("/fechamentos")
    @Operation(summary = "Fecha o período (já encerrado) com a fotografia da apuração. Exige justificativa; pendências "
            + "(critério de custo, despesas sem classe, turno aberto) impedem (422); diferenças nas conferências exigem "
            + "aceitarDivergencias (422 sem ele). 201 na primeira vez; reenvio com a mesma chaveOperacao devolve 200")
    public ResponseEntity<Fechamento> fechar(@PathVariable UUID lojaId, @Valid @RequestBody FechamentoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.FECHAMENTO_FINANCEIRO);
        return resposta(fechamentos.fechar(sessao, r.de(), r.ate(), r.chaveOperacao(), r.justificativa(), r.aceitarDivergencias()));
    }

    @GetMapping("/fechamentos")
    @Operation(summary = "Lista os fechamentos, do mais recente ao mais antigo")
    public List<Resumo> listar(@PathVariable UUID lojaId, @RequestParam(defaultValue = "50") int limite,
                               @RequestParam(defaultValue = "0") int deslocamento) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return fechamentos.listar(lojaId, limite, deslocamento);
    }

    @GetMapping("/fechamentos/{fechamentoId}")
    @Operation(summary = "Consulta o fechamento: a fotografia da apuração e os ajustes lançados depois")
    public Fechamento fechamento(@PathVariable UUID lojaId, @PathVariable UUID fechamentoId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return fechamentos.obter(lojaId, fechamentoId);
    }

    @PostMapping("/fechamentos/{fechamentoId}/reabertura")
    @Operation(summary = "Reabre o fechamento mais recente, com justificativa; o período volta a aceitar lançamentos "
            + "diretos e a fotografia permanece. 409 REABRIR_MAIS_RECENTE_PRIMEIRO se há fechamento posterior")
    public ResponseEntity<Fechamento> reabrir(@PathVariable UUID lojaId, @PathVariable UUID fechamentoId,
                                              @Valid @RequestBody ReaberturaRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.FECHAMENTO_REABRIR);
        return resposta(fechamentos.reabrir(sessao, fechamentoId, r.chaveOperacao(), r.justificativa()));
    }

    @PostMapping("/fechamentos/{fechamentoId}/ajustes")
    @Operation(summary = "Lança um ajuste auditado ligado ao fechamento vigente: entra na apuração do dia em que é "
            + "lançado, sem alterar a fotografia do período fechado. Exige justificativa (idempotente pela chaveOperacao)")
    public ResponseEntity<ResultadoAjuste> ajustar(@PathVariable UUID lojaId, @PathVariable UUID fechamentoId,
                                                   @Valid @RequestBody AjusteRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.FECHAMENTO_FINANCEIRO);
        var resultado = fechamentos.ajustar(sessao, fechamentoId, r.chaveOperacao(), r.classe(), r.valor(),
                r.descricao(), r.justificativa());
        return ResponseEntity.status(resultado.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(resultado);
    }

    private static ResponseEntity<Fechamento> resposta(ResultadoFechamento r) {
        return ResponseEntity.status(r.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(r.fechamento());
    }
}
