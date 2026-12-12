package br.com.mercadinho.api.migracao;

import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.catalogo.CatalogoService;
import br.com.mercadinho.api.catalogo.Unidade;
import br.com.mercadinho.api.comum.NegocioException;
import br.com.mercadinho.api.migracao.PlanilhaCarga.Linha;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Carga inicial de produtos e saldos. A simulação aplica as mesmas regras da importação, sem gravar nada.
 * A importação cadastra os produtos novos, mantém o catálogo dos existentes (divergências só são avisadas) e
 * lança o saldo como a diferença entre o inventário da planilha e o saldo atual, de modo que repetir a carga
 * nunca soma duas vezes. Linhas com erro são registradas e não importadas.
 */
@Service
public class CargaInicialService {

    public record Problema(String gravidade, String codigo, String mensagem) {
    }

    public record LinhaAnalise(int linha, String sku, String descricao, String situacao, UUID produtoId,
                               BigDecimal saldoAtual, BigDecimal saldoPlanilha, BigDecimal ajuste,
                               List<Problema> problemas) {
    }

    public record Analise(int totalLinhas, int novos, int existentes, int comErro, int comAviso, int ajustes,
                          BigDecimal saldoAtualTotal, BigDecimal saldoPlanilhaTotal, BigDecimal ajusteTotal,
                          List<LinhaAnalise> linhas) {
    }

    public record ItemCarga(int linha, String sku, String descricao, String situacao, UUID produtoId,
                            BigDecimal saldoAnterior, BigDecimal saldoPlanilha, BigDecimal ajuste,
                            String erroCodigo, String mensagem) {
    }

    public record Carga(UUID id, String chaveCarga, String arquivoNome, UUID operadorId, int totalLinhas,
                        int produtosCriados, int produtosExistentes, int linhasComErro, int ajustesSaldo,
                        OffsetDateTime criadoEm, List<ItemCarga> itens) {
    }

    /** `repetido` é verdadeiro quando a chave, ou o mesmo conteúdo, já tinha uma carga confirmada. */
    public record ResultadoCarga(Carga carga, boolean repetido) {
    }

    private record CargaLinha(UUID id, String chaveCarga, String impressao, String arquivoNome, UUID operadorId,
                              int totalLinhas, int produtosCriados, int produtosExistentes, int linhasComErro,
                              int ajustesSaldo, OffsetDateTime criadoEm) {
    }

    private record ProdutoLinha(UUID id, String descricao, Unidade unidade, BigDecimal preco, boolean ativo) {
    }

    /** Linha já lida e validada, com o que o banco informa sobre o produto. */
    private static final class Item {
        final Linha bruta;
        String sku;
        String descricao;
        Unidade unidade;
        BigDecimal preco;
        BigDecimal saldo;
        final Set<String> codigos = new LinkedHashSet<>();
        final List<Problema> problemas = new ArrayList<>();
        ProdutoLinha existente;
        BigDecimal saldoAtual;
        BigDecimal ajuste;

        Item(Linha bruta) {
            this.bruta = bruta;
        }

        boolean comErro() {
            return problemas.stream().anyMatch(p -> p.gravidade().equals("ERRO"));
        }

        void erro(String codigo, String mensagem) {
            problemas.add(new Problema("ERRO", codigo, mensagem));
        }

        void aviso(String codigo, String mensagem) {
            problemas.add(new Problema("AVISO", codigo, mensagem));
        }
    }

    private static final BigDecimal MAX_SALDO = new BigDecimal("99999999999.999");
    private static final BigDecimal MAX_PRECO = new BigDecimal("999999999999.99");
    private static final Map<String, Unidade> APELIDOS_UNIDADE = Map.of(
            "UND", Unidade.UN, "UNID", Unidade.UN, "UNIDADE", Unidade.UN, "LT", Unidade.L, "LITRO", Unidade.L,
            "QUILO", Unidade.KG, "QUILOGRAMA", Unidade.KG, "CAIXA", Unidade.CX, "PACOTE", Unidade.PCT);

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;
    private final CatalogoService catalogo;

    public CargaInicialService(JdbcClient jdbc, AuditoriaService auditoria, CatalogoService catalogo) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
        this.catalogo = catalogo;
    }

    // ---------- simulação ----------

    /** Mostra, linha a linha, o que a importação faria e onde a planilha diverge do catálogo e do estoque. */
    @Transactional(readOnly = true)
    public Analise simular(UUID lojaId, String csv, Map<String, String> mapeamento) {
        List<Item> itens = analisar(lojaId, PlanilhaCarga.ler(csv, mapeamento));
        return resumir(itens);
    }

    // ---------- importação ----------

    @Transactional
    public ResultadoCarga importar(SessaoUsuario ator, String chave, String arquivoNome, String csv,
                                   Map<String, String> mapeamento) {
        UUID lojaId = ator.lojaId();
        String chaveNorm = chave == null ? "" : chave.trim();
        if (chaveNorm.isEmpty() || chaveNorm.length() > 80) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CHAVE_OPERACAO_INVALIDA",
                    "Informe a chave da carga (até 80 caracteres), gerada uma vez por planilha.");
        }
        String arquivo = arquivoNome == null || arquivoNome.isBlank() ? null : truncar(arquivoNome.trim(), 120);
        List<Linha> linhas = PlanilhaCarga.ler(csv, mapeamento);
        String impressao = impressao(linhas);

        // Uma carga por vez na loja: duas planilhas simultâneas não disputam SKU, código nem saldo.
        jdbc.sql("select 1 from pg_advisory_xact_lock(hashtextextended(:k, 0))").param("k", "carga-inicial:" + lojaId)
                .query(Integer.class).single();

        CargaLinha anterior = jdbc.sql(SELECIONAR_CARGA + " where loja_id = :l and chave_carga = :c")
                .param("l", lojaId).param("c", chaveNorm).query(CargaLinha.class).optional().orElse(null);
        if (anterior != null) {
            if (!anterior.impressao().equals(impressao)) {
                throw new NegocioException(HttpStatus.CONFLICT, "CHAVE_OPERACAO_REUTILIZADA",
                        "Esta chave de carga já foi usada com outra planilha.");
            }
            return new ResultadoCarga(montar(lojaId, anterior), true);
        }
        CargaLinha mesmoConteudo = jdbc.sql(SELECIONAR_CARGA + " where loja_id = :l and impressao = :i")
                .param("l", lojaId).param("i", impressao).query(CargaLinha.class).optional().orElse(null);
        if (mesmoConteudo != null) {
            return new ResultadoCarga(montar(lojaId, mesmoConteudo), true);
        }

        List<Item> itens = analisar(lojaId, linhas);
        Analise resumo = resumir(itens);
        UUID cargaId = UUID.randomUUID();
        jdbc.sql("""
                insert into carga_inicial (id, loja_id, chave_carga, impressao, arquivo_nome, operador_id,
                                           total_linhas, produtos_criados, produtos_existentes, linhas_com_erro,
                                           ajustes_saldo)
                values (:id, :l, :c, :i, :a, :op, :t, :n, :e, :er, :aj)
                """)
                .param("id", cargaId).param("l", lojaId).param("c", chaveNorm).param("i", impressao)
                .param("a", arquivo).param("op", ator.usuarioId()).param("t", resumo.totalLinhas())
                .param("n", resumo.novos()).param("e", resumo.existentes()).param("er", resumo.comErro())
                .param("aj", resumo.ajustes()).update();

        for (Item item : itens) {
            aplicar(ator, cargaId, item);
        }
        auditoria.registrar(lojaId, ator.usuarioId(), "CARGA_INICIAL_IMPORTADA", "CARGA_INICIAL", cargaId.toString(),
                "linhas=" + resumo.totalLinhas() + " criados=" + resumo.novos() + " existentes="
                        + resumo.existentes() + " erros=" + resumo.comErro() + " ajustes=" + resumo.ajustes()
                        + " chave=" + chaveNorm);
        return new ResultadoCarga(obter(lojaId, cargaId), false);
    }

    private void aplicar(SessaoUsuario ator, UUID cargaId, Item item) {
        UUID lojaId = ator.lojaId();
        UUID itemId = UUID.randomUUID();
        if (item.comErro()) {
            Problema primeiro = item.problemas.stream().filter(p -> p.gravidade().equals("ERRO")).findFirst().orElseThrow();
            String mensagem = item.problemas.stream().filter(p -> p.gravidade().equals("ERRO"))
                    .map(Problema::mensagem).reduce((a, b) -> a + " " + b).orElse("");
            gravarItem(itemId, lojaId, cargaId, item, "ERRO", null, null, null, null, primeiro.codigo(), mensagem);
            return;
        }
        UUID produtoId;
        String situacao;
        if (item.existente == null) {
            produtoId = catalogo.criar(ator, item.sku, item.descricao, item.unidade, item.preco, item.codigos).id();
            situacao = "CRIADO";
        } else {
            produtoId = item.existente.id();
            situacao = "EXISTENTE";
            Set<String> atuais = new LinkedHashSet<>(jdbc.sql(
                    "select codigo from produto_codigo where produto_id = :p and loja_id = :l")
                    .param("p", produtoId).param("l", lojaId).query(String.class).list());
            for (String codigo : item.codigos) {
                if (!atuais.contains(codigo)) {
                    catalogo.adicionarCodigo(ator, produtoId, codigo);
                }
            }
        }
        BigDecimal anterior = null;
        BigDecimal ajuste = null;
        if (item.saldo != null) {
            // Trava o saldo do produto e recalcula a diferença sobre o valor travado: venda ou recebimento
            // simultâneo não deixa o estoque diferente do inventário informado.
            jdbc.sql("""
                    insert into estoque_saldo (produto_id, loja_id, quantidade) values (:p, :l, 0)
                    on conflict (produto_id) do nothing
                    """).param("p", produtoId).param("l", lojaId).update();
            anterior = jdbc.sql("select quantidade from estoque_saldo where produto_id = :p for update")
                    .param("p", produtoId).query(BigDecimal.class).single();
            ajuste = item.saldo.subtract(anterior);
            if (ajuste.signum() != 0) {
                jdbc.sql("""
                        insert into estoque_movimento (id, loja_id, produto_id, tipo, quantidade, origem_tipo,
                                                       origem_id, operador_id)
                        values (:id, :l, :p, 'CARGA_INICIAL', :q, 'CARGA_INICIAL_ITEM', :o, :op)
                        """)
                        .param("id", UUID.randomUUID()).param("l", lojaId).param("p", produtoId).param("q", ajuste)
                        .param("o", itemId).param("op", ator.usuarioId()).update();
                jdbc.sql("update estoque_saldo set quantidade = quantidade + :q, atualizado_em = now() where produto_id = :p")
                        .param("q", ajuste).param("p", produtoId).update();
            }
        }
        gravarItem(itemId, lojaId, cargaId, item, situacao, produtoId, anterior, item.saldo, ajuste, null, null);
    }

    private void gravarItem(UUID id, UUID lojaId, UUID cargaId, Item item, String situacao, UUID produtoId,
                            BigDecimal anterior, BigDecimal saldo, BigDecimal ajuste, String erroCodigo, String mensagem) {
        jdbc.sql("""
                insert into carga_inicial_item (id, loja_id, carga_id, linha, sku, descricao, situacao, produto_id,
                                                saldo_anterior, saldo_planilha, ajuste, erro_codigo, mensagem)
                values (:id, :l, :c, :linha, :sku, :d, :s, :p, :ant, :sal, :aj, :ec, :m)
                """)
                .param("id", id).param("l", lojaId).param("c", cargaId).param("linha", item.bruta.numero())
                .param("sku", truncar(item.bruta.sku(), 80)).param("d", truncar(item.bruta.descricao(), 200))
                .param("s", situacao).param("p", produtoId).param("ant", anterior).param("sal", saldo)
                .param("aj", ajuste).param("ec", erroCodigo).param("m", mensagem == null ? null : truncar(mensagem, 500))
                .update();
    }

    // ---------- consulta ----------

    @Transactional(readOnly = true)
    public Carga obter(UUID lojaId, UUID cargaId) {
        CargaLinha c = jdbc.sql(SELECIONAR_CARGA + " where id = :id and loja_id = :l")
                .param("id", cargaId).param("l", lojaId).query(CargaLinha.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "CARGA_NAO_ENCONTRADA",
                        "Carga não encontrada."));
        return montar(lojaId, c);
    }

    @Transactional(readOnly = true)
    public List<Carga> listar(UUID lojaId) {
        return jdbc.sql(SELECIONAR_CARGA + " where loja_id = :l order by criado_em desc, id limit 100")
                .param("l", lojaId).query(CargaLinha.class).list().stream()
                .map(c -> new Carga(c.id(), c.chaveCarga(), c.arquivoNome(), c.operadorId(), c.totalLinhas(),
                        c.produtosCriados(), c.produtosExistentes(), c.linhasComErro(), c.ajustesSaldo(),
                        c.criadoEm(), List.of()))
                .toList();
    }

    private static final String SELECIONAR_CARGA = """
            select id, chave_carga, impressao, arquivo_nome, operador_id, total_linhas, produtos_criados,
                   produtos_existentes, linhas_com_erro, ajustes_saldo, criado_em
            from carga_inicial""";

    private Carga montar(UUID lojaId, CargaLinha c) {
        List<ItemCarga> itens = jdbc.sql("""
                select linha, sku, descricao, situacao, produto_id, saldo_anterior, saldo_planilha, ajuste,
                       erro_codigo, mensagem
                from carga_inicial_item where carga_id = :c and loja_id = :l order by linha
                """).param("c", c.id()).param("l", lojaId).query(ItemCarga.class).list();
        return new Carga(c.id(), c.chaveCarga(), c.arquivoNome(), c.operadorId(), c.totalLinhas(),
                c.produtosCriados(), c.produtosExistentes(), c.linhasComErro(), c.ajustesSaldo(), c.criadoEm(), itens);
    }

    // ---------- análise ----------

    private List<Item> analisar(UUID lojaId, List<Linha> linhas) {
        List<Item> itens = linhas.stream().map(this::validar).toList();
        validarDuplicidadesNaPlanilha(itens);
        for (Item item : itens) {
            if (item.sku != null) {
                confrontarComBanco(lojaId, item);
            }
        }
        return itens;
    }

    private Item validar(Linha l) {
        Item i = new Item(l);
        if (l.sku().isEmpty() || l.sku().length() > 40) {
            i.erro("SKU_INVALIDO", "Informe o SKU com até 40 caracteres.");
        } else {
            i.sku = l.sku();
        }
        if (l.descricao().isEmpty() || l.descricao().length() > 160) {
            i.erro("DESCRICAO_INVALIDA", "Informe a descrição com até 160 caracteres.");
        } else {
            i.descricao = l.descricao();
        }
        String un = l.unidade().trim().toUpperCase();
        try {
            i.unidade = APELIDOS_UNIDADE.containsKey(un) ? APELIDOS_UNIDADE.get(un) : Unidade.valueOf(un);
        } catch (IllegalArgumentException e) {
            i.erro("UNIDADE_INVALIDA", "Unidade \"" + l.unidade() + "\" não reconhecida (use UN, KG, G, L, ML, CX ou PCT).");
        }
        try {
            BigDecimal p = PlanilhaCarga.numero(l.preco());
            if (p.signum() <= 0 || p.stripTrailingZeros().scale() > 2 || p.compareTo(MAX_PRECO) > 0) {
                throw new NumberFormatException();
            }
            i.preco = p.setScale(2);
        } catch (NumberFormatException e) {
            i.erro("PRECO_INVALIDO", "O preço deve ser maior que zero, com no máximo 2 casas decimais.");
        }
        if (l.saldo().isEmpty()) {
            i.aviso("SALDO_NAO_INFORMADO", "Sem saldo na planilha: o estoque desta linha não será alterado.");
        } else {
            try {
                BigDecimal s = PlanilhaCarga.numero(l.saldo());
                if (s.signum() < 0 || s.stripTrailingZeros().scale() > 3 || s.compareTo(MAX_SALDO) > 0) {
                    throw new NumberFormatException();
                }
                if (i.unidade != null && i.unidade.inteira() && s.stripTrailingZeros().scale() > 0) {
                    i.erro("SALDO_INVALIDO", "Produtos em " + i.unidade + " aceitam apenas saldo inteiro.");
                } else {
                    i.saldo = s.setScale(3);
                }
            } catch (NumberFormatException e) {
                i.erro("SALDO_INVALIDO", "O saldo não pode ser negativo e aceita no máximo 3 casas decimais.");
            }
        }
        if (!l.codigos().isEmpty()) {
            for (String c : l.codigos().split("[|,\\s]+")) {
                if (c.isEmpty() || c.equalsIgnoreCase(l.sku())) {
                    continue; // o SKU já identifica o produto
                }
                if (c.length() > 64) {
                    i.erro("CODIGO_INVALIDO", "Código de barras com mais de 64 caracteres.");
                } else {
                    i.codigos.add(c);
                }
            }
        }
        return i;
    }

    /** O mesmo SKU ou código em duas linhas: a primeira vale, as demais viram erro. */
    private void validarDuplicidadesNaPlanilha(List<Item> itens) {
        Map<String, Integer> skus = new HashMap<>();
        for (Item i : itens) {
            if (i.sku != null) {
                Integer primeira = skus.putIfAbsent(i.sku.toLowerCase(), i.bruta.numero());
                if (primeira != null) {
                    i.erro("SKU_DUPLICADO_NA_PLANILHA", "SKU repetido na planilha (já aparece na linha " + primeira + ").");
                }
            }
        }
        Map<String, Integer> codigos = new HashMap<>();
        for (Item i : itens) {
            for (String c : i.codigos) {
                Integer primeira = codigos.putIfAbsent(c, i.bruta.numero());
                if (primeira != null && primeira != i.bruta.numero()) {
                    i.erro("CODIGO_DUPLICADO_NA_PLANILHA", "Código " + c + " repetido na planilha (já aparece na linha "
                            + primeira + ").");
                }
                Integer comoSku = skus.get(c.toLowerCase());
                if (comoSku != null && comoSku != i.bruta.numero()) {
                    i.erro("CODIGO_IGUAL_A_SKU", "O código " + c + " é o SKU de outro produto (linha " + comoSku + ").");
                }
            }
        }
    }

    private void confrontarComBanco(UUID lojaId, Item i) {
        i.existente = jdbc.sql("""
                select id, descricao, unidade, preco_atual as preco, ativo
                from produto where loja_id = :l and lower(sku) = lower(:s)
                """).param("l", lojaId).param("s", i.sku).query(ProdutoLinha.class).optional().orElse(null);
        UUID donoSku = i.existente == null ? null : i.existente.id();

        if (i.existente == null) {
            boolean comoCodigo = jdbc.sql("select exists (select 1 from produto_codigo where loja_id = :l and codigo = :s)")
                    .param("l", lojaId).param("s", i.sku).query(Boolean.class).single();
            if (comoCodigo) {
                i.erro("SKU_EM_USO_COMO_CODIGO", "O SKU " + i.sku + " já é código de barras de outro produto.");
            }
        } else {
            if (!i.existente.ativo()) {
                i.erro("PRODUTO_INATIVO", "O produto está inativo no catálogo; reative-o antes da carga.");
            }
            if (i.unidade != null && i.unidade != i.existente.unidade()) {
                i.erro("UNIDADE_DIVERGENTE", "Unidade da planilha (" + i.unidade + ") difere da do catálogo ("
                        + i.existente.unidade() + "); o saldo não seria comparável.");
            }
            if (i.descricao != null && !i.descricao.equalsIgnoreCase(i.existente.descricao().trim())) {
                i.aviso("DESCRICAO_DIVERGENTE", "Descrição do catálogo \"" + i.existente.descricao()
                        + "\" mantida; a planilha traz \"" + i.descricao + "\".");
            }
            if (i.preco != null && i.preco.compareTo(i.existente.preco()) != 0) {
                i.aviso("PRECO_DIVERGENTE", "Preço do catálogo " + i.existente.preco().toPlainString()
                        + " mantido; a planilha traz " + i.preco.toPlainString() + ". Altere pelo cadastro de preços.");
            }
        }
        for (String c : i.codigos) {
            UUID dono = jdbc.sql("select produto_id from produto_codigo where loja_id = :l and codigo = :c")
                    .param("l", lojaId).param("c", c).query(UUID.class).optional().orElse(null);
            if (dono != null && !dono.equals(donoSku)) {
                i.erro("CODIGO_EM_USO", "O código " + c + " já pertence a outro produto da loja.");
            }
            UUID skuDe = jdbc.sql("select id from produto where loja_id = :l and lower(sku) = lower(:c)")
                    .param("l", lojaId).param("c", c).query(UUID.class).optional().orElse(null);
            if (skuDe != null && !skuDe.equals(donoSku)) {
                i.erro("CODIGO_EM_USO", "O código " + c + " é o SKU de outro produto da loja.");
            }
        }
        i.saldoAtual = i.existente == null ? BigDecimal.ZERO.setScale(3)
                : jdbc.sql("select coalesce((select quantidade from estoque_saldo where produto_id = :p), 0)")
                        .param("p", i.existente.id()).query(BigDecimal.class).single();
        if (i.saldo != null) {
            i.ajuste = i.saldo.subtract(i.saldoAtual);
            if (i.existente != null && i.ajuste.signum() != 0) {
                i.aviso("SALDO_DIVERGENTE", "Saldo atual " + i.saldoAtual.toPlainString() + ", inventário "
                        + i.saldo.toPlainString() + ": ajuste de " + i.ajuste.toPlainString() + ".");
            }
        }
    }

    private Analise resumir(List<Item> itens) {
        List<LinhaAnalise> linhas = new ArrayList<>();
        int novos = 0;
        int existentes = 0;
        int erros = 0;
        int avisos = 0;
        int ajustes = 0;
        BigDecimal atualTotal = BigDecimal.ZERO;
        BigDecimal planilhaTotal = BigDecimal.ZERO;
        for (Item i : itens) {
            String situacao;
            if (i.comErro()) {
                situacao = "ERRO";
                erros++;
            } else {
                situacao = i.existente == null ? "NOVO" : "EXISTENTE";
                if (i.existente == null) {
                    novos++;
                } else {
                    existentes++;
                }
                if (i.problemas.stream().anyMatch(p -> p.gravidade().equals("AVISO"))) {
                    avisos++;
                }
                if (i.saldo != null) {
                    atualTotal = atualTotal.add(i.saldoAtual);
                    planilhaTotal = planilhaTotal.add(i.saldo);
                    if (i.ajuste.signum() != 0) {
                        ajustes++;
                    }
                }
            }
            boolean ok = !i.comErro();
            linhas.add(new LinhaAnalise(i.bruta.numero(), i.bruta.sku(), i.bruta.descricao(), situacao,
                    i.existente == null ? null : i.existente.id(), ok && i.saldo != null ? i.saldoAtual : null,
                    i.saldo, ok ? i.ajuste : null, List.copyOf(i.problemas)));
        }
        return new Analise(itens.size(), novos, existentes, erros, avisos, ajustes, atualTotal, planilhaTotal,
                planilhaTotal.subtract(atualTotal), linhas);
    }

    // ---------- apoio ----------

    /** Resumo estável do conteúdo; a ordem das linhas e as maiúsculas do SKU não alteram o resultado. */
    private static String impressao(List<Linha> linhas) {
        String base = String.join("\n", linhas.stream().map(Linha::canonica).sorted().toList());
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(base.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String truncar(String valor, int max) {
        return valor.length() <= max ? valor : valor.substring(0, max);
    }
}
