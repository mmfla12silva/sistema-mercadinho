package br.com.mercadinho.api.migracao;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.migracao.SaldoAberturaService.Analise;
import br.com.mercadinho.api.migracao.SaldoAberturaService.Carga;
import br.com.mercadinho.api.migracao.SaldoAberturaService.Controles;
import br.com.mercadinho.api.migracao.SaldoAberturaService.ItemCarga;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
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
 * Migração dos saldos financeiros de abertura (MIG-02). Simular e importar exigem FINANCEIRO_GERENCIAR (cria títulos
 * a receber e a pagar); consultar aceita FINANCEIRO_CONSULTAR ou FINANCEIRO_GERENCIAR.
 */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}/migracao/saldos-abertura")
@Tag(name = "Migração")
public class SaldoAberturaController {

    private static final int MAX_CSV = 4_000_000;
    private static final Set<Permissao> LEITURA = Set.of(Permissao.FINANCEIRO_GERENCIAR, Permissao.FINANCEIRO_CONSULTAR);

    public record SimulacaoRequisicao(
            @NotNull LocalDate dataCorte,
            @NotBlank @Size(max = MAX_CSV) String csv,
            Map<String, String> mapeamento,
            BigDecimal totalControleReceber,
            BigDecimal totalControlePagar,
            BigDecimal totalControleCredito) {
    }

    public record CargaRequisicao(
            @NotBlank @Size(max = 80) String chaveCarga,
            @Size(max = 120) String arquivoNome,
            @NotBlank @Size(max = 120) String origemDados,
            @NotNull LocalDate dataCorte,
            @NotBlank @Size(max = MAX_CSV) String csv,
            Map<String, String> mapeamento,
            BigDecimal totalControleReceber,
            BigDecimal totalControlePagar,
            BigDecimal totalControleCredito) {
    }

    private final Acesso acesso;
    private final SaldoAberturaService saldos;

    public SaldoAberturaController(Acesso acesso, SaldoAberturaService saldos) {
        this.acesso = acesso;
        this.saldos = saldos;
    }

    @PostMapping("/simulacao")
    @Operation(summary = "Simula a migração sem gravar nada: mostra, por linha, o que viraria título, o que seria "
            + "segregado e o que tem erro, e concilia o total por tipo, por pessoa e por vencimento")
    public Analise simular(@PathVariable UUID lojaId, @Valid @RequestBody SimulacaoRequisicao r) {
        acesso.exigir(lojaId, Permissao.FINANCEIRO_GERENCIAR);
        return saldos.simular(lojaId, r.dataCorte(), r.csv(), r.mapeamento(),
                new Controles(r.totalControleReceber(), r.totalControlePagar(), r.totalControleCredito()));
    }

    @PostMapping
    @Operation(summary = "Importa os saldos de abertura. 201 na primeira vez; reenvio com a mesma chaveCarga (ou o "
            + "mesmo conteúdo com outra chave) devolve 200 com a carga original, sem criar títulos de novo. "
            + "Recusa com 422 quando o total de controle não fecha com a planilha")
    public ResponseEntity<Carga> importar(@PathVariable UUID lojaId, @Valid @RequestBody CargaRequisicao r) {
        acesso.exigir(lojaId, Permissao.FINANCEIRO_GERENCIAR);
        var sessao = acesso.sessaoAtual();
        var resultado = saldos.importar(sessao, r.chaveCarga(), r.arquivoNome(), r.origemDados(), r.dataCorte(), r.csv(),
                r.mapeamento(), new Controles(r.totalControleReceber(), r.totalControlePagar(), r.totalControleCredito()));
        return ResponseEntity.status(resultado.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(resultado.carga());
    }

    @GetMapping
    @Operation(summary = "Lista as cargas confirmadas, da mais recente à mais antiga")
    public List<Carga> listar(@PathVariable UUID lojaId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return saldos.listar(lojaId);
    }

    @GetMapping("/segregados")
    @Operation(summary = "Linhas segregadas que ainda aguardam revisão (sem cliente ou fornecedor vinculado, valor "
            + "divergente ou já importadas com outro valor); uma carga posterior com a linha corrigida resolve")
    public List<ItemCarga> segregados(@PathVariable UUID lojaId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return saldos.segregados(lojaId);
    }

    @GetMapping("/{cargaId}")
    @Operation(summary = "Consulta uma carga com o resultado de cada linha e a conciliação por tipo, pessoa e vencimento")
    public Carga obter(@PathVariable UUID lojaId, @PathVariable UUID cargaId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return saldos.obter(lojaId, cargaId);
    }
}
