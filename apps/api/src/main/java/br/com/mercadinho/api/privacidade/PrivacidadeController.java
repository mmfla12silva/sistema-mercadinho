package br.com.mercadinho.api.privacidade;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.cliente.ClienteService;
import br.com.mercadinho.api.cliente.ClienteService.DadosDoTitular;
import br.com.mercadinho.api.privacidade.PrivacidadeService.Descarte;
import br.com.mercadinho.api.privacidade.PrivacidadeService.Solicitacao;
import br.com.mercadinho.api.privacidade.PrivacidadeService.Suporte;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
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
 * Privacidade operacional (SEC-01). Abrir e consultar solicitações de titulares vale para quem gerencia clientes ou
 * privacidade; resolver, exportar os dados de um titular, descartar por retenção e anonimizar exigem
 * PRIVACIDADE_GERENCIAR (Administrador por padrão). O diagnóstico de suporte também aceita AUDITORIA_CONSULTAR.
 */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}/privacidade")
@Tag(name = "Privacidade")
public class PrivacidadeController {

    public record NovaSolicitacao(@NotNull UUID clienteId, @NotNull String tipo, @Size(max = 300) String descricao) {
    }

    public record Resolucao(@NotNull String decisao, @NotNull @Size(max = 300) String resolucao) {
    }

    private static final Set<Permissao> ATENDIMENTO = Set.of(Permissao.CLIENTE_GERENCIAR, Permissao.PRIVACIDADE_GERENCIAR);
    private static final Set<Permissao> SUPORTE = Set.of(Permissao.PRIVACIDADE_GERENCIAR, Permissao.AUDITORIA_CONSULTAR);

    private final Acesso acesso;
    private final PrivacidadeService privacidade;
    private final ClienteService clientes;

    public PrivacidadeController(Acesso acesso, PrivacidadeService privacidade, ClienteService clientes) {
        this.acesso = acesso;
        this.privacidade = privacidade;
        this.clientes = clientes;
    }

    @PostMapping("/solicitacoes")
    @Operation(summary = "Registra a solicitação de um titular (ACESSO, CORRECAO ou ANONIMIZACAO) com o prazo de "
            + "atendimento da loja. Não repita documento ou contato na descrição")
    public ResponseEntity<Solicitacao> abrir(@PathVariable UUID lojaId, @Valid @RequestBody NovaSolicitacao r) {
        var sessao = acesso.exigirAlguma(lojaId, ATENDIMENTO);
        return ResponseEntity.status(HttpStatus.CREATED).body(privacidade.abrir(sessao, r.clienteId(), r.tipo(), r.descricao()));
    }

    @GetMapping("/solicitacoes")
    @Operation(summary = "Lista as solicitações da loja (abertas primeiro, pelo prazo); filtre por status")
    public List<Solicitacao> listar(@PathVariable UUID lojaId, @RequestParam(required = false) String status) {
        acesso.exigirAlguma(lojaId, ATENDIMENTO);
        return privacidade.listar(lojaId, status);
    }

    @PostMapping("/solicitacoes/{solicitacaoId}/resolver")
    @Operation(summary = "Atende ou nega a solicitação, com a justificativa. Atender uma ANONIMIZACAO anonimiza o "
            + "cadastro (409 CLIENTE_COM_FIADO_ABERTO se há saldo em aberto)")
    public Solicitacao resolver(@PathVariable UUID lojaId, @PathVariable UUID solicitacaoId, @Valid @RequestBody Resolucao r) {
        var sessao = acesso.exigir(lojaId, Permissao.PRIVACIDADE_GERENCIAR);
        return privacidade.resolver(sessao, solicitacaoId, r.decisao(), r.resolucao());
    }

    @GetMapping("/clientes/{clienteId}/dados-titular")
    @Operation(summary = "Exporta o que a loja guarda sobre o cliente (cadastro completo, vendas e títulos de fiado) "
            + "para atender o pedido de acesso. Auditado; resposta sem cache")
    public ResponseEntity<DadosDoTitular> dadosDoTitular(@PathVariable UUID lojaId, @PathVariable UUID clienteId) {
        var sessao = acesso.exigir(lojaId, Permissao.PRIVACIDADE_GERENCIAR);
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(clientes.dadosDoTitular(sessao, clienteId));
    }

    @PostMapping("/descarte")
    @Operation(summary = "Descarte por retenção. Por padrão só simula e informa o que seria apagado (sessões vencidas) "
            + "e quais clientes estão sem movimento além do prazo. Com simular=false apaga as sessões; "
            + "anonimizarClientes=true também anonimiza os clientes elegíveis")
    public Descarte descartar(@PathVariable UUID lojaId, @RequestParam(defaultValue = "true") boolean simular,
                              @RequestParam(defaultValue = "false") boolean anonimizarClientes) {
        var sessao = acesso.exigir(lojaId, Permissao.PRIVACIDADE_GERENCIAR);
        return privacidade.descartar(lojaId, sessao.usuarioId(), simular, anonimizarClientes);
    }

    @GetMapping("/suporte")
    @Operation(summary = "Diagnóstico para o suporte: versão do esquema, contagens e retenção vigente. Não traz nome, "
            + "documento, contato, e-mail, token nem identificador de pessoa")
    public Suporte suporte(@PathVariable UUID lojaId) {
        acesso.exigirAlguma(lojaId, SUPORTE);
        return privacidade.suporte(lojaId);
    }
}
