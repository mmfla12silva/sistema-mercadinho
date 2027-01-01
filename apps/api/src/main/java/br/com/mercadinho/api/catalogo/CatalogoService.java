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
                          List<Codigo> codigos, boolean pesavel, String codigoBalanca, List<Embalagem> embalagens, String categoria) {
    }

    /** `fator` é quanto da unidade de venda do produto cabe na embalagem (ex.: caixa com 12 unidades = 12). */
    public record Embalagem(UUID id, String nome, String tipo, BigDecimal fator, boolean ativo) {
    }

    public record Codigo(UUID id, String codigo) {
    }

    public record PrecoHistorico(UUID id, BigDecimal preco, OffsetDateTime vigenteDe, OffsetDateTime vigenteAte,
                                 UUID operadorId, String motivo) {
    }

    private record ProdutoLinha(UUID id, String sku, String descricao, Unidade unidade, BigDecimal preco, boolean ativo,
                                boolean pesavel, String codigoBalanca, String categoria) {
    }

    public enum FiltroEstoque { BAIXO, ESGOTADO }

    public enum Ordem {
        DESCRICAO("lower(p.descricao), p.id"),
        PRECO("p.preco_atual, lower(p.descricao), p.id"),
        SALDO("coalesce(s.quantidade, 0), lower(p.descricao), p.id");

        private final String sql;

        Ordem(String sql) {
            this.sql = sql;
        }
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
    public List<Produto> buscar(UUID lojaId, String texto, boolean incluirInativos, FiltroEstoque estoque, String categoria,
                                Ordem ordem, int limite, int deslocamento) {
        int lim = limite <= 0 ? LIMITE_PADRAO : Math.min(limite, LIMITE_MAXIMO);
        List<ProdutoLinha> linhas = filtrados("""
                select p.id, p.sku, p.descricao, p.unidade, p.preco_atual as preco, p.ativo, p.pesavel, p.codigo_balanca, p.categoria
                """, "order by " + ordem.sql + " limit :lim offset :off", lojaId, texto, incluirInativos, estoque, categoria)
                .param("lim", lim).param("off", Math.max(deslocamento, 0))
                .query(ProdutoLinha.class).list();
        return linhas.stream().map(l -> completar(lojaId, l)).toList();
    }

    @Transactional(readOnly = true)
    public long contar(UUID lojaId, String texto, boolean incluirInativos, FiltroEstoque estoque, String categoria) {
        return filtrados("select count(*)\n", "", lojaId, texto, incluirInativos, estoque, categoria).query(Long.class).single();
    }

    /** O mesmo recorte para a página e para o total. `colunas` e `fim` são trechos fixos do código, nunca da requisição. */
    private JdbcClient.StatementSpec filtrados(String colunas, String fim, UUID lojaId, String texto, boolean incluirInativos,
                                               FiltroEstoque estoque, String categoria) {
        String termo = texto == null ? "" : texto.trim();
        String like = "%" + termo.toLowerCase().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        return jdbc.sql(colunas + """
                from produto p
                left join estoque_saldo s on s.produto_id = p.id
                left join produto_estoque_politica pol on pol.produto_id = p.id
                where p.loja_id = :loja and (p.ativo or :inativos)
                  and (:vazio
                       or lower(p.descricao) like :like
                       or lower(p.sku) like :like
                       or exists (select 1 from produto_codigo c where c.produto_id = p.id and lower(c.codigo) like :like))
                  and (:categoria = '' or lower(p.categoria) = lower(:categoria))
                  and (:estoque = ''
                       or (:estoque = 'ESGOTADO' and coalesce(s.quantidade, 0) <= 0)
                       or (:estoque = 'BAIXO' and pol.estoque_minimo > 0 and coalesce(s.quantidade, 0) < pol.estoque_minimo))
                """ + fim)
                .param("loja", lojaId).param("inativos", incluirInativos)
                .param("vazio", termo.isEmpty()).param("like", like)
                .param("estoque", estoque == null ? "" : estoque.name())
                .param("categoria", categoria == null ? "" : categoria.trim());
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

    @Transactional(readOnly = true)
    public List<String> categorias(UUID lojaId) {
        return jdbc.sql("""
                select categoria from produto where loja_id = :l and categoria is not null
                group by categoria order by lower(categoria)
                """).param("l", lojaId).query(String.class).list();
    }

    /** Vazio vira nulo; se a loja já usa a categoria com outra caixa, vale a grafia existente, para não duplicar. */
    private String categoriaDaLoja(UUID lojaId, String informada) {
        String nome = informada == null ? "" : informada.trim().replaceAll("\\s+", " ");
        if (nome.isEmpty()) {
            return null;
        }
        return jdbc.sql("select categoria from produto where loja_id = :l and lower(categoria) = lower(:c) limit 1")
                .param("l", lojaId).param("c", nome).query(String.class).optional().orElse(nome);
    }

    // ---------- mudanças ----------

    @Transactional
    public Produto criar(SessaoUsuario ator, String sku, String descricao, Unidade unidade, BigDecimal preco,
                         Set<String> codigos) {
        return criar(ator, sku, descricao, unidade, preco, codigos, false, null);
    }

    @Transactional
    public Produto criar(SessaoUsuario ator, String sku, String descricao, Unidade unidade, BigDecimal preco,
                         Set<String> codigos, boolean pesavel, String codigoBalanca) {
        return criar(ator, sku, descricao, unidade, preco, codigos, pesavel, codigoBalanca, null);
    }

    @Transactional
    public Produto criar(SessaoUsuario ator, String sku, String descricao, Unidade unidade, BigDecimal preco,
                         Set<String> codigos, boolean pesavel, String codigoBalanca, String categoria) {
        UUID lojaId = ator.lojaId();
        String plu = validarPesavel(unidade, pesavel, codigoBalanca);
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
                    insert into produto (id, loja_id, sku, descricao, unidade, preco_atual, pesavel, codigo_balanca, categoria)
                    values (:id, :loja, :sku, :descricao, :unidade, :preco, :pesavel, :plu, :categoria)
                    """)
                    .param("pesavel", pesavel).param("plu", plu)
                    .param("categoria", categoriaDaLoja(lojaId, categoria))
                    .param("id", id).param("loja", lojaId).param("sku", skuNorm).param("descricao", descricao.trim())
                    .param("unidade", unidade.name()).param("preco", precoNorm).update();
            abrirPreco(lojaId, id, precoNorm, ator.usuarioId(), "Preço inicial");
            codigosNorm.forEach(c -> inserirCodigo(lojaId, id, c));
        } catch (DuplicateKeyException e) {
            throw duplicado(e);
        }
        auditoria.registrar(lojaId, ator.usuarioId(), "PRODUTO_CRIADO", "PRODUTO", id.toString(),
                "sku=" + skuNorm + " preco=" + precoNorm.toPlainString() + (pesavel ? " pesavel plu=" + plu : ""));
        return obter(lojaId, id);
    }

    @Transactional
    public Produto atualizar(SessaoUsuario ator, UUID produtoId, String descricao, Unidade unidade, boolean ativo) {
        ProdutoLinha atual = linha(ator.lojaId(), produtoId);
        return atualizar(ator, produtoId, descricao, unidade, ativo, atual.pesavel(), atual.codigoBalanca());
    }

    @Transactional
    public Produto atualizar(SessaoUsuario ator, UUID produtoId, String descricao, Unidade unidade, boolean ativo,
                             Boolean pesavelInformado, String codigoBalancaInformado) {
        return atualizar(ator, produtoId, descricao, unidade, ativo, pesavelInformado, codigoBalancaInformado, null);
    }

    /** `categoriaInformada` nula mantém a atual (clientes que não conhecem o campo); vazia remove. */
    @Transactional
    public Produto atualizar(SessaoUsuario ator, UUID produtoId, String descricao, Unidade unidade, boolean ativo,
                             Boolean pesavelInformado, String codigoBalancaInformado, String categoriaInformada) {
        UUID lojaId = ator.lojaId();
        ProdutoLinha atual = linha(lojaId, produtoId);
        // clientes anteriores à CAT-02 não enviam estes campos: mantém o que já está cadastrado
        boolean pesavel = pesavelInformado == null ? atual.pesavel() : pesavelInformado;
        String codigoBalanca = pesavelInformado == null ? atual.codigoBalanca() : codigoBalancaInformado;
        String plu = validarPesavel(unidade, pesavel, codigoBalanca);
        String categoria = categoriaInformada == null ? atual.categoria() : categoriaDaLoja(lojaId, categoriaInformada);
        if (unidade.inteira()) {
            boolean fracionada = jdbc.sql("""
                    select exists (select 1 from produto_embalagem
                                   where produto_id = :p and loja_id = :l and fator <> trunc(fator))
                    """).param("p", produtoId).param("l", lojaId).query(Boolean.class).single();
            if (fracionada) {
                throw new NegocioException(HttpStatus.CONFLICT, "FATOR_INCOMPATIVEL",
                        "Há embalagem com fator fracionado; ajuste-a antes de usar uma unidade inteira.");
            }
        }
        try {
            jdbc.sql("""
                    update produto set descricao = :d, unidade = :u, ativo = :a, pesavel = :pes, codigo_balanca = :plu,
                                       categoria = :categoria, atualizado_em = now()
                    where id = :id and loja_id = :l
                    """)
                    .param("d", descricao.trim()).param("u", unidade.name()).param("a", ativo)
                    .param("pes", pesavel).param("plu", plu).param("categoria", categoria)
                    .param("id", produtoId).param("l", lojaId).update();
        } catch (DuplicateKeyException e) {
            throw duplicado(e);
        }
        auditoria.registrar(lojaId, ator.usuarioId(), "PRODUTO_ALTERADO", "PRODUTO", produtoId.toString(),
                "unidade=" + unidade + " ativo=" + ativo + " pesavel=" + pesavel + (plu == null ? "" : " plu=" + plu));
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

    // ---------- embalagens ----------

    @Transactional(readOnly = true)
    public List<Embalagem> embalagens(UUID lojaId, UUID produtoId, boolean incluirInativas) {
        return jdbc.sql("""
                select id, nome, tipo, fator, ativo from produto_embalagem
                where produto_id = :p and loja_id = :l and (ativo or :todas)
                order by fator, lower(nome)
                """).param("p", produtoId).param("l", lojaId).param("todas", incluirInativas)
                .query(Embalagem.class).list();
    }

    /** Embalagem ativa do produto na loja, para converter um recebimento; 404 se não houver. */
    @Transactional(readOnly = true)
    public Embalagem embalagemAtiva(UUID lojaId, UUID produtoId, UUID embalagemId) {
        return jdbc.sql("""
                select id, nome, tipo, fator, ativo from produto_embalagem
                where id = :e and produto_id = :p and loja_id = :l and ativo
                """).param("e", embalagemId).param("p", produtoId).param("l", lojaId)
                .query(Embalagem.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "EMBALAGEM_NAO_ENCONTRADA",
                        "Embalagem não encontrada, inativa ou de outro produto."));
    }

    @Transactional
    public Produto adicionarEmbalagem(SessaoUsuario ator, UUID produtoId, String nome, String tipo, BigDecimal fator) {
        UUID lojaId = ator.lojaId();
        ProdutoLinha produto = linha(lojaId, produtoId);
        String n = validarNomeEmbalagem(nome);
        String t = validarTipoEmbalagem(tipo);
        BigDecimal f = validarFator(fator, produto.unidade());
        try {
            jdbc.sql("""
                    insert into produto_embalagem (id, loja_id, produto_id, nome, tipo, fator)
                    values (:id, :l, :p, :n, :t, :f)
                    """).param("id", UUID.randomUUID()).param("l", lojaId).param("p", produtoId)
                    .param("n", n).param("t", t).param("f", f).update();
        } catch (DuplicateKeyException e) {
            throw embalagemDuplicada();
        }
        auditoria.registrar(lojaId, ator.usuarioId(), "EMBALAGEM_CRIADA", "PRODUTO", produtoId.toString(),
                "nome=" + n + " tipo=" + t + " fator=" + f.toPlainString());
        return obter(lojaId, produtoId);
    }

    /** O novo fator vale para recebimentos futuros; os já confirmados guardam o fator da época. */
    @Transactional
    public Produto alterarEmbalagem(SessaoUsuario ator, UUID produtoId, UUID embalagemId, String nome, String tipo,
                                    BigDecimal fator, boolean ativo) {
        UUID lojaId = ator.lojaId();
        ProdutoLinha produto = linha(lojaId, produtoId);
        String n = validarNomeEmbalagem(nome);
        String t = validarTipoEmbalagem(tipo);
        BigDecimal f = validarFator(fator, produto.unidade());
        int linhas;
        try {
            linhas = jdbc.sql("""
                    update produto_embalagem set nome = :n, tipo = :t, fator = :f, ativo = :a
                    where id = :e and produto_id = :p and loja_id = :l
                    """).param("n", n).param("t", t).param("f", f).param("a", ativo)
                    .param("e", embalagemId).param("p", produtoId).param("l", lojaId).update();
        } catch (DuplicateKeyException e) {
            throw embalagemDuplicada();
        }
        if (linhas == 0) {
            throw new NegocioException(HttpStatus.NOT_FOUND, "EMBALAGEM_NAO_ENCONTRADA", "Embalagem não encontrada.");
        }
        auditoria.registrar(lojaId, ator.usuarioId(), "EMBALAGEM_ALTERADA", "PRODUTO", produtoId.toString(),
                "embalagem=" + embalagemId + " nome=" + n + " fator=" + f.toPlainString() + " ativo=" + ativo);
        return obter(lojaId, produtoId);
    }

    // ---------- apoio ----------

    /** Pesável exige unidade de peso e código de balança; o código é guardado sem zeros à esquerda. */
    private static String validarPesavel(Unidade unidade, boolean pesavel, String codigoBalanca) {
        String c = codigoBalanca == null ? "" : codigoBalanca.trim();
        if (!pesavel) {
            if (!c.isEmpty()) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "CODIGO_BALANCA_INVALIDO",
                        "O código de balança só vale para produto pesável.");
            }
            return null;
        }
        if (unidade != Unidade.KG && unidade != Unidade.G) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PESAVEL_UNIDADE_INVALIDA",
                    "Produto pesável deve ser vendido em KG ou G.");
        }
        if (!c.matches("[0-9]{1,10}") || c.matches("0+")) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CODIGO_BALANCA_INVALIDO",
                    "Informe o código de balança (PLU) com 1 a 10 dígitos, diferente de zero.");
        }
        return c.replaceFirst("^0+", "");
    }

    private static String validarNomeEmbalagem(String nome) {
        String n = nome == null ? "" : nome.trim();
        if (n.isEmpty() || n.length() > 40) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "EMBALAGEM_INVALIDA", "Informe o nome da embalagem (até 40 caracteres).");
        }
        return n;
    }

    private static String validarTipoEmbalagem(String tipo) {
        String t = tipo == null ? "" : tipo.trim().toUpperCase();
        if (!t.equals("CX") && !t.equals("PCT")) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "EMBALAGEM_INVALIDA", "O tipo da embalagem é CX (caixa) ou PCT (pacote).");
        }
        return t;
    }

    /** Fator maior que zero, até 3 casas; produto em unidade inteira só aceita fator inteiro. */
    private static BigDecimal validarFator(BigDecimal fator, Unidade unidade) {
        if (fator == null || fator.signum() <= 0 || fator.stripTrailingZeros().scale() > 3
                || fator.compareTo(new BigDecimal("99999999999.999")) > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "FATOR_INVALIDO",
                    "O fator deve ser maior que zero, com no máximo 3 casas decimais.");
        }
        if (unidade.inteira() && fator.stripTrailingZeros().scale() > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "FATOR_INVALIDO",
                    "Produtos em " + unidade + " aceitam apenas fator inteiro.");
        }
        return fator.setScale(3);
    }

    private NegocioException embalagemDuplicada() {
        return new NegocioException(HttpStatus.CONFLICT, "EMBALAGEM_DUPLICADA", "O produto já tem uma embalagem com este nome.");
    }

    private ProdutoLinha linha(UUID lojaId, UUID produtoId) {
        return jdbc.sql("""
                select id, sku, descricao, unidade, preco_atual as preco, ativo, pesavel, codigo_balanca, categoria
                from produto where id = :id and loja_id = :l
                """).param("id", produtoId).param("l", lojaId).query(ProdutoLinha.class).optional()
                .orElseThrow(this::naoEncontrado);
    }

    private Produto completar(UUID lojaId, ProdutoLinha l) {
        List<Codigo> codigos = jdbc.sql("select id, codigo from produto_codigo where produto_id = :p and loja_id = :l order by criado_em, codigo")
                .param("p", l.id()).param("l", lojaId).query(Codigo.class).list();
        return new Produto(l.id(), l.sku(), l.descricao(), l.unidade(), l.preco(), l.ativo(), codigos, l.pesavel(),
                l.codigoBalanca(), embalagens(lojaId, l.id(), false), l.categoria());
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
        if (m.contains("ux_produto_loja_codigo_balanca")) {
            return new NegocioException(HttpStatus.CONFLICT, "CODIGO_BALANCA_DUPLICADO",
                    "Este código de balança já pertence a outro produto.");
        }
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
