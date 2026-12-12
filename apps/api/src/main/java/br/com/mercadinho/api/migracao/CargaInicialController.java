package br.com.mercadinho.api.migracao;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.migracao.CargaInicialService.Analise;
import br.com.mercadinho.api.migracao.CargaInicialService.Carga;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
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
 * Carga inicial de produtos e saldos (MIG-01). Simular e importar exigem ao mesmo tempo
 * CATALOGO_GERENCIAR (cria produtos) e ESTOQUE_MOVIMENTAR (lança saldo); consultar aceita qualquer das duas.
 */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}/migracao/cargas")
@Tag(name = "Migração")
public class CargaInicialController {

    private static final int MAX_CSV = 4_000_000;

    public record SimulacaoRequisicao(
            @NotBlank @Size(max = MAX_CSV) String csv,
            Map<String, String> mapeamento) {
    }

    public record CargaRequisicao(
            @NotBlank @Size(max = 80) String chaveCarga,
            @Size(max = 120) String arquivoNome,
            @NotBlank @Size(max = MAX_CSV) String csv,
            Map<String, String> mapeamento) {
    }

    private static final Set<Permissao> LEITURA = Set.of(Permissao.CATALOGO_GERENCIAR, Permissao.ESTOQUE_MOVIMENTAR);

    private final Acesso acesso;
    private final CargaInicialService cargas;

    public CargaInicialController(Acesso acesso, CargaInicialService cargas) {
        this.acesso = acesso;
        this.cargas = cargas;
    }

    @PostMapping("/simulacao")
    @Operation(summary = "Simula a carga sem gravar nada: mostra, por linha, produtos novos, existentes, erros, "
            + "divergências de catálogo e a diferença entre o inventário da planilha e o saldo atual")
    public Analise simular(@PathVariable UUID lojaId, @Valid @RequestBody SimulacaoRequisicao r) {
        exigirAmbas(lojaId);
        return cargas.simular(lojaId, r.csv(), r.mapeamento());
    }

    @PostMapping
    @Operation(summary = "Importa a planilha. 201 na primeira vez; reenvio com a mesma chaveCarga (ou a mesma "
            + "planilha com outra chave) devolve 200 com a carga original, sem somar saldo de novo")
    public ResponseEntity<Carga> importar(@PathVariable UUID lojaId, @Valid @RequestBody CargaRequisicao r) {
        exigirAmbas(lojaId);
        var sessao = acesso.sessaoAtual();
        var resultado = cargas.importar(sessao, r.chaveCarga(), r.arquivoNome(), r.csv(), r.mapeamento());
        return ResponseEntity.status(resultado.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(resultado.carga());
    }

    @GetMapping
    @Operation(summary = "Lista as cargas confirmadas, da mais recente à mais antiga")
    public List<Carga> listar(@PathVariable UUID lojaId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return cargas.listar(lojaId);
    }

    @GetMapping("/{cargaId}")
    @Operation(summary = "Consulta uma carga com o resultado de cada linha, inclusive os erros")
    public Carga obter(@PathVariable UUID lojaId, @PathVariable UUID cargaId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return cargas.obter(lojaId, cargaId);
    }

    private void exigirAmbas(UUID lojaId) {
        acesso.exigir(lojaId, Permissao.CATALOGO_GERENCIAR);
        acesso.exigir(lojaId, Permissao.ESTOQUE_MOVIMENTAR);
    }
}
