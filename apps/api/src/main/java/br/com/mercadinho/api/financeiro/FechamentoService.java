package br.com.mercadinho.api.financeiro;

import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.comum.NegocioException;
import br.com.mercadinho.api.financeiro.ApuracaoFinanceiraService.Apuracao;
import br.com.mercadinho.api.financeiro.ApuracaoFinanceiraService.Conferencia;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Fechamento financeiro (FIN-04). Fechar grava uma fotografia imutável da apuração (competência, caixa, conferências
 * e margem) e passa a recusar lançamentos diretos com data no período ({@link PeriodoFinanceiro}); correções entram
 * como ajustes auditados, ligados ao fechamento e lançados no período em que acontecem. Fechar e reabrir exigem
 * permissão e justificativa e são serializados por loja, e a mesma chave de operação repetida devolve o resultado
 * original sem fechar duas vezes.
 */
@Service
public class FechamentoService {

    public static final Set<String> CRITERIOS = Set.of(CustoHistorico.CUSTO_MEDIO, CustoHistorico.ULTIMA_COMPRA);
    public static final Set<String> CLASSES_DESPESA = Set.of("OPERACIONAL", "ADMINISTRATIVA", "FINANCEIRA", "TRIBUTARIA", "OUTRA");
    public static final Set<String> CLASSES_AJUSTE = Set.of("RECEITA", "CUSTO_MERCADORIA", "TAXA", "PERDA",
            "DESPESA_OPERACIONAL", "DESPESA_ADMINISTRATIVA", "DESPESA_FINANCEIRA", "DESPESA_TRIBUTARIA", "DESPESA_OUTRA");
    private static final BigDecimal MAX_VALOR = new BigDecimal("99999999999.99");
    private static final int LIMITE_PADRAO = 50;
    private static final int LIMITE_MAXIMO = 200;

    public record Politica(String criterioCusto, UUID atualizadoPor, OffsetDateTime atualizadoEm) {
    }

    public record ClasseDespesa(String categoria, String classe, UUID atualizadoPor, OffsetDateTime atualizadoEm) {
    }

    public record Ajuste(UUID id, UUID fechamentoId, String classe, BigDecimal valor, String descricao,
                         String justificativa, LocalDate dataLancamento, UUID operadorId, OffsetDateTime criadoEm) {
    }

    public record Resumo(UUID id, int numero, LocalDate de, LocalDate ate, String status, String criterioCusto,
                         boolean divergenciasAceitas, BigDecimal receitaLiquida, BigDecimal custoMercadoria,
                         BigDecimal lucroBruto, BigDecimal resultado, OffsetDateTime fechadoEm,
                         OffsetDateTime reabertoEm) {
    }

    public record Fechamento(UUID id, int numero, LocalDate de, LocalDate ate, String status, String criterioCusto,
                             String justificativa, boolean divergenciasAceitas, BigDecimal receitaLiquida,
                             BigDecimal custoMercadoria, BigDecimal lucroBruto, BigDecimal resultado, UUID fechadoPor,
                             OffsetDateTime fechadoEm, UUID reabertoPor, OffsetDateTime reabertoEm,
                             String reaberturaJustificativa, Apuracao apuracao, List<Ajuste> ajustes) {
    }

    public record ResultadoFechamento(Fechamento fechamento, boolean repetido) {
    }

    public record ResultadoAjuste(Ajuste ajuste, boolean repetido) {
    }

    private record Linha(UUID id, int numero, LocalDate de, LocalDate ate, String status, String criterioCusto,
                         String justificativa, boolean divergenciasAceitas, String impressao, String apuracao,
                         BigDecimal receitaLiquida, BigDecimal custoMercadoria, BigDecimal lucroBruto,
                         BigDecimal resultado, UUID fechadoPor, OffsetDateTime fechadoEm, UUID reabertoPor,
                         OffsetDateTime reabertoEm, String reaberturaJustificativa, String reaberturaChave,
                         String reaberturaImpressao) {
    }

    private static final String SELECT = """
            select id, numero, de, ate, status, criterio_custo, justificativa, divergencias_aceitas, impressao,
                   cast(apuracao as text) as apuracao, receita_liquida, custo_mercadoria, lucro_bruto, resultado,
                   fechado_por, fechado_em, reaberto_por, reaberto_em, reabertura_justificativa, reabertura_chave,
                   reabertura_impressao
            from fechamento_financeiro
            """;

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;
    private final ApuracaoFinanceiraService apuracoes;
    private final PeriodoFinanceiro periodos;
    private final ObjectMapper json;

    public FechamentoService(JdbcClient jdbc, AuditoriaService auditoria, ApuracaoFinanceiraService apuracoes,
                             PeriodoFinanceiro periodos, ObjectMapper json) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
        this.apuracoes = apuracoes;
        this.periodos = periodos;
        this.json = json;
    }

    // ---------- política de custo e classificação das despesas ----------

    public Politica politica(UUID lojaId) {
        return jdbc.sql("select criterio_custo, atualizado_por, atualizado_em from financeiro_politica where loja_id = :l")
                .param("l", lojaId).query(Politica.class).optional().orElse(new Politica(CustoHistorico.CUSTO_MEDIO, null, null));
    }

    /** Define o critério de custo. Vale para as próximas apurações; fechamentos já feitos guardam o que usaram. */
    @Transactional
    public Politica definirCriterio(SessaoUsuario ator, String criterio) {
        String c = criterio == null ? "" : criterio.trim().toUpperCase();
        if (!CRITERIOS.contains(c)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CRITERIO_INVALIDO",
                    "Critério de custo inválido; use " + String.join(" ou ", new java.util.TreeSet<>(CRITERIOS)) + ".");
        }
        periodos.bloquearParaFechamento(ator.lojaId());
        String anterior = politica(ator.lojaId()).criterioCusto();
        jdbc.sql("""
                insert into financeiro_politica (loja_id, criterio_custo, atualizado_por) values (:l, :c, :u)
                on conflict (loja_id) do update set criterio_custo = :c, atualizado_por = :u, atualizado_em = now()
                """).param("l", ator.lojaId()).param("c", c).param("u", ator.usuarioId()).update();
        auditoria.registrar(ator.lojaId(), ator.usuarioId(), "FINANCEIRO_CRITERIO_CUSTO", "LOJA", ator.lojaId().toString(),
                "criterio=" + c + " anterior=" + (anterior == null ? "-" : anterior));
        return politica(ator.lojaId());
    }

    public List<ClasseDespesa> classes(UUID lojaId) {
        return jdbc.sql("""
                select categoria, classe, atualizado_por, atualizado_em from financeiro_despesa_classe
                where loja_id = :l order by categoria
                """).param("l", lojaId).query(ClasseDespesa.class).list();
    }

    /** Classifica uma categoria de despesa; categoria vazia vale para a despesa sem categoria. */
    @Transactional
    public ClasseDespesa classificar(SessaoUsuario ator, String categoria, String classe) {
        String cat = categoria == null ? "" : categoria.trim().toLowerCase();
        if (cat.length() > 40) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CATEGORIA_INVALIDA", "Categoria acima de 40 caracteres.");
        }
        String cl = classe == null ? "" : classe.trim().toUpperCase();
        if (!CLASSES_DESPESA.contains(cl)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CLASSE_INVALIDA",
                    "Classe inválida; use uma destas: " + String.join(", ", new java.util.TreeSet<>(CLASSES_DESPESA)) + ".");
        }
        periodos.bloquearParaFechamento(ator.lojaId());
        // Reclassificar muda a apuração de períodos ainda abertos; os fechados guardam a fotografia.
        jdbc.sql("""
                insert into financeiro_despesa_classe (loja_id, categoria, classe, atualizado_por) values (:l, :c, :cl, :u)
                on conflict (loja_id, categoria) do update set classe = :cl, atualizado_por = :u, atualizado_em = now()
                """).param("l", ator.lojaId()).param("c", cat).param("cl", cl).param("u", ator.usuarioId()).update();
        auditoria.registrar(ator.lojaId(), ator.usuarioId(), "FINANCEIRO_CLASSE_DESPESA", "CATEGORIA", cat.isEmpty() ? "-" : cat,
                "classe=" + cl);
        return jdbc.sql("""
                select categoria, classe, atualizado_por, atualizado_em from financeiro_despesa_classe
                where loja_id = :l and categoria = :c
                """).param("l", ator.lojaId()).param("c", cat).query(ClasseDespesa.class).single();
    }

    // ---------- fechar ----------

    @Transactional
    public ResultadoFechamento fechar(SessaoUsuario ator, LocalDate de, LocalDate ate, String chave, String justificativa,
                                      boolean aceitarDivergencias) {
        UUID lojaId = ator.lojaId();
        String chaveNorm = chaveValida(chave);
        String just = justificativaValida(justificativa, "JUSTIFICATIVA_OBRIGATORIA", "do fechamento");
        ApuracaoFinanceiraService.validarPeriodo(de, ate);
        periodos.bloquearParaFechamento(lojaId);
        String impressao = hash("FECHAR|" + de + "|" + ate + "|" + just + "|" + aceitarDivergencias);
        Linha existente = jdbc.sql(SELECT + " where loja_id = :l and chave_operacao = :c").param("l", lojaId)
                .param("c", chaveNorm).query(Linha.class).optional().orElse(null);
        if (existente != null) {
            if (!impressao.equals(existente.impressao())) {
                throw new NegocioException(HttpStatus.CONFLICT, "CHAVE_OPERACAO_REUTILIZADA",
                        "Esta chave de operação já foi usada com outro conteúdo.");
            }
            return new ResultadoFechamento(montar(existente), true);
        }
        var sobreposto = jdbc.sql("""
                select numero, de, ate from fechamento_financeiro
                where loja_id = :l and status = 'FECHADO' and de <= :ate and ate >= :de limit 1
                """).param("l", lojaId).param("de", de).param("ate", ate)
                .query((rs, i) -> "fechamento " + rs.getInt("numero") + " (" + rs.getObject("de", LocalDate.class) + " a "
                        + rs.getObject("ate", LocalDate.class) + ")").optional();
        if (sobreposto.isPresent()) {
            throw new NegocioException(HttpStatus.CONFLICT, "PERIODO_JA_FECHADO",
                    "O período se sobrepõe ao " + sobreposto.get() + ". Reabra-o antes de fechar de novo.");
        }

        Apuracao a = apuracoes.apurar(lojaId, de, ate);
        if (!a.pendencias().isEmpty()) {
            throw new NegocioException(HttpStatus.UNPROCESSABLE_ENTITY, "FECHAMENTO_COM_PENDENCIAS",
                    a.pendencias().stream().map(p -> p.mensagem()).collect(Collectors.joining(" ")));
        }
        List<Conferencia> divergentes = a.conferencias().stream().filter(c -> c.diferenca().signum() != 0).toList();
        if (!divergentes.isEmpty() && !aceitarDivergencias) {
            throw new NegocioException(HttpStatus.UNPROCESSABLE_ENTITY, "FECHAMENTO_COM_DIVERGENCIAS",
                    "O período não reconcilia: " + divergentes.stream().map(c -> c.codigo() + " (" + c.diferenca().toPlainString() + ")")
                            .collect(Collectors.joining(", ")) + ". Resolva ou feche com aceitarDivergencias e a justificativa.");
        }
        int numero = jdbc.sql("select coalesce(max(numero), 0) + 1 from fechamento_financeiro where loja_id = :l")
                .param("l", lojaId).query(Integer.class).single();
        UUID id = UUID.randomUUID();
        var comp = a.competencia();
        jdbc.sql("""
                insert into fechamento_financeiro (id, loja_id, numero, de, ate, criterio_custo, justificativa,
                    divergencias_aceitas, chave_operacao, impressao, apuracao, receita_liquida, custo_mercadoria,
                    lucro_bruto, resultado, fechado_por)
                values (:id, :l, :n, :de, :ate, :cc, :j, :da, :chave, :imp, cast(:ap as jsonb), :rl, :cm, :lb, :r, :u)
                """).param("id", id).param("l", lojaId).param("n", numero).param("de", de).param("ate", ate)
                .param("cc", a.criterioCusto()).param("j", just).param("da", !divergentes.isEmpty())
                .param("chave", chaveNorm).param("imp", impressao).param("ap", serializar(a))
                .param("rl", comp.receitaLiquida()).param("cm", comp.custoMercadoria()).param("lb", comp.lucroBruto())
                .param("r", comp.resultado()).param("u", ator.usuarioId()).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "FECHAMENTO_FINANCEIRO", "FECHAMENTO", id.toString(),
                "numero=" + numero + " periodo=" + de + ".." + ate + " criterio=" + a.criterioCusto()
                        + " receitaLiquida=" + comp.receitaLiquida().toPlainString() + " resultado=" + comp.resultado().toPlainString()
                        + " divergencias=" + divergentes.size() + " chave=" + chaveNorm);
        return new ResultadoFechamento(obter(lojaId, id), false);
    }

    // ---------- reabrir ----------

    /** Reabre o fechamento, só o mais recente: o período volta a aceitar lançamentos diretos. A fotografia permanece. */
    @Transactional
    public ResultadoFechamento reabrir(SessaoUsuario ator, UUID fechamentoId, String chave, String justificativa) {
        UUID lojaId = ator.lojaId();
        String chaveNorm = chaveValida(chave);
        String just = justificativaValida(justificativa, "JUSTIFICATIVA_OBRIGATORIA", "da reabertura");
        periodos.bloquearParaFechamento(lojaId);
        Linha linha = jdbc.sql(SELECT + " where id = :id and loja_id = :l for update").param("id", fechamentoId)
                .param("l", lojaId).query(Linha.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "FECHAMENTO_NAO_ENCONTRADO",
                        "Fechamento não encontrado."));
        String impressao = hash("REABRIR|" + fechamentoId + "|" + just);
        if (chaveNorm.equals(linha.reaberturaChave())) {
            if (!impressao.equals(linha.reaberturaImpressao())) {
                throw new NegocioException(HttpStatus.CONFLICT, "CHAVE_OPERACAO_REUTILIZADA",
                        "Esta chave de operação já foi usada com outro conteúdo.");
            }
            return new ResultadoFechamento(montar(linha), true);
        }
        if (!"FECHADO".equals(linha.status())) {
            throw new NegocioException(HttpStatus.CONFLICT, "FECHAMENTO_NAO_VIGENTE", "Este fechamento já foi reaberto.");
        }
        Integer posteriores = jdbc.sql("""
                select count(*) from fechamento_financeiro where loja_id = :l and status = 'FECHADO' and de > :ate
                """).param("l", lojaId).param("ate", linha.ate()).query(Integer.class).single();
        if (posteriores > 0) {
            throw new NegocioException(HttpStatus.CONFLICT, "REABRIR_MAIS_RECENTE_PRIMEIRO",
                    "Há fechamento de período posterior: reabra primeiro o mais recente.");
        }
        jdbc.sql("""
                update fechamento_financeiro set status = 'REABERTO', reaberto_por = :u, reaberto_em = now(),
                    reabertura_justificativa = :j, reabertura_chave = :c, reabertura_impressao = :imp
                where id = :id and loja_id = :l
                """).param("u", ator.usuarioId()).param("j", just).param("c", chaveNorm).param("imp", impressao)
                .param("id", fechamentoId).param("l", lojaId).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "FECHAMENTO_REABERTO", "FECHAMENTO", fechamentoId.toString(),
                "numero=" + linha.numero() + " periodo=" + linha.de() + ".." + linha.ate() + " chave=" + chaveNorm);
        return new ResultadoFechamento(obter(lojaId, fechamentoId), false);
    }

    // ---------- ajuste auditado ----------

    /** Lança um ajuste ligado ao fechamento vigente; o valor entra na apuração do dia em que é lançado. */
    @Transactional
    public ResultadoAjuste ajustar(SessaoUsuario ator, UUID fechamentoId, String chave, String classe, BigDecimal valor,
                                   String descricao, String justificativa) {
        UUID lojaId = ator.lojaId();
        String chaveNorm = chaveValida(chave);
        String cl = classe == null ? "" : classe.trim().toUpperCase();
        if (!CLASSES_AJUSTE.contains(cl)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CLASSE_INVALIDA",
                    "Classe do ajuste inválida; use uma destas: " + String.join(", ", new java.util.TreeSet<>(CLASSES_AJUSTE)) + ".");
        }
        if (valor == null || valor.signum() == 0 || valor.scale() > 2 && valor.stripTrailingZeros().scale() > 2
                || valor.abs().compareTo(MAX_VALOR) > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "VALOR_INVALIDO",
                    "Informe um valor diferente de zero, com até 2 casas decimais.");
        }
        BigDecimal v = valor.setScale(2);
        String desc = descricao == null ? "" : descricao.trim();
        if (desc.length() < 3 || desc.length() > 120) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "DESCRICAO_INVALIDA", "Informe a descrição do ajuste (3 a 120 caracteres).");
        }
        String just = justificativaValida(justificativa, "JUSTIFICATIVA_OBRIGATORIA", "do ajuste");
        periodos.bloquearParaFechamento(lojaId);
        String impressao = hash("AJUSTE|" + fechamentoId + "|" + cl + "|" + v.toPlainString() + "|" + desc + "|" + just);
        var existente = jdbc.sql("select id, impressao from fechamento_financeiro_ajuste where loja_id = :l and chave_operacao = :c")
                .param("l", lojaId).param("c", chaveNorm)
                .query((rs, i) -> new String[]{rs.getString("id"), rs.getString("impressao")}).optional();
        if (existente.isPresent()) {
            if (!impressao.equals(existente.get()[1])) {
                throw new NegocioException(HttpStatus.CONFLICT, "CHAVE_OPERACAO_REUTILIZADA",
                        "Esta chave de operação já foi usada com outro conteúdo.");
            }
            return new ResultadoAjuste(ajuste(lojaId, UUID.fromString(existente.get()[0])), true);
        }
        Linha f = jdbc.sql(SELECT + " where id = :id and loja_id = :l").param("id", fechamentoId).param("l", lojaId)
                .query(Linha.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "FECHAMENTO_NAO_ENCONTRADO", "Fechamento não encontrado."));
        if (!"FECHADO".equals(f.status())) {
            throw new NegocioException(HttpStatus.CONFLICT, "FECHAMENTO_NAO_VIGENTE",
                    "O fechamento foi reaberto: corrija o período com lançamentos diretos e feche de novo.");
        }
        UUID id = UUID.randomUUID();
        LocalDate hoje = apuracoes.hoje(lojaId);
        jdbc.sql("""
                insert into fechamento_financeiro_ajuste (id, loja_id, fechamento_id, classe, valor, descricao, justificativa,
                    data_lancamento, chave_operacao, impressao, operador_id)
                values (:id, :l, :f, :c, :v, :d, :j, :dl, :chave, :imp, :u)
                """).param("id", id).param("l", lojaId).param("f", fechamentoId).param("c", cl).param("v", v).param("d", desc)
                .param("j", just).param("dl", hoje).param("chave", chaveNorm).param("imp", impressao)
                .param("u", ator.usuarioId()).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "FECHAMENTO_AJUSTE", "FECHAMENTO", fechamentoId.toString(),
                "numero=" + f.numero() + " classe=" + cl + " valor=" + v.toPlainString() + " lancadoEm=" + hoje
                        + " ajuste=" + id + " chave=" + chaveNorm);
        return new ResultadoAjuste(ajuste(lojaId, id), false);
    }

    // ---------- consulta ----------

    public List<Resumo> listar(UUID lojaId, int limite, int deslocamento) {
        int lim = limite < 1 ? LIMITE_PADRAO : Math.min(limite, LIMITE_MAXIMO);
        return jdbc.sql("""
                select id, numero, de, ate, status, criterio_custo, divergencias_aceitas, receita_liquida, custo_mercadoria,
                       lucro_bruto, resultado, fechado_em, reaberto_em
                from fechamento_financeiro where loja_id = :l order by numero desc limit :lim offset :off
                """).param("l", lojaId).param("lim", lim).param("off", Math.max(0, deslocamento))
                .query(Resumo.class).list();
    }

    public Fechamento obter(UUID lojaId, UUID id) {
        Linha l = jdbc.sql(SELECT + " where id = :id and loja_id = :l").param("id", id).param("l", lojaId)
                .query(Linha.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "FECHAMENTO_NAO_ENCONTRADO", "Fechamento não encontrado."));
        return montar(l);
    }

    private Fechamento montar(Linha l) {
        Apuracao apuracao;
        try {
            apuracao = json.readValue(l.apuracao(), Apuracao.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Fotografia do fechamento " + l.id() + " ilegível", e);
        }
        List<Ajuste> ajustes = jdbc.sql("""
                select id, fechamento_id, classe, valor, descricao, justificativa, data_lancamento, operador_id, criado_em
                from fechamento_financeiro_ajuste where fechamento_id = :f order by criado_em, id
                """).param("f", l.id()).query(Ajuste.class).list();
        return new Fechamento(l.id(), l.numero(), l.de(), l.ate(), l.status(), l.criterioCusto(), l.justificativa(),
                l.divergenciasAceitas(), l.receitaLiquida(), l.custoMercadoria(), l.lucroBruto(), l.resultado(),
                l.fechadoPor(), l.fechadoEm(), l.reabertoPor(), l.reabertoEm(), l.reaberturaJustificativa(), apuracao, ajustes);
    }

    private Ajuste ajuste(UUID lojaId, UUID id) {
        return jdbc.sql("""
                select id, fechamento_id, classe, valor, descricao, justificativa, data_lancamento, operador_id, criado_em
                from fechamento_financeiro_ajuste where id = :id and loja_id = :l
                """).param("id", id).param("l", lojaId).query(Ajuste.class).single();
    }

    // ---------- validações e utilitários ----------

    private String serializar(Apuracao a) {
        try {
            return json.writeValueAsString(a);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Não foi possível guardar a fotografia do fechamento", e);
        }
    }

    private static String chaveValida(String chave) {
        String c = chave == null ? "" : chave.trim();
        if (c.isEmpty() || c.length() > 80) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CHAVE_OPERACAO_INVALIDA",
                    "Informe a chave de operação (1 a 80 caracteres).");
        }
        return c;
    }

    private static String justificativaValida(String texto, String codigo, String de) {
        String t = texto == null ? "" : texto.trim();
        if (t.length() < 10 || t.length() > 300) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, codigo,
                    "Informe a justificativa " + de + " (10 a 300 caracteres).");
        }
        return t;
    }

    private static String hash(String base) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(base.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
