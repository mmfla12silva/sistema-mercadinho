package br.com.mercadinho.api.estoque;

import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.catalogo.Unidade;
import br.com.mercadinho.api.comum.NegocioException;
import br.com.mercadinho.api.configuracao.ConfiguracaoService;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Contagem, perdas e ajustes de estoque. O pedido é registrado com motivo e fica pendente; só a aprovação
 * (permissão AJUSTE_APROVAR) grava o movimento e altera o saldo, na mesma transação.
 *
 * <p>Concorrência com vendas: o movimento aplica a <b>variação</b> medida no registro (contada menos o saldo
 * do sistema naquele instante), e não o valor contado como saldo final. Assim, vendas e recebimentos
 * lançados entre a contagem e a aprovação são preservados. A atualização trava a linha do saldo, a mesma
 * que qualquer lançamento de estoque atualiza, e a decisão trava o pedido: duas aprovações simultâneas do
 * mesmo ajuste geram um único movimento. O saldo pode ficar negativo (política do piloto, a mesma da venda);
 * com `mercadinho.estoque.permitir-saldo-negativo=false`, a aprovação que o negativaria é recusada.
 */
@Service
public class AjusteEstoqueService {

    public static final Set<String> TIPOS = Set.of("CONTAGEM", "PERDA", "AJUSTE");
    public static final Set<String> STATUS = Set.of("PENDENTE", "APROVADO", "REJEITADO", "SEM_DIVERGENCIA");

    /** `saldoAtual` é o saldo no momento da consulta; `saldoSistema`, o do registro da contagem.
     * `exigeAlcadaSuperior` é a regra guardada no registro; `solicitanteNome`, o nome de quem pediu. */
    public record Ajuste(UUID id, String chaveOperacao, String tipo, String status, UUID produtoId, String sku,
                         String descricao, Unidade unidade, BigDecimal saldoSistema, BigDecimal quantidadeContada,
                         BigDecimal variacao, BigDecimal saldoAtual, String motivo, UUID solicitanteId,
                         OffsetDateTime criadoEm, UUID decisorId, OffsetDateTime decididoEm, String decisaoMotivo,
                         UUID movimentoId, boolean exigeAlcadaSuperior, String solicitanteNome) {
    }

    /** `repetido` é verdadeiro quando o reenvio devolve o pedido já registrado (registro) ou já decidido. */
    public record Resultado(Ajuste ajuste, boolean repetido) {
    }

    private record ProdutoLinha(UUID id, Unidade unidade, BigDecimal precoAtual) {
    }

    private record ExistenteLinha(UUID id, String impressao) {
    }

    private record DecisaoLinha(UUID id, String tipo, String status, UUID produtoId, BigDecimal variacao,
                                UUID solicitanteId, boolean exigeAlcadaSuperior) {
    }

    private static final BigDecimal MAX_QUANTIDADE = new BigDecimal("99999999999.999");
    private static final int LIMITE_PADRAO = 50;
    private static final int LIMITE_MAXIMO = 200;

    private static final String SELECT_AJUSTE = """
            select a.id, a.chave_operacao, a.tipo, a.status, a.produto_id, p.sku, p.descricao, p.unidade,
                   a.saldo_sistema, a.quantidade_contada, a.variacao, coalesce(s.quantidade, 0) as saldo_atual,
                   a.motivo, a.solicitante_id, a.criado_em, a.decisor_id, a.decidido_em, a.decisao_motivo,
                   a.movimento_id, a.exige_alcada_superior, u.nome as solicitante_nome
            from ajuste_estoque a
            join produto p on p.id = a.produto_id
            left join usuario u on u.id = a.solicitante_id
            left join estoque_saldo s on s.produto_id = a.produto_id
            """;

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;
    private final ConfiguracaoService configuracao;
    private final LoteService lotes;
    private final boolean permitirSaldoNegativo;

    public AjusteEstoqueService(JdbcClient jdbc, AuditoriaService auditoria, ConfiguracaoService configuracao,
                                LoteService lotes,
                                @Value("${mercadinho.estoque.permitir-saldo-negativo:true}") boolean permitirSaldoNegativo) {
        this.lotes = lotes;
        this.permitirSaldoNegativo = permitirSaldoNegativo;
        this.jdbc = jdbc;
        this.auditoria = auditoria;
        this.configuracao = configuracao;
    }

    // ---------- registro ----------

    /**
     * CONTAGEM: `quantidade` é a quantidade física encontrada (zero ou mais). PERDA: quantidade perdida, maior
     * que zero. AJUSTE: variação com sinal, diferente de zero. Contagem igual ao saldo não precisa de aprovação.
     */
    @Transactional
    public Resultado registrar(SessaoUsuario ator, String chave, String tipo, UUID produtoId, BigDecimal quantidade,
                               String motivo) {
        UUID lojaId = ator.lojaId();
        String chaveNorm = chave == null ? "" : chave.trim();
        if (chaveNorm.isEmpty() || chaveNorm.length() > 80) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CHAVE_OPERACAO_INVALIDA",
                    "Informe a chave da operação (até 80 caracteres), gerada uma vez por pedido.");
        }
        if (tipo == null || !TIPOS.contains(tipo)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "TIPO_INVALIDO", "O tipo deve ser CONTAGEM, PERDA ou AJUSTE.");
        }
        if (produtoId == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PRODUTO_OBRIGATORIO", "Informe o produto.");
        }
        String motivoNorm = motivo == null ? "" : motivo.trim();
        if (motivoNorm.length() < 3 || motivoNorm.length() > 200) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "MOTIVO_INVALIDO",
                    "Informe o motivo, de 3 a 200 caracteres.");
        }
        BigDecimal qtd = validarQuantidade(tipo, quantidade);
        ProdutoLinha produto = jdbc.sql("select id, unidade, preco_atual from produto where id = :id and loja_id = :l")
                .param("id", produtoId).param("l", lojaId).query(ProdutoLinha.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "PRODUTO_NAO_ENCONTRADO",
                        "Produto não encontrado nesta loja."));
        if (produto.unidade().inteira() && qtd.stripTrailingZeros().scale() > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "QUANTIDADE_INVALIDA",
                    "Produtos em " + produto.unidade() + " aceitam apenas quantidade inteira.");
        }
        String impressao = impressao(tipo, produtoId, qtd, motivoNorm);

        BigDecimal saldoSistema = jdbc.sql("select quantidade from estoque_saldo where produto_id = :p and loja_id = :l")
                .param("p", produtoId).param("l", lojaId).query(BigDecimal.class).optional()
                .orElse(BigDecimal.ZERO.setScale(3));
        boolean contagem = tipo.equals("CONTAGEM");
        BigDecimal variacao = switch (tipo) {
            case "CONTAGEM" -> qtd.subtract(saldoSistema);
            case "PERDA" -> qtd.negate();
            default -> qtd;
        };
        String status = variacao.signum() == 0 ? "SEM_DIVERGENCIA" : "PENDENTE";
        // Alçada da loja no momento do registro: o pedido guarda se exige ALCADA_SUPERIOR e mantém essa regra até a decisão.
        BigDecimal alcada = configuracao.politica(lojaId).ajusteLimite();
        boolean exigeAlcadaSuperior = alcada != null
                && variacao.abs().multiply(produto.precoAtual()).setScale(2, java.math.RoundingMode.HALF_UP).compareTo(alcada) > 0;

        UUID id = UUID.randomUUID();
        // A chave única (loja, chave) garante um só pedido por operação, inclusive em reenvios simultâneos.
        int criado = jdbc.sql("""
                insert into ajuste_estoque (id, loja_id, chave_operacao, impressao, tipo, status, produto_id,
                                            saldo_sistema, quantidade_contada, variacao, motivo, solicitante_id, exige_alcada_superior)
                values (:id, :l, :chave, :imp, :tipo, :status, :p, :saldo, :contada, :var, :motivo, :op, :alcada)
                on conflict (loja_id, chave_operacao) do nothing
                """)
                .param("id", id).param("l", lojaId).param("chave", chaveNorm).param("imp", impressao)
                .param("tipo", tipo).param("status", status).param("p", produtoId).param("saldo", saldoSistema)
                .param("contada", contagem ? qtd : null).param("var", variacao).param("motivo", motivoNorm)
                .param("op", ator.usuarioId()).param("alcada", exigeAlcadaSuperior).update();
        if (criado == 0) {
            ExistenteLinha existente = jdbc.sql("select id, impressao from ajuste_estoque where loja_id = :l and chave_operacao = :c")
                    .param("l", lojaId).param("c", chaveNorm).query(ExistenteLinha.class).single();
            if (!existente.impressao().equals(impressao)) {
                throw new NegocioException(HttpStatus.CONFLICT, "CHAVE_OPERACAO_REUTILIZADA",
                        "Esta chave de operação já foi usada com outro conteúdo.");
            }
            return new Resultado(obter(lojaId, existente.id()), true);
        }
        auditoria.registrar(lojaId, ator.usuarioId(), "AJUSTE_ESTOQUE_REGISTRADO", "AJUSTE_ESTOQUE", id.toString(),
                "tipo=" + tipo + " produto=" + produtoId + " saldoSistema=" + saldoSistema.toPlainString()
                        + " variacao=" + variacao.toPlainString() + " status=" + status);
        return new Resultado(obter(lojaId, id), false);
    }

    // ---------- decisão ----------

    /** Aprova e lança o movimento. Reenvio da aprovação de um ajuste já aprovado devolve o original. */
    @Transactional
    public Resultado aprovar(SessaoUsuario ator, UUID ajusteId) {
        UUID lojaId = ator.lojaId();
        DecisaoLinha a = travar(lojaId, ajusteId);
        switch (a.status()) {
            case "APROVADO" -> {
                return new Resultado(obter(lojaId, ajusteId), true);
            }
            case "REJEITADO" -> throw new NegocioException(HttpStatus.CONFLICT, "AJUSTE_JA_REJEITADO",
                    "Este ajuste já foi rejeitado.");
            case "SEM_DIVERGENCIA" -> throw new NegocioException(HttpStatus.CONFLICT, "AJUSTE_SEM_DIVERGENCIA",
                    "A contagem confere com o saldo; não há o que aprovar.");
            default -> { }
        }
        if (a.exigeAlcadaSuperior() && !ator.permissoes().contains(Permissao.ALCADA_SUPERIOR)) {
            throw new NegocioException(HttpStatus.FORBIDDEN, "ALCADA_SUPERIOR_NECESSARIA",
                    "Este ajuste passa da alçada da loja e só pode ser aprovado por quem tem alçada superior.");
        }
        // Segregação (decisão padrão da loja): quem pediu o ajuste não o aprova, salvo com alçada superior (autoaprovação auditada).
        boolean autoaprovado = ator.usuarioId().equals(a.solicitanteId());
        if (autoaprovado && !ator.permissoes().contains(Permissao.ALCADA_SUPERIOR)) {
            throw new NegocioException(HttpStatus.FORBIDDEN, "APROVACAO_PROPRIA_PROIBIDA",
                    "Quem pediu o ajuste não pode aprová-lo. Peça a outra pessoa com permissão de aprovar, ou a quem tem alçada superior.");
        }
        // Garante a linha do saldo e a trava: vendas e recebimentos do produto esperam até a transação acabar.
        jdbc.sql("insert into estoque_saldo (produto_id, loja_id, quantidade) values (:p, :l, 0) on conflict (produto_id) do nothing")
                .param("p", a.produtoId()).param("l", lojaId).update();
        BigDecimal antes = jdbc.sql("select quantidade from estoque_saldo where produto_id = :p and loja_id = :l for update")
                .param("p", a.produtoId()).param("l", lojaId).query(BigDecimal.class).single();
        BigDecimal depois = antes.add(a.variacao());
        if (depois.signum() < 0 && !permitirSaldoNegativo) {
            // Saldo negativo é permitido por padrão (política do piloto, a mesma da venda); desligado, o ajuste é barrado.
            throw new NegocioException(HttpStatus.CONFLICT, "SALDO_INSUFICIENTE",
                    "O ajuste deixaria o saldo negativo (saldo atual " + antes.toPlainString() + ", variação "
                            + a.variacao().toPlainString() + "). Rejeite e refaça a contagem.");
        }
        UUID movimentoId = UUID.randomUUID();
        jdbc.sql("""
                insert into estoque_movimento (id, loja_id, produto_id, tipo, quantidade, origem_tipo, origem_id, operador_id)
                values (:id, :l, :p, :tipo, :q, 'AJUSTE_ESTOQUE', :o, :op)
                """)
                .param("id", movimentoId).param("l", lojaId).param("p", a.produtoId())
                .param("tipo", a.tipo().equals("PERDA") ? "PERDA" : "AJUSTE").param("q", a.variacao())
                .param("o", a.id()).param("op", ator.usuarioId()).update();
        if (a.variacao().signum() < 0) {
            // A baixa (perda ou ajuste negativo) também sai pelo primeiro vencimento. O ajuste é regularização do
            // que já está no estoque, então não é barrado por lote vencido (a perda de vencidos precisa passar).
            lotes.gravarRazao(lojaId, movimentoId,
                    lotes.alocarSaida(lojaId, a.produtoId(), List.of(a.variacao().negate()), false).get(0), -1);
        }
        jdbc.sql("update estoque_saldo set quantidade = :q, atualizado_em = now() where produto_id = :p")
                .param("q", depois).param("p", a.produtoId()).update();
        jdbc.sql("""
                update ajuste_estoque set status = 'APROVADO', decisor_id = :op, decidido_em = now(), movimento_id = :m
                where id = :id and loja_id = :l
                """)
                .param("op", ator.usuarioId()).param("m", movimentoId).param("id", a.id()).param("l", lojaId).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "AJUSTE_ESTOQUE_APROVADO", "AJUSTE_ESTOQUE", a.id().toString(),
                "tipo=" + a.tipo() + " produto=" + a.produtoId() + " variacao=" + a.variacao().toPlainString()
                        + " saldoAntes=" + antes.toPlainString() + " saldoDepois=" + depois.toPlainString()
                        + " movimento=" + movimentoId + " solicitante=" + a.solicitanteId()
                        + (autoaprovado ? " autoaprovado=true" : ""));
        return new Resultado(obter(lojaId, a.id()), false);
    }

    /** Rejeita sem alterar saldo nem gerar movimento. Exige motivo. */
    @Transactional
    public Resultado rejeitar(SessaoUsuario ator, UUID ajusteId, String motivo) {
        UUID lojaId = ator.lojaId();
        String motivoNorm = motivo == null ? "" : motivo.trim();
        if (motivoNorm.length() < 3 || motivoNorm.length() > 200) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "MOTIVO_INVALIDO",
                    "Informe o motivo da rejeição, de 3 a 200 caracteres.");
        }
        DecisaoLinha a = travar(lojaId, ajusteId);
        switch (a.status()) {
            case "REJEITADO" -> {
                return new Resultado(obter(lojaId, ajusteId), true);
            }
            case "APROVADO" -> throw new NegocioException(HttpStatus.CONFLICT, "AJUSTE_JA_APROVADO",
                    "Este ajuste já foi aprovado e lançado no estoque.");
            case "SEM_DIVERGENCIA" -> throw new NegocioException(HttpStatus.CONFLICT, "AJUSTE_SEM_DIVERGENCIA",
                    "A contagem confere com o saldo; não há o que rejeitar.");
            default -> { }
        }
        jdbc.sql("""
                update ajuste_estoque set status = 'REJEITADO', decisor_id = :op, decidido_em = now(), decisao_motivo = :m
                where id = :id and loja_id = :l
                """)
                .param("op", ator.usuarioId()).param("m", motivoNorm).param("id", a.id()).param("l", lojaId).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "AJUSTE_ESTOQUE_REJEITADO", "AJUSTE_ESTOQUE", a.id().toString(),
                "tipo=" + a.tipo() + " produto=" + a.produtoId() + " variacao=" + a.variacao().toPlainString()
                        + " solicitante=" + a.solicitanteId());
        return new Resultado(obter(lojaId, a.id()), false);
    }

    /** Trava o pedido: decisões simultâneas do mesmo ajuste ficam em fila e a segunda vê o resultado da primeira. */
    private DecisaoLinha travar(UUID lojaId, UUID ajusteId) {
        return jdbc.sql("""
                select id, tipo, status, produto_id, variacao, solicitante_id, exige_alcada_superior
                from ajuste_estoque where id = :id and loja_id = :l for update
                """).param("id", ajusteId).param("l", lojaId).query(DecisaoLinha.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "AJUSTE_NAO_ENCONTRADO",
                        "Ajuste não encontrado."));
    }

    // ---------- consulta ----------

    @Transactional(readOnly = true)
    public Ajuste obter(UUID lojaId, UUID id) {
        return jdbc.sql(SELECT_AJUSTE + " where a.id = :id and a.loja_id = :l")
                .param("id", id).param("l", lojaId).query(Ajuste.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "AJUSTE_NAO_ENCONTRADO",
                        "Ajuste não encontrado."));
    }

    @Transactional(readOnly = true)
    public List<Ajuste> listar(UUID lojaId, String status, UUID produtoId, int limite, int deslocamento) {
        if (status != null && !STATUS.contains(status)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "STATUS_INVALIDO",
                    "O status deve ser PENDENTE, APROVADO, REJEITADO ou SEM_DIVERGENCIA.");
        }
        return jdbc.sql(SELECT_AJUSTE + """
                 where a.loja_id = :l and (cast(:st as varchar) is null or a.status = :st)
                   and (cast(:p as uuid) is null or a.produto_id = :p)
                 order by a.criado_em desc, a.id limit :lim offset :off
                """)
                .param("l", lojaId).param("st", status).param("p", produtoId)
                .param("lim", limite <= 0 ? LIMITE_PADRAO : Math.min(limite, LIMITE_MAXIMO))
                .param("off", Math.max(deslocamento, 0)).query(Ajuste.class).list();
    }

    // ---------- apoio ----------

    private static BigDecimal validarQuantidade(String tipo, BigDecimal q) {
        boolean ok = q != null && q.stripTrailingZeros().scale() <= 3 && q.abs().compareTo(MAX_QUANTIDADE) <= 0
                && switch (tipo) {
                    case "CONTAGEM" -> q.signum() >= 0;
                    case "PERDA" -> q.signum() > 0;
                    default -> q.signum() != 0;
                };
        if (!ok) {
            String regra = switch (tipo) {
                case "CONTAGEM" -> "A quantidade contada deve ser zero ou mais";
                case "PERDA" -> "A quantidade perdida deve ser maior que zero";
                default -> "O ajuste deve ser diferente de zero (positivo soma, negativo subtrai)";
            };
            throw new NegocioException(HttpStatus.BAD_REQUEST, "QUANTIDADE_INVALIDA", regra + ", com até 3 casas decimais.");
        }
        return q.setScale(3);
    }

    private static String impressao(String tipo, UUID produtoId, BigDecimal qtd, String motivo) {
        String base = tipo + "\n" + produtoId + "\n" + qtd.toPlainString() + "\n" + motivo;
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(base.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
