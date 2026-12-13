package br.com.mercadinho.api.catalogo;

import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.catalogo.PromocaoMotor.Aplicada;
import br.com.mercadinho.api.catalogo.PromocaoMotor.Regra;
import br.com.mercadinho.api.catalogo.PromocaoMotor.Tipo;
import br.com.mercadinho.api.comum.NegocioException;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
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
 * Promoções da loja (CAT-03): cadastro por vigência, produtos e quantidade mínima, com prioridade e acúmulo. Toda
 * consulta e mudança é filtrada pela loja da sessão e toda mudança é auditada na mesma transação. A regra de preço
 * está em {@link PromocaoMotor}; a venda copia a regra aplicada no item ({@code venda_item_promocao}), de modo que
 * encerrar ou cancelar a promoção depois não altera vendas nem devoluções.
 *
 * <p>Promoção só é editável antes de iniciar; depois, só pode ser encerrada (com motivo). O encerramento vale para
 * instantes posteriores a ele: uma venda de contingência concluída antes continua podendo usar a regra.
 */
@Service
public class PromocaoService {

    public record Promocao(UUID id, String nome, Tipo tipo, BigDecimal valor, BigDecimal quantidadeMinima,
                           int prioridade, boolean acumulavel, OffsetDateTime inicio, OffsetDateTime fim,
                           OffsetDateTime encerradaEm, String motivoEncerramento, String situacao,
                           List<UUID> produtoIds, UUID criadaPor, OffsetDateTime criadaEm) {
    }

    /** Dados de cadastro e de edição. `quantidadeMinima` e `acumulavel` omitidos valem 1 e falso. */
    public record Dados(String nome, Tipo tipo, BigDecimal valor, BigDecimal quantidadeMinima, Integer prioridade,
                        Boolean acumulavel, OffsetDateTime inicio, OffsetDateTime fim, Set<UUID> produtoIds) {
    }

    /** Regra aplicada a uma linha de venda, como ficou gravada na hora da venda. */
    public record AplicacaoRegistrada(UUID promocaoId, int ordem, String nome, Tipo tipo, BigDecimal valorRegra,
                                      BigDecimal quantidadeMinima, int prioridade, boolean acumulavel,
                                      BigDecimal desconto) {
    }

    private record PromocaoLinha(UUID id, String nome, String tipo, BigDecimal valor, BigDecimal quantidadeMinima,
                                 int prioridade, boolean acumulavel, OffsetDateTime inicio, OffsetDateTime fim,
                                 OffsetDateTime encerradaEm, String motivoEncerramento, String situacao,
                                 UUID criadaPor, OffsetDateTime criadaEm) {
    }

    private record RegraLinha(UUID produtoId, UUID id, String nome, String tipo, BigDecimal valor,
                              BigDecimal quantidadeMinima, int prioridade, boolean acumulavel, OffsetDateTime inicio,
                              OffsetDateTime fim, OffsetDateTime encerradaEm, OffsetDateTime criadaEm) {
    }

    private record AplicacaoLinha(UUID vendaItemId, UUID promocaoId, int ordem, String nome, String tipo,
                                  BigDecimal valorRegra, BigDecimal quantidadeMinima, int prioridade,
                                  boolean acumulavel, BigDecimal desconto) {
    }

    static final int MAX_PRODUTOS = 200;
    private static final int LIMITE_PADRAO = 50;
    private static final int LIMITE_MAXIMO = 200;
    private static final BigDecimal MAX_VALOR = new BigDecimal("9999999999.99");
    private static final BigDecimal MAX_QUANTIDADE = new BigDecimal("99999999999.999");

    private static final String SELECT_PROMOCAO = """
            select p.id, p.nome, p.tipo, p.valor, p.quantidade_minima, p.prioridade, p.acumulavel, p.inicio, p.fim,
                   p.encerrada_em, p.motivo_encerramento, p.criada_por, p.criada_em,
                   case when p.encerrada_em is not null and p.encerrada_em <= :agora then
                            (case when p.encerrada_em <= p.inicio then 'CANCELADA' else 'ENCERRADA' end)
                        when :agora >= p.fim then 'ENCERRADA'
                        when :agora < p.inicio then 'AGENDADA'
                        else 'VIGENTE' end as situacao
            from promocao p
            """;

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;

    public PromocaoService(JdbcClient jdbc, AuditoriaService auditoria) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
    }

    // ---------- consultas ----------

    /** Lista as promoções da loja, das mais recentes às mais antigas. Filtros opcionais: situação e produto. */
    @Transactional(readOnly = true)
    public List<Promocao> listar(UUID lojaId, String situacao, UUID produtoId, int limite, int deslocamento) {
        String sit = situacao == null || situacao.isBlank() ? null : situacao.trim().toUpperCase();
        if (sit != null && !Set.of("AGENDADA", "VIGENTE", "ENCERRADA", "CANCELADA").contains(sit)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "SITUACAO_INVALIDA",
                    "A situação deve ser AGENDADA, VIGENTE, ENCERRADA ou CANCELADA.");
        }
        int lim = limite <= 0 ? LIMITE_PADRAO : Math.min(limite, LIMITE_MAXIMO);
        List<PromocaoLinha> linhas = jdbc.sql("select * from (" + SELECT_PROMOCAO + """
                 where p.loja_id = :l and (cast(:prod as uuid) is null or exists (
                       select 1 from promocao_produto pp where pp.promocao_id = p.id and pp.produto_id = :prod))
                ) x where (cast(:sit as varchar) is null or x.situacao = :sit)
                order by x.criada_em desc, x.id limit :lim offset :off
                """).param("agora", OffsetDateTime.now()).param("l", lojaId).param("prod", produtoId).param("sit", sit)
                .param("lim", lim).param("off", Math.max(deslocamento, 0)).query(PromocaoLinha.class).list();
        return completar(lojaId, linhas);
    }

    @Transactional(readOnly = true)
    public Promocao obter(UUID lojaId, UUID id) {
        return completar(lojaId, List.of(linha(lojaId, id))).get(0);
    }

    /**
     * Promoções que o PDV precisa conhecer: as vigentes e as agendadas, ainda não encerradas. O terminal guarda
     * esta lista junto do catálogo e avalia pelo próprio relógio quando está sem rede.
     */
    @Transactional(readOnly = true)
    public List<Promocao> paraPdv(UUID lojaId) {
        OffsetDateTime agora = OffsetDateTime.now();
        List<PromocaoLinha> linhas = jdbc.sql("select * from (" + SELECT_PROMOCAO + """
                 where p.loja_id = :l and p.fim > :agora and (p.encerrada_em is null or p.encerrada_em > :agora)
                ) x order by x.inicio, x.prioridade, x.id
                """).param("agora", agora).param("l", lojaId).query(PromocaoLinha.class).list();
        return completar(lojaId, linhas);
    }

    // ---------- mudanças ----------

    @Transactional
    public Promocao criar(SessaoUsuario ator, Dados dados) {
        UUID lojaId = ator.lojaId();
        Dados d = validar(lojaId, dados);
        OffsetDateTime agora = OffsetDateTime.now();
        if (!d.fim().isAfter(agora)) {
            throw new NegocioException(HttpStatus.UNPROCESSABLE_ENTITY, "PROMOCAO_FIM_NO_PASSADO",
                    "O fim da vigência precisa estar no futuro.");
        }
        if (d.inicio().isBefore(agora.minusMinutes(1))) {
            throw new NegocioException(HttpStatus.UNPROCESSABLE_ENTITY, "PROMOCAO_INICIO_NO_PASSADO",
                    "O início da vigência não pode ser anterior a agora: promoção não vale retroativamente.");
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                insert into promocao (id, loja_id, nome, tipo, valor, quantidade_minima, prioridade, acumulavel,
                                      inicio, fim, criada_por)
                values (:id, :l, :nome, :tipo, :valor, :qmin, :prio, :acum, :ini, :fim, :op)
                """).param("id", id).param("l", lojaId).param("nome", d.nome()).param("tipo", d.tipo().name())
                .param("valor", d.valor()).param("qmin", d.quantidadeMinima()).param("prio", d.prioridade())
                .param("acum", d.acumulavel()).param("ini", d.inicio()).param("fim", d.fim())
                .param("op", ator.usuarioId()).update();
        gravarProdutos(lojaId, id, d.produtoIds());
        auditoria.registrar(lojaId, ator.usuarioId(), "PROMOCAO_CRIADA", "PROMOCAO", id.toString(), resumo(d));
        return obter(lojaId, id);
    }

    /** Edita a promoção ainda não iniciada. Depois do início só é possível encerrar. */
    @Transactional
    public Promocao atualizar(SessaoUsuario ator, UUID id, Dados dados) {
        UUID lojaId = ator.lojaId();
        PromocaoLinha atual = travar(lojaId, id);
        if (!"AGENDADA".equals(atual.situacao())) {
            throw new NegocioException(HttpStatus.CONFLICT, "PROMOCAO_JA_INICIADA",
                    "Só promoções ainda não iniciadas podem ser editadas. Encerre esta e cadastre outra.");
        }
        Dados d = validar(lojaId, dados);
        OffsetDateTime agora = OffsetDateTime.now();
        if (d.inicio().isBefore(agora.minusMinutes(1))) {
            throw new NegocioException(HttpStatus.UNPROCESSABLE_ENTITY, "PROMOCAO_INICIO_NO_PASSADO",
                    "O início da vigência não pode ser anterior a agora: promoção não vale retroativamente.");
        }
        jdbc.sql("""
                update promocao set nome = :nome, tipo = :tipo, valor = :valor, quantidade_minima = :qmin,
                       prioridade = :prio, acumulavel = :acum, inicio = :ini, fim = :fim, atualizada_em = now()
                where id = :id and loja_id = :l
                """).param("id", id).param("l", lojaId).param("nome", d.nome()).param("tipo", d.tipo().name())
                .param("valor", d.valor()).param("qmin", d.quantidadeMinima()).param("prio", d.prioridade())
                .param("acum", d.acumulavel()).param("ini", d.inicio()).param("fim", d.fim()).update();
        jdbc.sql("delete from promocao_produto where promocao_id = :id and loja_id = :l").param("id", id)
                .param("l", lojaId).update();
        gravarProdutos(lojaId, id, d.produtoIds());
        auditoria.registrar(lojaId, ator.usuarioId(), "PROMOCAO_ALTERADA", "PROMOCAO", id.toString(), resumo(d));
        return obter(lojaId, id);
    }

    /**
     * Encerra a promoção vigente agora, ou cancela a agendada. O que já foi vendido não muda. Repetir o pedido de
     * uma promoção já encerrada é recusado.
     */
    @Transactional
    public Promocao encerrar(SessaoUsuario ator, UUID id, String motivo) {
        UUID lojaId = ator.lojaId();
        String m = motivo == null ? "" : motivo.trim();
        if (m.length() < 3 || m.length() > 200) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "MOTIVO_INVALIDO", "Informe o motivo (de 3 a 200 caracteres).");
        }
        PromocaoLinha atual = travar(lojaId, id);
        if (!"AGENDADA".equals(atual.situacao()) && !"VIGENTE".equals(atual.situacao())) {
            throw new NegocioException(HttpStatus.CONFLICT, "PROMOCAO_JA_ENCERRADA", "Esta promoção já está encerrada.");
        }
        jdbc.sql("""
                update promocao set encerrada_em = :agora, encerrada_por = :op, motivo_encerramento = :m,
                       atualizada_em = now()
                where id = :id and loja_id = :l
                """).param("agora", OffsetDateTime.now()).param("op", ator.usuarioId()).param("m", m)
                .param("id", id).param("l", lojaId).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "PROMOCAO_ENCERRADA", "PROMOCAO", id.toString(),
                "situacaoAnterior=" + atual.situacao() + " motivo=" + m);
        return obter(lojaId, id);
    }

    // ---------- uso pela venda ----------

    /** Regras vigentes no instante, por produto. Produtos sem promoção ficam fora do mapa. */
    @Transactional(readOnly = true)
    public Map<UUID, List<Regra>> regrasVigentes(UUID lojaId, Collection<UUID> produtoIds, OffsetDateTime instante) {
        Map<UUID, List<Regra>> mapa = new HashMap<>();
        if (produtoIds.isEmpty()) {
            return mapa;
        }
        jdbc.sql("""
                select pp.produto_id, p.id, p.nome, p.tipo, p.valor, p.quantidade_minima, p.prioridade, p.acumulavel,
                       p.inicio, p.fim, p.encerrada_em, p.criada_em
                from promocao p join promocao_produto pp on pp.promocao_id = p.id and pp.loja_id = p.loja_id
                where p.loja_id = :l and pp.produto_id in (:ids) and p.inicio <= :t and :t < p.fim
                  and (p.encerrada_em is null or :t < p.encerrada_em)
                """).param("l", lojaId).param("ids", produtoIds).param("t", instante).query(RegraLinha.class).list()
                .forEach(r -> mapa.computeIfAbsent(r.produtoId(), k -> new ArrayList<>()).add(new Regra(r.id(), r.nome(),
                        Tipo.valueOf(r.tipo()), r.valor(), r.quantidadeMinima(), r.prioridade(), r.acumulavel(),
                        r.inicio(), r.fim(), r.encerradaEm(), r.criadaEm())));
        return mapa;
    }

    /** Grava as regras aplicadas à linha da venda (parâmetros copiados; imutáveis no banco). */
    public void gravarAplicacoes(UUID lojaId, UUID vendaItemId, List<Aplicada> aplicadas) {
        for (Aplicada a : aplicadas) {
            Regra r = a.regra();
            jdbc.sql("""
                    insert into venda_item_promocao (id, loja_id, venda_item_id, promocao_id, ordem, nome, tipo,
                                                     valor_regra, quantidade_minima, prioridade, acumulavel, desconto)
                    values (:id, :l, :item, :promo, :ordem, :nome, :tipo, :valor, :qmin, :prio, :acum, :desc)
                    """).param("id", UUID.randomUUID()).param("l", lojaId).param("item", vendaItemId)
                    .param("promo", r.id()).param("ordem", a.ordem()).param("nome", r.nome()).param("tipo", r.tipo().name())
                    .param("valor", r.valor()).param("qmin", r.quantidadeMinima()).param("prio", r.prioridade())
                    .param("acum", r.acumulavel()).param("desc", a.desconto()).update();
        }
    }

    /** Regras aplicadas a cada linha da venda, na ordem de aplicação. */
    @Transactional(readOnly = true)
    public Map<UUID, List<AplicacaoRegistrada>> aplicacoesDosItens(UUID lojaId, Collection<UUID> vendaItemIds) {
        Map<UUID, List<AplicacaoRegistrada>> mapa = new HashMap<>();
        if (vendaItemIds.isEmpty()) {
            return mapa;
        }
        jdbc.sql("""
                select venda_item_id, promocao_id, ordem, nome, tipo, valor_regra, quantidade_minima, prioridade,
                       acumulavel, desconto
                from venda_item_promocao where loja_id = :l and venda_item_id in (:ids) order by venda_item_id, ordem
                """).param("l", lojaId).param("ids", vendaItemIds).query(AplicacaoLinha.class).list()
                .forEach(a -> mapa.computeIfAbsent(a.vendaItemId(), k -> new ArrayList<>()).add(new AplicacaoRegistrada(
                        a.promocaoId(), a.ordem(), a.nome(), Tipo.valueOf(a.tipo()), a.valorRegra(), a.quantidadeMinima(),
                        a.prioridade(), a.acumulavel(), a.desconto())));
        return mapa;
    }

    // ---------- apoio ----------

    private PromocaoLinha linha(UUID lojaId, UUID id) {
        return jdbc.sql(SELECT_PROMOCAO + " where p.id = :id and p.loja_id = :l").param("agora", OffsetDateTime.now())
                .param("id", id).param("l", lojaId).query(PromocaoLinha.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "PROMOCAO_NAO_ENCONTRADA",
                        "Promoção não encontrada nesta loja."));
    }

    /** Trava a promoção até o fim da transação (edição e encerramento simultâneos se serializam) e a relê. */
    private PromocaoLinha travar(UUID lojaId, UUID id) {
        jdbc.sql("select id from promocao where id = :id and loja_id = :l for update").param("id", id).param("l", lojaId)
                .query(UUID.class).optional().orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND,
                        "PROMOCAO_NAO_ENCONTRADA", "Promoção não encontrada nesta loja."));
        return linha(lojaId, id);
    }

    private List<Promocao> completar(UUID lojaId, List<PromocaoLinha> linhas) {
        if (linhas.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<UUID>> produtos = new HashMap<>();
        record Par(UUID promocaoId, UUID produtoId) {
        }
        jdbc.sql("select promocao_id, produto_id from promocao_produto where loja_id = :l and promocao_id in (:ids) order by produto_id")
                .param("l", lojaId).param("ids", linhas.stream().map(PromocaoLinha::id).toList()).query(Par.class).list()
                .forEach(p -> produtos.computeIfAbsent(p.promocaoId(), k -> new ArrayList<>()).add(p.produtoId()));
        return linhas.stream().map(l -> new Promocao(l.id(), l.nome(), Tipo.valueOf(l.tipo()), l.valor(),
                l.quantidadeMinima(), l.prioridade(), l.acumulavel(), l.inicio(), l.fim(), l.encerradaEm(),
                l.motivoEncerramento(), l.situacao(), produtos.getOrDefault(l.id(), List.of()), l.criadaPor(),
                l.criadaEm())).toList();
    }

    private void gravarProdutos(UUID lojaId, UUID promocaoId, Set<UUID> produtoIds) {
        for (UUID produtoId : produtoIds) {
            jdbc.sql("insert into promocao_produto (promocao_id, loja_id, produto_id) values (:p, :l, :prod)")
                    .param("p", promocaoId).param("l", lojaId).param("prod", produtoId).update();
        }
    }

    private Dados validar(UUID lojaId, Dados d) {
        String nome = d.nome() == null ? "" : d.nome().trim();
        if (nome.length() < 3 || nome.length() > 80) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "NOME_INVALIDO", "O nome deve ter de 3 a 80 caracteres.");
        }
        if (d.tipo() == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "TIPO_INVALIDO", "Informe o tipo: PERCENTUAL ou PRECO_FIXO.");
        }
        BigDecimal valor = d.valor();
        if (valor == null || valor.signum() <= 0 || valor.stripTrailingZeros().scale() > 2 || valor.compareTo(MAX_VALOR) > 0
                || (d.tipo() == Tipo.PERCENTUAL && valor.compareTo(BigDecimal.valueOf(100)) >= 0)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "VALOR_INVALIDO", d.tipo() == Tipo.PERCENTUAL
                    ? "O percentual deve ser maior que zero e menor que 100, com até 2 casas decimais."
                    : "O preço promocional deve ser maior que zero, com até 2 casas decimais.");
        }
        BigDecimal qmin = d.quantidadeMinima() == null ? BigDecimal.ONE : d.quantidadeMinima();
        if (qmin.signum() <= 0 || qmin.stripTrailingZeros().scale() > 3 || qmin.compareTo(MAX_QUANTIDADE) > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "QUANTIDADE_MINIMA_INVALIDA",
                    "A quantidade mínima deve ser maior que zero, com até 3 casas decimais.");
        }
        int prioridade = d.prioridade() == null ? 100 : d.prioridade();
        if (prioridade < 1 || prioridade > 999) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PRIORIDADE_INVALIDA",
                    "A prioridade deve ficar entre 1 (maior) e 999 (menor).");
        }
        if (d.inicio() == null || d.fim() == null || !d.fim().isAfter(d.inicio())) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "VIGENCIA_INVALIDA",
                    "Informe início e fim da vigência, com o fim depois do início.");
        }
        Set<UUID> produtos = d.produtoIds() == null ? Set.of() : new LinkedHashSet<>(d.produtoIds());
        if (produtos.isEmpty() || produtos.size() > MAX_PRODUTOS || produtos.contains(null)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PRODUTOS_INVALIDOS",
                    "Informe de 1 a " + MAX_PRODUTOS + " produtos.");
        }
        long existentes = jdbc.sql("select count(*) from produto where loja_id = :l and id in (:ids)")
                .param("l", lojaId).param("ids", produtos).query(Long.class).single();
        if (existentes != produtos.size()) {
            throw new NegocioException(HttpStatus.NOT_FOUND, "PRODUTO_NAO_ENCONTRADO",
                    "Algum produto informado não existe nesta loja.");
        }
        return new Dados(nome, d.tipo(), valor.setScale(2), qmin.setScale(3), prioridade, Boolean.TRUE.equals(d.acumulavel()),
                d.inicio(), d.fim(), produtos);
    }

    private static String resumo(Dados d) {
        return "nome=" + d.nome() + " tipo=" + d.tipo() + " valor=" + d.valor().toPlainString() + " qtdMin="
                + d.quantidadeMinima().toPlainString() + " prioridade=" + d.prioridade() + " acumulavel=" + d.acumulavel()
                + " inicio=" + d.inicio() + " fim=" + d.fim() + " produtos=" + d.produtoIds().size();
    }
}
