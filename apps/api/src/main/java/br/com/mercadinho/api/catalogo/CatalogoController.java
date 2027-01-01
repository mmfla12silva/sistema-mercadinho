package br.com.mercadinho.api.catalogo;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.catalogo.CatalogoService.FiltroEstoque;
import br.com.mercadinho.api.catalogo.CatalogoService.Ordem;
import br.com.mercadinho.api.catalogo.CatalogoService.PrecoHistorico;
import br.com.mercadinho.api.catalogo.CatalogoService.Produto;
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
import org.springframework.web.bind.annotation.DeleteMapping;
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
 * Catálogo da loja. Consultar exige uma permissão que use o catálogo (catálogo, PDV, estoque ou contagem);
 * alterar exige CATALOGO_GERENCIAR. A loja da sessão deve ser a da rota.
 */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}/produtos")
@Tag(name = "Catálogo")
public class CatalogoController {

    public record ProdutoRequisicao(
            @NotBlank @Size(max = 40) String sku,
            @NotBlank @Size(max = 160) String descricao,
            @NotNull Unidade unidade,
            @NotNull BigDecimal preco,
            Set<@NotBlank @Size(max = 64) String> codigos,
            Boolean pesavel,
            @Size(max = 10) String codigoBalanca,
            @Size(max = 60) String categoria) {
    }

    public record AtualizarProdutoRequisicao(
            @NotBlank @Size(max = 160) String descricao,
            @NotNull Unidade unidade,
            @NotNull Boolean ativo,
            Boolean pesavel,
            @Size(max = 10) String codigoBalanca,
            @Size(max = 60) String categoria) {
    }

    public record EmbalagemRequisicao(
            @NotBlank @Size(max = 40) String nome,
            @NotBlank @Size(max = 3) String tipo,
            @NotNull BigDecimal fator,
            Boolean ativo) {
    }

    public record PrecoRequisicao(@NotNull BigDecimal preco, @Size(max = 200) String motivo) {
    }

    public record CodigoRequisicao(@NotBlank @Size(max = 64) String codigo) {
    }

    private static final Set<Permissao> LEITURA = Set.of(
            Permissao.CATALOGO_GERENCIAR, Permissao.PDV_OPERAR, Permissao.ESTOQUE_MOVIMENTAR, Permissao.CONTAGEM_REGISTRAR);

    /** Filtrar ou ordenar pelo estoque revela saldo: exige as permissões de consulta de saldo (o caixa fica de fora). */
    private static final Set<Permissao> LEITURA_ESTOQUE = Set.of(Permissao.CATALOGO_GERENCIAR, Permissao.ESTOQUE_MOVIMENTAR,
            Permissao.CONTAGEM_REGISTRAR, Permissao.AJUSTE_APROVAR, Permissao.RELATORIO_CONSULTAR);

    public record Resumo(long total) {
    }

    private final Acesso acesso;
    private final CatalogoService catalogo;

    public CatalogoController(Acesso acesso, CatalogoService catalogo) {
        this.acesso = acesso;
        this.catalogo = catalogo;
    }

    @GetMapping
    @Operation(summary = "Busca produtos por descrição, SKU ou código (parcial)")
    public List<Produto> buscar(@PathVariable UUID lojaId,
                                @RequestParam(required = false) String q,
                                @RequestParam(defaultValue = "false") boolean incluirInativos,
                                @RequestParam(required = false) FiltroEstoque estoque,
                                @RequestParam(required = false) String categoria,
                                @RequestParam(defaultValue = "DESCRICAO") Ordem ordem,
                                @RequestParam(defaultValue = "50") int limite,
                                @RequestParam(defaultValue = "0") int deslocamento) {
        acesso.exigirAlguma(lojaId, LEITURA);
        if (estoque != null || ordem == Ordem.SALDO) {
            acesso.exigirAlguma(lojaId, LEITURA_ESTOQUE);
        }
        return catalogo.buscar(lojaId, q, incluirInativos, estoque, categoria, ordem, limite, deslocamento);
    }

    @GetMapping("/resumo")
    @Operation(summary = "Total de produtos que a busca com o mesmo filtro alcança")
    public Resumo resumo(@PathVariable UUID lojaId,
                         @RequestParam(required = false) String q,
                         @RequestParam(defaultValue = "false") boolean incluirInativos,
                         @RequestParam(required = false) FiltroEstoque estoque,
                         @RequestParam(required = false) String categoria) {
        acesso.exigirAlguma(lojaId, LEITURA);
        if (estoque != null) {
            acesso.exigirAlguma(lojaId, LEITURA_ESTOQUE);
        }
        return new Resumo(catalogo.contar(lojaId, q, incluirInativos, estoque, categoria));
    }

    @GetMapping("/categorias")
    @Operation(summary = "Categorias já usadas nos produtos da loja, em ordem alfabética")
    public List<String> categorias(@PathVariable UUID lojaId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return catalogo.categorias(lojaId);
    }

    @GetMapping("/codigo/{codigo}")
    @Operation(summary = "Busca exata por código de barras ou SKU; 404 se não existir")
    public Produto porCodigo(@PathVariable UUID lojaId, @PathVariable String codigo) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return catalogo.porCodigo(lojaId, codigo);
    }

    @GetMapping("/{produtoId}")
    @Operation(summary = "Consulta um produto")
    public Produto obter(@PathVariable UUID lojaId, @PathVariable UUID produtoId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return catalogo.obter(lojaId, produtoId);
    }

    @GetMapping("/{produtoId}/precos")
    @Operation(summary = "Histórico de preços do produto, do mais recente ao mais antigo")
    public List<PrecoHistorico> precos(@PathVariable UUID lojaId, @PathVariable UUID produtoId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return catalogo.historicoPrecos(lojaId, produtoId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Cadastra produto com SKU, unidade, preço inicial e códigos (recusa duplicados)")
    public Produto criar(@PathVariable UUID lojaId, @Valid @RequestBody ProdutoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.CATALOGO_GERENCIAR);
        return catalogo.criar(sessao, r.sku(), r.descricao(), r.unidade(), r.preco(), r.codigos(),
                Boolean.TRUE.equals(r.pesavel()), r.codigoBalanca(), r.categoria());
    }

    @PutMapping("/{produtoId}")
    @Operation(summary = "Altera descrição, unidade, situação e dados de produto pesável (inativar preserva o histórico)")
    public Produto atualizar(@PathVariable UUID lojaId, @PathVariable UUID produtoId,
                             @Valid @RequestBody AtualizarProdutoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.CATALOGO_GERENCIAR);
        return catalogo.atualizar(sessao, produtoId, r.descricao(), r.unidade(), r.ativo(),
                r.pesavel(), r.codigoBalanca(), r.categoria());
    }

    @PutMapping("/{produtoId}/preco")
    @Operation(summary = "Altera o preço; o anterior permanece no histórico")
    public Produto alterarPreco(@PathVariable UUID lojaId, @PathVariable UUID produtoId,
                                @Valid @RequestBody PrecoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.CATALOGO_GERENCIAR);
        return catalogo.alterarPreco(sessao, produtoId, r.preco(), r.motivo());
    }

    @PostMapping("/{produtoId}/codigos")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Adiciona um código ao produto (recusa código já cadastrado)")
    public Produto adicionarCodigo(@PathVariable UUID lojaId, @PathVariable UUID produtoId,
                                   @Valid @RequestBody CodigoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.CATALOGO_GERENCIAR);
        return catalogo.adicionarCodigo(sessao, produtoId, r.codigo());
    }

    @PostMapping("/{produtoId}/embalagens")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Cadastra embalagem (caixa ou pacote) com o fator de conversão para a unidade de venda")
    public Produto adicionarEmbalagem(@PathVariable UUID lojaId, @PathVariable UUID produtoId,
                                      @Valid @RequestBody EmbalagemRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.CATALOGO_GERENCIAR);
        return catalogo.adicionarEmbalagem(sessao, produtoId, r.nome(), r.tipo(), r.fator());
    }

    @PutMapping("/{produtoId}/embalagens/{embalagemId}")
    @Operation(summary = "Altera a embalagem; o novo fator vale só para recebimentos futuros")
    public Produto alterarEmbalagem(@PathVariable UUID lojaId, @PathVariable UUID produtoId,
                                    @PathVariable UUID embalagemId, @Valid @RequestBody EmbalagemRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.CATALOGO_GERENCIAR);
        return catalogo.alterarEmbalagem(sessao, produtoId, embalagemId, r.nome(), r.tipo(), r.fator(),
                r.ativo() == null || r.ativo());
    }

    @DeleteMapping("/{produtoId}/codigos/{codigoId}")
    @Operation(summary = "Remove um código do produto")
    public Produto removerCodigo(@PathVariable UUID lojaId, @PathVariable UUID produtoId, @PathVariable UUID codigoId) {
        var sessao = acesso.exigir(lojaId, Permissao.CATALOGO_GERENCIAR);
        return catalogo.removerCodigo(sessao, produtoId, codigoId);
    }
}
