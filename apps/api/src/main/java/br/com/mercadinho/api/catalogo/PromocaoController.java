package br.com.mercadinho.api.catalogo;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.catalogo.PromocaoMotor.Tipo;
import br.com.mercadinho.api.catalogo.PromocaoService.Dados;
import br.com.mercadinho.api.catalogo.PromocaoService.Promocao;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Promoções da loja (CAT-03). Cadastrar, editar e encerrar exige CATALOGO_GERENCIAR; consultar e baixar a lista do
 * PDV aceita as mesmas permissões de leitura do catálogo. A loja da sessão deve ser a da rota.
 */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}/promocoes")
@Tag(name = "Promoções")
public class PromocaoController {

    public record PromocaoRequisicao(
            @NotBlank @Size(max = 80) String nome,
            @NotNull Tipo tipo,
            @NotNull BigDecimal valor,
            BigDecimal quantidadeMinima,
            Integer prioridade,
            Boolean acumulavel,
            @NotNull OffsetDateTime inicio,
            @NotNull OffsetDateTime fim,
            @NotEmpty @Size(max = PromocaoService.MAX_PRODUTOS) Set<@NotNull UUID> produtoIds) {
        Dados dados() {
            return new Dados(nome, tipo, valor, quantidadeMinima, prioridade, acumulavel, inicio, fim, produtoIds);
        }
    }

    public record EncerramentoRequisicao(@NotBlank @Size(max = 200) String motivo) {
    }

    private static final Set<Permissao> LEITURA = Set.of(
            Permissao.CATALOGO_GERENCIAR, Permissao.PDV_OPERAR, Permissao.RELATORIO_CONSULTAR);

    private final Acesso acesso;
    private final PromocaoService promocoes;

    public PromocaoController(Acesso acesso, PromocaoService promocoes) {
        this.acesso = acesso;
        this.promocoes = promocoes;
    }

    @GetMapping
    @Operation(summary = "Lista promoções da loja (filtros: situacao AGENDADA|VIGENTE|ENCERRADA|CANCELADA e produtoId), "
            + "das mais recentes às mais antigas")
    public List<Promocao> listar(@PathVariable UUID lojaId, @RequestParam(required = false) String situacao,
                                 @RequestParam(required = false) UUID produtoId,
                                 @RequestParam(defaultValue = "50") int limite,
                                 @RequestParam(defaultValue = "0") int deslocamento) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return promocoes.listar(lojaId, situacao, produtoId, limite, deslocamento);
    }

    @GetMapping("/pdv")
    @Operation(summary = "Promoções que o PDV usa: vigentes e agendadas ainda não encerradas. O terminal guarda a lista "
            + "com o catálogo e, sem rede, avalia pelo próprio relógio; a API reconfere ao receber a venda")
    public List<Promocao> paraPdv(@PathVariable UUID lojaId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return promocoes.paraPdv(lojaId);
    }

    @GetMapping("/{promocaoId}")
    @Operation(summary = "Consulta uma promoção")
    public Promocao obter(@PathVariable UUID lojaId, @PathVariable UUID promocaoId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return promocoes.obter(lojaId, promocaoId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Cadastra promoção: tipo PERCENTUAL (valor = %) ou PRECO_FIXO (valor = preço unitário), vigência "
            + "[inicio, fim), quantidade mínima, prioridade (1 vence), acúmulo e produtos da loja. Não vale retroativamente "
            + "(422 PROMOCAO_INICIO_NO_PASSADO, PROMOCAO_FIM_NO_PASSADO)")
    public Promocao criar(@PathVariable UUID lojaId, @Valid @RequestBody PromocaoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.CATALOGO_GERENCIAR);
        return promocoes.criar(sessao, r.dados());
    }

    @PutMapping("/{promocaoId}")
    @Operation(summary = "Altera a promoção ainda não iniciada; depois do início só é possível encerrar "
            + "(409 PROMOCAO_JA_INICIADA)")
    public Promocao atualizar(@PathVariable UUID lojaId, @PathVariable UUID promocaoId,
                              @Valid @RequestBody PromocaoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.CATALOGO_GERENCIAR);
        return promocoes.atualizar(sessao, promocaoId, r.dados());
    }

    @PostMapping("/{promocaoId}/encerramento")
    @Operation(summary = "Encerra a promoção vigente agora, ou cancela a agendada, com motivo. Vendas e devoluções já "
            + "feitas não mudam (409 PROMOCAO_JA_ENCERRADA se já encerrada)")
    public Promocao encerrar(@PathVariable UUID lojaId, @PathVariable UUID promocaoId,
                             @Valid @RequestBody EncerramentoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.CATALOGO_GERENCIAR);
        return promocoes.encerrar(sessao, promocaoId, r.motivo());
    }
}
