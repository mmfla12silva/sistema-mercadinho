package br.com.mercadinho.api.conciliacao;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.conciliacao.ConciliacaoService.Acao;
import br.com.mercadinho.api.conciliacao.ConciliacaoService.Arquivo;
import br.com.mercadinho.api.conciliacao.ConciliacaoService.Meio;
import br.com.mercadinho.api.conciliacao.ConciliacaoService.Reprocessamento;
import br.com.mercadinho.api.conciliacao.ConciliacaoService.Resumo;
import br.com.mercadinho.api.conciliacao.ConciliacaoService.Transacao;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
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
 * Conciliação de cartão e Pix (FIN-02). Importar, reprocessar e resolver exigem CONCILIACAO_GERENCIAR; consultar
 * aceita também RELATORIO_CONSULTAR. Sempre na loja da sessão.
 */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}/conciliacao")
@Tag(name = "Conciliação")
public class ConciliacaoController {

    private static final int MAX_CSV = 2_000_000;

    public record ImportacaoRequisicao(
            @NotBlank @Size(min = 2, max = 40) String adquirente,
            @Size(max = 120) String nomeArquivo,
            @NotBlank @Size(max = MAX_CSV) String csv) {
    }

    public record ResolucaoRequisicao(@NotNull Acao acao, @NotBlank @Size(min = 3, max = 300) String motivo) {
    }

    private static final Set<Permissao> LEITURA = Set.of(Permissao.CONCILIACAO_GERENCIAR, Permissao.RELATORIO_CONSULTAR);

    private final Acesso acesso;
    private final ConciliacaoService conciliacao;

    public ConciliacaoController(Acesso acesso, ConciliacaoService conciliacao) {
        this.acesso = acesso;
        this.conciliacao = conciliacao;
    }

    @PostMapping("/arquivos")
    @Operation(summary = "Importa o extrato da adquirente ou do PSP (CSV com tipo;meio;referencia;data;data_credito;bruto;"
            + "taxa;liquido). 201 na primeira vez; o mesmo conteúdo de novo devolve 200 com o arquivo original e nada "
            + "novo é gravado. Transações já existentes (mesmo tipo, meio e referência) em arquivos que se sobrepõem são "
            + "ignoradas; as de valor diferente voltam em referenciasConflitantes. O arquivo é aceito inteiro ou recusado "
            + "inteiro (400 ARQUIVO_INVALIDO). Cada transação é comparada com os pagamentos e estornos do PDV")
    public ResponseEntity<Arquivo> importar(@PathVariable UUID lojaId, @Valid @RequestBody ImportacaoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.CONCILIACAO_GERENCIAR);
        var arquivo = conciliacao.importar(sessao, r.adquirente(), r.nomeArquivo(), r.csv());
        return ResponseEntity.status(arquivo.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(arquivo);
    }

    @GetMapping("/arquivos/{arquivoId}")
    @Operation(summary = "Consulta o arquivo importado com a contagem atual de transações conciliadas e pendentes")
    public Arquivo arquivo(@PathVariable UUID lojaId, @PathVariable UUID arquivoId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return conciliacao.obterArquivo(lojaId, arquivoId);
    }

    @GetMapping("/transacoes")
    @Operation(summary = "Lista transações externas com bruto, taxa, líquido, status (CONCILIADA, PENDENTE, RESOLVIDA) e "
            + "divergência (SEM_REGISTRO ou VALOR_DIFERENTE). Filtros: status, meio, de, ate (data da transação), vendaId")
    public List<Transacao> transacoes(@PathVariable UUID lojaId, @RequestParam(required = false) String status,
                                      @RequestParam(required = false) Meio meio,
                                      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate de,
                                      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate ate,
                                      @RequestParam(required = false) UUID vendaId,
                                      @RequestParam(defaultValue = "100") int limite,
                                      @RequestParam(defaultValue = "0") int deslocamento) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return conciliacao.listar(lojaId, status, meio, de, ate, vendaId, limite, deslocamento);
    }

    @GetMapping("/transacoes/{transacaoId}")
    @Operation(summary = "Consulta uma transação, com a resolução quando houver")
    public Transacao transacao(@PathVariable UUID lojaId, @PathVariable UUID transacaoId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return conciliacao.obter(lojaId, transacaoId);
    }

    @GetMapping("/resumo")
    @Operation(summary = "Recebimento líquido, taxas e estornos do período (por data da transação), contagem por status, "
            + "totais por meio e os pagamentos de cartão ou Pix do PDV sem transação no extrato")
    public Resumo resumo(@PathVariable UUID lojaId,
                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate de,
                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate ate) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return conciliacao.resumo(lojaId, de, ate);
    }

    @PostMapping("/reprocessamento")
    @Operation(summary = "Reavalia as pendências contra o PDV atual (por exemplo, depois que a venda de uma transação "
            + "confirmada fora foi registrada pela mesma referência). Idempotente e só leitura do PDV: não cobra, não "
            + "baixa estoque e não cria venda")
    public Reprocessamento reprocessar(@PathVariable UUID lojaId) {
        var sessao = acesso.exigir(lojaId, Permissao.CONCILIACAO_GERENCIAR);
        return conciliacao.reprocessar(sessao);
    }

    @PostMapping("/transacoes/{transacaoId}/resolucao")
    @Operation(summary = "Encerra uma divergência pendente com ação e motivo, registrando operador e data (auditado). "
            + "ACEITAR_DIVERGENCIA vale para as duas divergências; ESTORNADA_EXTERNAMENTE só para SEM_REGISTRO. "
            + "409: TRANSACAO_NAO_PENDENTE, ACAO_INCOMPATIVEL")
    public Transacao resolver(@PathVariable UUID lojaId, @PathVariable UUID transacaoId,
                              @Valid @RequestBody ResolucaoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.CONCILIACAO_GERENCIAR);
        return conciliacao.resolver(sessao, transacaoId, r.acao(), r.motivo());
    }
}
