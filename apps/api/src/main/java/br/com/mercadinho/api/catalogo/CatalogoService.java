package br.com.mercadinho.api.catalogo;

import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.comum.NegocioException;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Produtos, códigos e preços de uma loja. Toda consulta e mudança é filtrada pela loja da sessão,
 * toda mudança é auditada na mesma transação e o preço anterior nunca é apagado.
 */
@Service
public class CatalogoService {

    public record Produto(UUID id, String sku, String descricao, Unidade unidade, BigDecimal preco, boolean ativo,
                          List<Codigo> codigos) {
    }

    public record Codigo(UUID id, String codigo) {
    }

    public record PrecoHistorico(UUID id, BigDecimal preco, OffsetDateTime vigenteDe, OffsetDateTime vigenteAte,
                                 UUID operadorId, String motivo) {
    }

    private record ProdutoLinha(UUID id, String sku, String descricao, Unidade unidade, BigDecimal preco, boolean ativo) {
    }

    private static final int LIMITE_PADRAO = 50;
    private static final int LIMITE_MAXIMO = 200;

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;

    public CatalogoService(JdbcClient jdbc, AuditoriaService auditoria) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
    }

    // ---------- consultas ----------

    /** Busca por descrição, SKU ou código (parcial). Sem texto, lista a loja inteira em ordem alfabética. */
    @Transactional(readOnly = true)
    public List<Produto> buscar(UUID lojaId, String texto, boolean incluirInativos, int limite, int deslocamento) {
        String termo = texto == null ? "" : texto.trim();
        int lim = limite <= 0 ? LIMITE_PADRAO : Math.min(limite, LIMITE_MAXIMO);
        String like = "%" + termo.toLowerCase().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        List<ProdutoLinha> linhas = jdbc.sql("""
                select p.id, p.sku, p.descricao, p.unidade, p.preco_atual as preco, p.ativo
                from produto p
                where p.loja_id = :loja and (p.ativo or :inativos)
                  and (:vazio
                       or lower(p.descricao) like :like
                       or lower(p.sku) like :like
                       or exists (select 1 from produto_codigo c where c.produto_id = p.id and lower(c.codigo) like :like))
                order by lower(p.descricao), p.id
                limit :lim offset :off
                """)
                .param("loja", lojaId).param("inativos", incluirInativos)
                .param("vazio", termo.isEmpty()).param("like", like)
                .param("lim", lim).param("off", Math.max(deslocamento, 0))
                .query(ProdutoLinha.class).list();
        return linhas.stream().map(l -> completar(lojaId, l)).toList();
    }

    @Transactional(readOnly = true)
    public Produto obter(UUID lojaId, UUID produtoId) {
        return completar(lojaId, linha(lojaId, produtoId));
    }

    /** Busca exata por código de barras ou SKU: devolve o produto correto ou 404. */
    @Transactional(readOnly = true)
    public Produto porCodigo(UUID lojaId, String codigo) {
        String c = normalizarCodigo(codigo);
        UUID id = jdbc.sql("select produto_id from produto_codigo where loja_id = :l and codigo = :c")
                .param("l", lojaId).param("c", c).query(UUID.class).optional()
                .or(() -> jdbc.sql("select id from produto where loja_id = :l and lower(sku) = lower(:c)")
                        .param("l", lojaId).param("c", c).query(UUID.class).optional())
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "PRODUTO_NAO_ENCONTRADO",
                        "Nenhum produto com este código."));
        return obter(lojaId, id);
    }

    @Transactional(readOnly = true)
    public List<PrecoHistorico> historicoPrecos(UUID lojaId, UUID produtoId) {
        linha(lojaId, produtoId);
        return jdbc.sql("""
                select id, preco, vigente_de, vigente_ate, operador_id, motivo
                from produto_preco where loja_id = :l and produto_id = :p
                order by vigente_de desc, id
                """).param("l", lojaId).param("p", produtoId).query(PrecoHistorico.class).list();
    }

    // ---------- mudanças ----------

    @Transactional
    public Produto criar(SessaoUsuario ator, String sku, String descricao, Unidade unidade, BigDecimal preco,
                         Set<String> codigos) {
        UUID lojaId = ator.lojaId();
        String skuNorm = sku.trim();
        BigDecimal precoNorm = validarPreco(preco);
        Set<String> codigosNorm = new LinkedHashSet<>();
        if (codigos != null) {
            codigos.forEach(c -> codigosNorm.add(normalizarCodigo(c)));
        }
        if (codigosNorm.contains(skuNorm)) {
            codigosNorm.remove(skuNorm); // o SKU já identifica o produto
        }
        UUID id = UUID.randomUUID();
        try {
            exigirSkuLivre(lojaId, skuNorm);
            codigosNorm.forEach(c -> exigirCodigoLivre(lojaId, c, null));
            jdbc.sql("""
                    insert into produto (id, loja_id, sku, descricao, unidade, preco_atual)
                    values (:id, :loja, :sku, :descricao, :unidade, :preco)
                    """)
                    .param("id", id).param("loja", lojaId).param("sku", skuNorm).param("descricao", descricao.trim())
                    .param("unidade", unidade.name()).param("preco", precoNorm).update();
            abrirPreco(lojaId, id, precoNorm, ator.usuarioId(), "Preço inicial");
            codigosNorm.forEach(c -> inserirCodigo(lojaId, id, c));
        } catch (DuplicateKeyException e) {
            throw duplicado(e);
        }
        auditoria.registrar(lojaId, ator.usuarioId(), "PRODUTO_CRIADO", "PRODUTO", id.toString(),
                "sku=" + skuNorm + " preco=" + precoNorm.toPlainString());
        return obter(lojaId, id);
    }

    @Transactional
    public Produto atualizar(SessaoUsuario ator, UUID produtoId, String descricao, Unidade unidade, boolean ativo) {
        UUID lojaId = ator.lojaId();
        linha(lojaId, produtoId);
        jdbc.sql("""
                update produto set descricao = :d, unidade = :u, ativo = :a, atualizado_em = now()
                where id = :id and loja_id = :l
                """)
                .param("d", descricao.trim()).param("u", unidade.name()).param("a", ativo)
                .param("id", produtoId).param("l", lojaId).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "PRODUTO_ALTERADO", "PRODUTO", produtoId.toString(),
                "unidade=" + unidade + " ativo=" + ativo);
        return obter(lojaId, produtoId);
    }

    /** Fecha a vigência do preço atual e abre a nova. Preço igual ao vigente é recusado. */
    @Transactional
    public Produto alterarPreco(SessaoUsuario ator, UUID produtoId, BigDecimal preco, String motivo) {
        UUID lojaId = ator.lojaId();
        BigDecimal novo = validarPreco(preco);
        // trava a linha do produto: duas alterações simultâneas não deixam dois preços vigentes
        BigDecimal atual = jdbc.sql("select preco_atual from produto where id = :id and loja_id = :l for update")
                .param("id", produtoId).param("l", lojaId).query(BigDecimal.class).optional()
                .orElseThrow(this::naoEncontrado);
        if (atual.compareTo(novo) == 0) {
            throw new NegocioException(HttpStatus.CONFLICT, "PRECO_SEM_ALTERACAO", "O preço informado já é o vigente.");
        }
        jdbc.sql("update produto_preco set vigente_ate = now() where produto_id = :p and vigente_ate is null")
                .param("p", produtoId).update();
        abrirPreco(lojaId, produtoId, novo, ator.usuarioId(), motivo == null || motivo.isBlank() ? null : motivo.trim());
        jdbc.sql("update produto set preco_atual = :preco, atualizado_em = now() where id = :id and loja_id = :l")
                .param("preco", novo).param("id", produtoId).param("l", lojaId).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "PRECO_ALTERADO", "PRODUTO", produtoId.toString(),
                "de=" + atual.toPlainString() + " para=" + novo.toPlainString());
        return obter(lojaId, produtoId);
    }

    @Transactional
    public Produto adicionarCodigo(SessaoUsuario ator, UUID produtoId, String codigo) {
        UUID lojaId = ator.lojaId();
        ProdutoLinha produto = linha(lojaId, produtoId);
        String c = normalizarCodigo(codigo);
        try {
            exigirCodigoLivre(lojaId, c, produto);
            inserirCodigo(lojaId, produtoId, c);
        } catch (DuplicateKeyException e) {
            throw duplicado(e);
        }
        auditoria.registrar(lojaId, ator.usuarioId(), "CODIGO_ADICIONADO", "PRODUTO", produtoId.toString(), "codigo=" + c);
        return obter(lojaId, produtoId);
    }

    @Transactional
    public Produto removerCodigo(SessaoUsuario ator, UUID produtoId, UUID codigoId) {
        UUID lojaId = ator.lojaId();
        linha(lojaId, produtoId);
        String c = jdbc.sql("select codigo from produto_codigo where id = :c and produto_id = :p and loja_id = :l")
                .param("c", codigoId).param("p", produtoId).param("l", lojaId).query(String.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "CODIGO_NAO_ENCONTRADO", "Código não encontrado."));
        jdbc.sql("delete from produto_codigo where id = :c").param("c", codigoId).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "CODIGO_REMOVIDO", "PRODUTO", produtoId.toString(), "codigo=" + c);
        return obter(lojaId, produtoId);
    }

    // ---------- apoio ----------

    private ProdutoLinha linha(UUID lojaId, UUID produtoId) {
        return jdbc.sql("""
                select id, sku, descricao, unidade, preco_atual as preco, ativo
                from produto where id = :id and loja_id = :l
                """).param("id", produtoId).param("l", lojaId).query(ProdutoLinha.class).optional()
                .orElseThrow(this::naoEncontrado);
    }

    private Produto completar(UUID lojaId, ProdutoLinha l) {
        List<Codigo> codigos = jdbc.sql("select id, codigo from produto_codigo where produto_id = :p and loja_id = :l order by criado_em, codigo")
                .param("p", l.id()).param("l", lojaId).query(Codigo.class).list();
        return new Produto(l.id(), l.sku(), l.descricao(), l.unidade(), l.preco(), l.ativo(), codigos);
    }

    private void abrirPreco(UUID lojaId, UUID produtoId, BigDecimal preco, UUID operadorId, String motivo) {
        jdbc.sql("""
                insert into produto_preco (id, loja_id, produto_id, preco, operador_id, motivo)
                values (:id, :l, :p, :preco, :op, :motivo)
                """)
                .param("id", UUID.randomUUID()).param("l", lojaId).param("p", produtoId).param("preco", preco)
                .param("op", operadorId).param("motivo", motivo).update();
    }

    private void inserirCodigo(UUID lojaId, UUID produtoId, String codigo) {
        jdbc.sql("insert into produto_codigo (id, loja_id, produto_id, codigo) values (:id, :l, :p, :c)")
                .param("id", UUID.randomUUID()).param("l", lojaId).param("p", produtoId).param("c", codigo).update();
    }

    /** O SKU também é buscável como código, então não pode coincidir com código de outro produto. */
    private void exigirSkuLivre(UUID lojaId, String sku) {
        boolean usado = jdbc.sql("select exists (select 1 from produto where loja_id = :l and lower(sku) = lower(:s))")
                .param("l", lojaId).param("s", sku).query(Boolean.class).single();
        if (usado) {
            throw new NegocioException(HttpStatus.CONFLICT, "SKU_DUPLICADO", "Já existe um produto com este SKU.");
        }
        boolean comoCodigo = jdbc.sql("select exists (select 1 from produto_codigo where loja_id = :l and codigo = :s)")
                .param("l", lojaId).param("s", sku).query(Boolean.class).single();
        if (comoCodigo) {
            throw new NegocioException(HttpStatus.CONFLICT, "CODIGO_DUPLICADO", "Este SKU já é usado como código de outro produto.");
        }
    }

    private void exigirCodigoLivre(UUID lojaId, String codigo, ProdutoLinha produtoAtual) {
        UUID dono = jdbc.sql("select produto_id from produto_codigo where loja_id = :l and codigo = :c")
                .param("l", lojaId).param("c", codigo).query(UUID.class).optional().orElse(null);
        if (dono != null) {
            throw new NegocioException(HttpStatus.CONFLICT, "CODIGO_DUPLICADO", "Este código já está cadastrado em um produto.");
        }
        UUID skuDe = jdbc.sql("select id from produto where loja_id = :l and lower(sku) = lower(:c)")
                .param("l", lojaId).param("c", codigo).query(UUID.class).optional().orElse(null);
        if (skuDe != null && (produtoAtual == null || !skuDe.equals(produtoAtual.id()))) {
            throw new NegocioException(HttpStatus.CONFLICT, "CODIGO_DUPLICADO", "Este código é o SKU de outro produto.");
        }
    }

    /** Corrida entre requisições: o índice único do banco é a garantia final. */
    private NegocioException duplicado(DuplicateKeyException e) {
        String m = String.valueOf(e.getMessage());
        if (m.contains("ux_produto_loja_sku")) {
            return new NegocioException(HttpStatus.CONFLICT, "SKU_DUPLICADO", "Já existe um produto com este SKU.");
        }
        return new NegocioException(HttpStatus.CONFLICT, "CODIGO_DUPLICADO", "Este código já está cadastrado em um produto.");
    }

    private NegocioException naoEncontrado() {
        return new NegocioException(HttpStatus.NOT_FOUND, "PRODUTO_NAO_ENCONTRADO", "Produto não encontrado.");
    }

    private static String normalizarCodigo(String codigo) {
        String c = codigo == null ? "" : codigo.trim();
        if (c.isEmpty() || c.length() > 64) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CODIGO_INVALIDO", "Informe um código de até 64 caracteres.");
        }
        return c;
    }

    private static BigDecimal validarPreco(BigDecimal preco) {
        if (preco == null || preco.signum() <= 0 || preco.stripTrailingZeros().scale() > 2
                || preco.compareTo(new BigDecimal("999999999999.99")) > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PRECO_INVALIDO",
                    "O preço deve ser maior que zero, com no máximo 2 casas decimais.");
        }
        return preco.setScale(2);
    }
}
