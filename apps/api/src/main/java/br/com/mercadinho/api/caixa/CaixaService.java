package br.com.mercadinho.api.caixa;

import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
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
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Turno de caixa por terminal, fundo inicial, suprimentos e sangrias.
 *
 * <p><b>Regra de turno:</b> no máximo um turno aberto por terminal e um por operador, garantido por índices
 * únicos parciais no banco (aberturas simultâneas: uma vence, a outra recebe 409).
 *
 * <p><b>Saldo:</b> soma dos movimentos CONFIRMADOS (fundo e suprimentos somam, sangrias subtraem). Todo
 * lançamento trava a linha do turno, então movimentos e decisões do mesmo turno são serializados e o saldo
 * nunca fica negativo.
 *
 * <p><b>Autorização:</b> sangria até o limite configurado é lançada na hora; acima dele fica PENDENTE, sem
 * efeito no saldo, até alguém com CAIXA_AUTORIZAR aprovar (a aprovação grava autorizador e o saldo antes e
 * depois) ou rejeitar.
 */
@Service
public class CaixaService {

    public static final Set<String> STATUS_TURNO = Set.of("ABERTO", "FECHADO");
    public static final Set<String> STATUS_MOVIMENTO = Set.of("CONFIRMADO", "PENDENTE", "REJEITADO");
    public static final Set<String> TIPOS_MOVIMENTO = Set.of("FUNDO_INICIAL", "SUPRIMENTO", "SANGRIA", "VENDA", "DEVOLUCAO",
            "RECEBIMENTO", "ESTORNO_RECEB");

    /** Saldo e totais consideram só movimentos confirmados; `sangriasPendentes` conta as aguardando autorização. */
    public record Turno(UUID id, String terminal, UUID operadorId, String status, BigDecimal fundoInicial,
                        OffsetDateTime abertoEm, OffsetDateTime fechadoEm, BigDecimal saldo,
                        BigDecimal totalSuprimentos, BigDecimal totalSangrias, int sangriasPendentes) {
    }

    public record Movimento(UUID id, UUID turnoId, String tipo, String status, BigDecimal valor, String motivo,
                            UUID operadorId, boolean exigiuAutorizacao, UUID autorizadorId,
                            OffsetDateTime decididoEm, String decisaoMotivo, BigDecimal saldoAntes,
                            BigDecimal saldoDepois, OffsetDateTime criadoEm) {
    }

    /** `repetido` é verdadeiro quando o reenvio devolve o que já havia sido registrado ou decidido. */
    public record ResultadoTurno(Turno turno, boolean repetido) {
    }

    public record ResultadoMovimento(Movimento movimento, boolean repetido) {
    }

    private record TurnoTrava(UUID id, UUID operadorId, String status) {
    }

    private record ExistenteLinha(UUID id, String impressao) {
    }

    /**
     * Composição do numerário do turno (só movimentos confirmados). `esperado` = fundo + vendas em dinheiro
     * + suprimentos - sangrias - devoluções + recebimentos de contas a receber (FIN-03, líquidos de estornos).
     * Os totais de cartão e Pix não entram no numerário: servem à
     * conferência com a maquininha e o extrato.
     */
    public record Conciliacao(UUID turnoId, String status, BigDecimal fundoInicial, BigDecimal totalVendas,
                              BigDecimal totalSuprimentos, BigDecimal totalSangrias, BigDecimal totalDevolucoes,
                              BigDecimal totalRecebimentos, BigDecimal esperado, int sangriasPendentes, BigDecimal totalCartaoDebito,
                              BigDecimal totalCartaoCredito, BigDecimal totalPix, BigDecimal toleranciaDiferenca) {
    }

    public record Fechamento(UUID id, UUID turnoId, UUID operadorId, BigDecimal fundoInicial, BigDecimal totalVendas,
                             BigDecimal totalSuprimentos, BigDecimal totalSangrias, BigDecimal totalDevolucoes,
                             BigDecimal totalRecebimentos, BigDecimal esperado, BigDecimal contado, BigDecimal diferenca, String justificativa,
                             BigDecimal totalCartaoDebito, BigDecimal totalCartaoCredito, BigDecimal totalPix,
                             OffsetDateTime fechadoEm) {
    }

    public record ResultadoFechamento(Fechamento fechamento, boolean repetido) {
    }

    private static final BigDecimal MAX_VALOR = new BigDecimal("9999999999.99");
    private static final int LIMITE_PADRAO = 50;
    private static final int LIMITE_MAXIMO = 200;

    private static final String SELECT_TURNO = """
            select t.id, t.terminal, t.operador_id, t.status, t.fundo_inicial, t.aberto_em, t.fechado_em,
                   coalesce(sum(case when m.status = 'CONFIRMADO' and m.tipo in ('SANGRIA', 'DEVOLUCAO', 'ESTORNO_RECEB') then -m.valor
                                     when m.status = 'CONFIRMADO' then m.valor end), 0) as saldo,
                   coalesce(sum(case when m.status = 'CONFIRMADO' and m.tipo = 'SUPRIMENTO' then m.valor end), 0) as total_suprimentos,
                   coalesce(sum(case when m.status = 'CONFIRMADO' and m.tipo = 'SANGRIA' then m.valor end), 0) as total_sangrias,
                   cast(count(*) filter (where m.status = 'PENDENTE') as integer) as sangrias_pendentes
            from turno_caixa t
            left join caixa_movimento m on m.turno_id = t.id
            """;
    private static final String GROUP_TURNO = " group by t.id";

    private static final String SELECT_MOVIMENTO = """
            select id, turno_id, tipo, status, valor, motivo, operador_id, exigiu_autorizacao, autorizador_id,
                   decidido_em, decisao_motivo, saldo_antes, saldo_depois, criado_em
            from caixa_movimento
            """;

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;
    private final ConfiguracaoService configuracao;
    private final BigDecimal toleranciaFechamento;

    public CaixaService(JdbcClient jdbc, AuditoriaService auditoria, ConfiguracaoService configuracao,
                        @Value("${mercadinho.caixa.tolerancia-diferenca-fechamento:0.00}") BigDecimal toleranciaFechamento) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
        this.configuracao = configuracao;
        this.toleranciaFechamento = toleranciaFechamento.abs();
    }

    public BigDecimal toleranciaFechamento() {
        return toleranciaFechamento;
    }

    /** Limite de sangria sem autorização vigente na loja (política da loja; o valor de application.yml é só o padrão). */
    public BigDecimal limiteSemAutorizacao(UUID lojaId) {
        return configuracao.politica(lojaId).sangriaLimite();
    }

    // ---------- abertura ----------

    /** Abre o turno do operador da sessão no terminal, com o fundo inicial. Reenvio com a mesma chave devolve o original. */
    @Transactional
    public ResultadoTurno abrir(SessaoUsuario ator, String chave, String terminal, BigDecimal fundoInicial) {
        UUID lojaId = ator.lojaId();
        String chaveNorm = chave(chave);
        String terminalNorm = terminal == null ? "" : terminal.trim();
        if (terminalNorm.isEmpty() || terminalNorm.length() > 40) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "TERMINAL_INVALIDO",
                    "Informe o terminal (até 40 caracteres).");
        }
        BigDecimal fundo = valor(fundoInicial, true, "O fundo inicial deve ser zero ou mais");
        String impressao = impressao("TURNO", ator.usuarioId().toString(), terminalNorm.toLowerCase(), fundo.toPlainString());

        UUID id = UUID.randomUUID();
        int criado;
        try {
            criado = jdbc.sql("""
                    insert into turno_caixa (id, loja_id, chave_operacao, impressao, terminal, operador_id, fundo_inicial)
                    values (:id, :l, :chave, :imp, :t, :op, :fundo)
                    on conflict (loja_id, chave_operacao) do nothing
                    """)
                    .param("id", id).param("l", lojaId).param("chave", chaveNorm).param("imp", impressao)
                    .param("t", terminalNorm).param("op", ator.usuarioId()).param("fundo", fundo).update();
        } catch (DuplicateKeyException e) {
            String causa = String.valueOf(e.getMostSpecificCause().getMessage());
            if (causa.contains("ux_turno_terminal_aberto")) {
                throw new NegocioException(HttpStatus.CONFLICT, "TERMINAL_COM_TURNO_ABERTO",
                        "Já existe um turno aberto neste terminal. Feche-o antes de abrir outro.");
            }
            if (causa.contains("ux_turno_operador_aberto")) {
                throw new NegocioException(HttpStatus.CONFLICT, "OPERADOR_COM_TURNO_ABERTO",
                        "Você já tem um turno aberto. Feche-o antes de abrir outro.");
            }
            throw e;
        }
        if (criado == 0) {
            ExistenteLinha existente = jdbc.sql("select id, impressao from turno_caixa where loja_id = :l and chave_operacao = :c")
                    .param("l", lojaId).param("c", chaveNorm).query(ExistenteLinha.class).single();
            if (!existente.impressao().equals(impressao)) {
                throw conflitoChave();
            }
            return new ResultadoTurno(obterTurno(lojaId, existente.id()), true);
        }
        // Reenvio já foi devolvido acima; só uma abertura nova passa pela regra de terminal (a transação desfaz o turno).
        configuracao.conferirTerminalParaTurno(lojaId, terminalNorm);
        jdbc.sql("""
                insert into caixa_movimento (id, loja_id, turno_id, tipo, status, valor, operador_id, saldo_antes, saldo_depois)
                values (:id, :l, :t, 'FUNDO_INICIAL', 'CONFIRMADO', :v, :op, 0, :v)
                """)
                .param("id", UUID.randomUUID()).param("l", lojaId).param("t", id).param("v", fundo)
                .param("op", ator.usuarioId()).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "CAIXA_TURNO_ABERTO", "TURNO_CAIXA", id.toString(),
                "terminal=" + terminalNorm + " fundoInicial=" + fundo.toPlainString());
        return new ResultadoTurno(obterTurno(lojaId, id), false);
    }

    // ---------- movimentos ----------

    /** Suprimento: entrada de dinheiro no turno, lançada na hora. Só o operador do turno lança. */
    @Transactional
    public ResultadoMovimento suprir(SessaoUsuario ator, UUID turnoId, String chave, BigDecimal valor, String motivo) {
        return lancar(ator, turnoId, "SUPRIMENTO", chave, valor, motivo);
    }

    /** Sangria: saída de dinheiro. Até o limite é lançada na hora; acima dele fica pendente de autorização. */
    @Transactional
    public ResultadoMovimento sangrar(SessaoUsuario ator, UUID turnoId, String chave, BigDecimal valor, String motivo) {
        return lancar(ator, turnoId, "SANGRIA", chave, valor, motivo);
    }

    private ResultadoMovimento lancar(SessaoUsuario ator, UUID turnoId, String tipo, String chave, BigDecimal valorBruto,
                                      String motivo) {
        UUID lojaId = ator.lojaId();
        String chaveNorm = chave(chave);
        String motivoNorm = motivo(motivo, "MOTIVO_INVALIDO", "Informe o motivo, de 3 a 200 caracteres.");
        BigDecimal v = valor(valorBruto, false, "O valor deve ser maior que zero");
        String impressao = impressao(tipo, turnoId.toString(), v.toPlainString(), motivoNorm);

        TurnoTrava turno = travarTurno(lojaId, turnoId);
        if (!turno.operadorId().equals(ator.usuarioId())) {
            throw new NegocioException(HttpStatus.FORBIDDEN, "TURNO_DE_OUTRO_OPERADOR",
                    "Só o operador que abriu o turno pode movimentar o numerário dele.");
        }
        // Com o turno travado, um reenvio é visto aqui antes de qualquer novo lançamento.
        var existente = jdbc.sql("select id, impressao from caixa_movimento where loja_id = :l and chave_operacao = :c")
                .param("l", lojaId).param("c", chaveNorm).query(ExistenteLinha.class).optional();
        if (existente.isPresent()) {
            if (!existente.get().impressao().equals(impressao)) {
                throw conflitoChave();
            }
            return new ResultadoMovimento(obterMovimento(lojaId, existente.get().id()), true);
        }
        if (!turno.status().equals("ABERTO")) {
            throw new NegocioException(HttpStatus.CONFLICT, "TURNO_FECHADO", "O turno está fechado.");
        }

        BigDecimal antes = saldo(turnoId);
        boolean sangria = tipo.equals("SANGRIA");
        BigDecimal limiteSemAutorizacao = limiteSemAutorizacao(lojaId);
        boolean exigeAutorizacao = sangria && v.compareTo(limiteSemAutorizacao) > 0;
        if (sangria && !exigeAutorizacao) {
            exigirSaldo(antes, v);
        }
        UUID id = UUID.randomUUID();
        if (exigeAutorizacao) {
            jdbc.sql("""
                    insert into caixa_movimento (id, loja_id, turno_id, tipo, status, valor, motivo, chave_operacao, impressao,
                                                 operador_id, exigiu_autorizacao)
                    values (:id, :l, :t, :tipo, 'PENDENTE', :v, :m, :chave, :imp, :op, true)
                    """)
                    .param("id", id).param("l", lojaId).param("t", turnoId).param("tipo", tipo).param("v", v)
                    .param("m", motivoNorm).param("chave", chaveNorm).param("imp", impressao)
                    .param("op", ator.usuarioId()).update();
            auditoria.registrar(lojaId, ator.usuarioId(), "CAIXA_SANGRIA_PENDENTE", "CAIXA_MOVIMENTO", id.toString(),
                    "turno=" + turnoId + " valor=" + v.toPlainString() + " limite=" + limiteSemAutorizacao.toPlainString()
                            + " saldo=" + antes.toPlainString());
        } else {
            BigDecimal depois = sangria ? antes.subtract(v) : antes.add(v);
            jdbc.sql("""
                    insert into caixa_movimento (id, loja_id, turno_id, tipo, status, valor, motivo, chave_operacao, impressao,
                                                 operador_id, saldo_antes, saldo_depois)
                    values (:id, :l, :t, :tipo, 'CONFIRMADO', :v, :m, :chave, :imp, :op, :antes, :depois)
                    """)
                    .param("id", id).param("l", lojaId).param("t", turnoId).param("tipo", tipo).param("v", v)
                    .param("m", motivoNorm).param("chave", chaveNorm).param("imp", impressao)
                    .param("op", ator.usuarioId()).param("antes", antes).param("depois", depois).update();
            auditoria.registrar(lojaId, ator.usuarioId(), sangria ? "CAIXA_SANGRIA_LANCADA" : "CAIXA_SUPRIMENTO_LANCADO",
                    "CAIXA_MOVIMENTO", id.toString(), "turno=" + turnoId + " valor=" + v.toPlainString()
                            + " saldoAntes=" + antes.toPlainString() + " saldoDepois=" + depois.toPlainString());
        }
        return new ResultadoMovimento(obterMovimento(lojaId, id), false);
    }

    // ---------- venda (PDV-02) ----------

    /**
     * Trava o turno e confirma que é do operador da sessão e está aberto. Chamado pela venda, na mesma
     * transação, antes de baixar estoque: a trava serializa as vendas do turno e os demais movimentos dele.
     */
    public void travarTurnoParaVenda(SessaoUsuario ator, UUID turnoId) {
        TurnoTrava turno = travarTurno(ator.lojaId(), turnoId);
        if (!turno.operadorId().equals(ator.usuarioId())) {
            throw new NegocioException(HttpStatus.FORBIDDEN, "TURNO_DE_OUTRO_OPERADOR",
                    "Só o operador que abriu o turno pode registrar vendas nele.");
        }
        if (!turno.status().equals("ABERTO")) {
            throw new NegocioException(HttpStatus.CONFLICT, "TURNO_FECHADO", "O turno está fechado.");
        }
    }

    /**
     * Lança no numerário do turno (já travado por {@link #travarTurnoParaVenda}) o dinheiro líquido da venda:
     * entregue menos troco. O movimento é único por venda.
     */
    public void lancarVenda(UUID lojaId, UUID operadorId, UUID turnoId, UUID movimentoId, UUID vendaId, long numero,
                            BigDecimal dinheiroLiquido) {
        BigDecimal antes = saldo(turnoId);
        BigDecimal depois = antes.add(dinheiroLiquido);
        jdbc.sql("""
                insert into caixa_movimento (id, loja_id, turno_id, tipo, status, valor, motivo, chave_operacao, impressao,
                                             operador_id, saldo_antes, saldo_depois)
                values (:id, :l, :t, 'VENDA', 'CONFIRMADO', :v, :m, :chave, :imp, :op, :antes, :depois)
                """)
                .param("id", movimentoId).param("l", lojaId).param("t", turnoId).param("v", dinheiroLiquido)
                .param("m", "Venda " + numero).param("chave", "VENDA:" + vendaId)
                .param("imp", impressao("VENDA", vendaId.toString(), dinheiroLiquido.toPlainString()))
                .param("op", operadorId).param("antes", antes).param("depois", depois).update();
    }

    /**
     * Lança a saída do dinheiro restituído numa devolução ou cancelamento (turno já travado por
     * {@link #travarTurnoParaVenda}). Não deixa o saldo do turno ficar negativo. O movimento é único por devolução.
     */
    public void lancarDevolucao(UUID lojaId, UUID operadorId, UUID turnoId, UUID movimentoId, UUID devolucaoId,
                                long numeroVenda, BigDecimal dinheiro) {
        BigDecimal antes = saldo(turnoId);
        if (antes.compareTo(dinheiro) < 0) {
            throw new NegocioException(HttpStatus.CONFLICT, "SALDO_CAIXA_INSUFICIENTE", "A restituição em dinheiro de "
                    + dinheiro.toPlainString() + " é maior que o saldo do turno (" + antes.toPlainString() + ").");
        }
        jdbc.sql("""
                insert into caixa_movimento (id, loja_id, turno_id, tipo, status, valor, motivo, chave_operacao, impressao,
                                             operador_id, saldo_antes, saldo_depois)
                values (:id, :l, :t, 'DEVOLUCAO', 'CONFIRMADO', :v, :m, :chave, :imp, :op, :antes, :depois)
                """)
                .param("id", movimentoId).param("l", lojaId).param("t", turnoId).param("v", dinheiro)
                .param("m", "Devolução da venda " + numeroVenda).param("chave", "DEVOLUCAO:" + devolucaoId)
                .param("imp", impressao("DEVOLUCAO", devolucaoId.toString(), dinheiro.toPlainString()))
                .param("op", operadorId).param("antes", antes).param("depois", antes.subtract(dinheiro)).update();
    }

    /**
     * Lança no numerário do turno (já travado por {@link #travarTurnoParaVenda}) o dinheiro recebido de um título
     * (contas a receber, FIN-03). Entra no turno em que é recebido, não no da venda original, e não é venda.
     */
    public void lancarRecebimento(UUID lojaId, UUID operadorId, UUID turnoId, UUID movimentoId, UUID baixaId,
                                  int numeroTitulo, BigDecimal dinheiro) {
        BigDecimal antes = saldo(turnoId);
        jdbc.sql("""
                insert into caixa_movimento (id, loja_id, turno_id, tipo, status, valor, motivo, chave_operacao, impressao,
                                             operador_id, saldo_antes, saldo_depois)
                values (:id, :l, :t, 'RECEBIMENTO', 'CONFIRMADO', :v, :m, :chave, :imp, :op, :antes, :depois)
                """)
                .param("id", movimentoId).param("l", lojaId).param("t", turnoId).param("v", dinheiro)
                .param("m", "Recebimento do título " + numeroTitulo).param("chave", "RECEBIMENTO:" + baixaId)
                .param("imp", impressao("RECEBIMENTO", baixaId.toString(), dinheiro.toPlainString()))
                .param("op", operadorId).param("antes", antes).param("depois", antes.add(dinheiro)).update();
    }

    /**
     * Lança a saída do dinheiro devolvido ao estornar um recebimento de título (turno já travado). Como a devolução,
     * não deixa o saldo do turno ficar negativo. O movimento é único por estorno.
     */
    public void lancarEstornoRecebimento(UUID lojaId, UUID operadorId, UUID turnoId, UUID movimentoId, UUID baixaId,
                                         int numeroTitulo, BigDecimal dinheiro) {
        BigDecimal antes = saldo(turnoId);
        if (antes.compareTo(dinheiro) < 0) {
            throw new NegocioException(HttpStatus.CONFLICT, "SALDO_CAIXA_INSUFICIENTE", "O estorno em dinheiro de "
                    + dinheiro.toPlainString() + " é maior que o saldo do turno (" + antes.toPlainString() + ").");
        }
        jdbc.sql("""
                insert into caixa_movimento (id, loja_id, turno_id, tipo, status, valor, motivo, chave_operacao, impressao,
                                             operador_id, saldo_antes, saldo_depois)
                values (:id, :l, :t, 'ESTORNO_RECEB', 'CONFIRMADO', :v, :m, :chave, :imp, :op, :antes, :depois)
                """)
                .param("id", movimentoId).param("l", lojaId).param("t", turnoId).param("v", dinheiro)
                .param("m", "Estorno de recebimento do título " + numeroTitulo).param("chave", "ESTORNO_RECEB:" + baixaId)
                .param("imp", impressao("ESTORNO_RECEB", baixaId.toString(), dinheiro.toPlainString()))
                .param("op", operadorId).param("antes", antes).param("depois", antes.subtract(dinheiro)).update();
    }

    // ---------- autorização ----------

    /** Autoriza a sangria pendente: grava o autorizador e lança o impacto no saldo do turno. */
    @Transactional
    public ResultadoMovimento autorizar(SessaoUsuario ator, UUID movimentoId) {
        UUID lojaId = ator.lojaId();
        Movimento m = travarPendente(lojaId, movimentoId);
        switch (m.status()) {
            case "CONFIRMADO" -> {
                return new ResultadoMovimento(m, true);
            }
            case "REJEITADO" -> throw new NegocioException(HttpStatus.CONFLICT, "SANGRIA_JA_REJEITADA",
                    "Esta sangria já foi rejeitada.");
            default -> { }
        }
        TurnoTrava turno = jdbc.sql("select id, operador_id, status from turno_caixa where id = :id and loja_id = :l")
                .param("id", m.turnoId()).param("l", lojaId).query(TurnoTrava.class).single();
        if (!turno.status().equals("ABERTO")) {
            throw new NegocioException(HttpStatus.CONFLICT, "TURNO_FECHADO",
                    "O turno está fechado; a sangria pendente não pode mais ser autorizada.");
        }
        BigDecimal antes = saldo(m.turnoId());
        exigirSaldo(antes, m.valor());
        BigDecimal depois = antes.subtract(m.valor());
        jdbc.sql("""
                update caixa_movimento set status = 'CONFIRMADO', autorizador_id = :a, decidido_em = now(),
                                           saldo_antes = :antes, saldo_depois = :depois
                where id = :id and loja_id = :l
                """)
                .param("a", ator.usuarioId()).param("antes", antes).param("depois", depois)
                .param("id", movimentoId).param("l", lojaId).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "CAIXA_SANGRIA_AUTORIZADA", "CAIXA_MOVIMENTO", movimentoId.toString(),
                "turno=" + m.turnoId() + " valor=" + m.valor().toPlainString() + " operador=" + m.operadorId()
                        + " saldoAntes=" + antes.toPlainString() + " saldoDepois=" + depois.toPlainString());
        return new ResultadoMovimento(obterMovimento(lojaId, movimentoId), false);
    }

    /** Rejeita a sangria pendente com motivo, sem efeito no saldo. */
    @Transactional
    public ResultadoMovimento rejeitar(SessaoUsuario ator, UUID movimentoId, String motivo) {
        UUID lojaId = ator.lojaId();
        String motivoNorm = motivo(motivo, "MOTIVO_INVALIDO", "Informe o motivo da rejeição, de 3 a 200 caracteres.");
        Movimento m = travarPendente(lojaId, movimentoId);
        switch (m.status()) {
            case "REJEITADO" -> {
                return new ResultadoMovimento(m, true);
            }
            case "CONFIRMADO" -> throw new NegocioException(HttpStatus.CONFLICT, "SANGRIA_JA_AUTORIZADA",
                    "Esta sangria já foi autorizada e lançada no caixa.");
            default -> { }
        }
        jdbc.sql("""
                update caixa_movimento set status = 'REJEITADO', autorizador_id = :a, decidido_em = now(), decisao_motivo = :m
                where id = :id and loja_id = :l
                """)
                .param("a", ator.usuarioId()).param("m", motivoNorm).param("id", movimentoId).param("l", lojaId).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "CAIXA_SANGRIA_REJEITADA", "CAIXA_MOVIMENTO", movimentoId.toString(),
                "turno=" + m.turnoId() + " valor=" + m.valor().toPlainString() + " operador=" + m.operadorId());
        return new ResultadoMovimento(obterMovimento(lojaId, movimentoId), false);
    }

    /**
     * Trava na ordem turno → movimento (a mesma de {@link #lancar}), para decisões e lançamentos do mesmo turno
     * nunca se cruzarem, e devolve o movimento já relido sob a trava. Só sangria com autorização tem decisão.
     */
    private Movimento travarPendente(UUID lojaId, UUID movimentoId) {
        Movimento previo = obterMovimento(lojaId, movimentoId);
        if (!previo.exigiuAutorizacao()) {
            throw new NegocioException(HttpStatus.CONFLICT, "MOVIMENTO_SEM_AUTORIZACAO",
                    "Este movimento não depende de autorização.");
        }
        travarTurno(lojaId, previo.turnoId());
        jdbc.sql("select 1 from caixa_movimento where id = :id and loja_id = :l for update")
                .param("id", movimentoId).param("l", lojaId).query(Integer.class).single();
        return obterMovimento(lojaId, movimentoId);
    }

    // ---------- fechamento e conciliação (CX-02) ----------

    /** Calcula o numerário esperado do turno, sem fechar. Para turno fechado, devolve a composição final. */
    @Transactional(readOnly = true)
    public Conciliacao conciliar(UUID lojaId, UUID turnoId) {
        String status = jdbc.sql("select status from turno_caixa where id = :id and loja_id = :l")
                .param("id", turnoId).param("l", lojaId).query(String.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "TURNO_NAO_ENCONTRADO", "Turno não encontrado."));
        return montarConciliacao(lojaId, turnoId, status);
    }

    private record Soma(BigDecimal fundo, BigDecimal vendas, BigDecimal suprimentos, BigDecimal sangrias,
                        BigDecimal devolucoes, BigDecimal recebimentos, int pendentes) {
    }

    private record Meios(BigDecimal debito, BigDecimal credito, BigDecimal pix) {
    }

    private Conciliacao montarConciliacao(UUID lojaId, UUID turnoId, String status) {
        Soma s = jdbc.sql("""
                select coalesce(sum(valor) filter (where status = 'CONFIRMADO' and tipo = 'FUNDO_INICIAL'), 0) as fundo,
                       coalesce(sum(valor) filter (where status = 'CONFIRMADO' and tipo = 'VENDA'), 0) as vendas,
                       coalesce(sum(valor) filter (where status = 'CONFIRMADO' and tipo = 'SUPRIMENTO'), 0) as suprimentos,
                       coalesce(sum(valor) filter (where status = 'CONFIRMADO' and tipo = 'SANGRIA'), 0) as sangrias,
                       coalesce(sum(valor) filter (where status = 'CONFIRMADO' and tipo = 'DEVOLUCAO'), 0) as devolucoes,
                       coalesce(sum(valor) filter (where status = 'CONFIRMADO' and tipo = 'RECEBIMENTO'), 0)
                         - coalesce(sum(valor) filter (where status = 'CONFIRMADO' and tipo = 'ESTORNO_RECEB'), 0) as recebimentos,
                       cast(count(*) filter (where status = 'PENDENTE') as integer) as pendentes
                from caixa_movimento where turno_id = :t and loja_id = :l
                """).param("t", turnoId).param("l", lojaId).query(Soma.class).single();
        Meios m = jdbc.sql("""
                select coalesce(sum(p.valor) filter (where p.meio = 'CARTAO_DEBITO'), 0) as debito,
                       coalesce(sum(p.valor) filter (where p.meio = 'CARTAO_CREDITO'), 0) as credito,
                       coalesce(sum(p.valor) filter (where p.meio = 'PIX'), 0) as pix
                from venda_pagamento p join venda v on v.id = p.venda_id and v.loja_id = p.loja_id
                where v.turno_id = :t and v.loja_id = :l
                """).param("t", turnoId).param("l", lojaId).query(Meios.class).single();
        BigDecimal esperado = s.fundo().add(s.vendas()).add(s.suprimentos()).subtract(s.sangrias()).subtract(s.devolucoes())
                .add(s.recebimentos());
        return new Conciliacao(turnoId, status, s.fundo(), s.vendas(), s.suprimentos(), s.sangrias(), s.devolucoes(),
                s.recebimentos(), esperado, s.pendentes(), m.debito(), m.credito(), m.pix(), toleranciaFechamento);
    }

    /**
     * Fecha o turno do operador da sessão: calcula o esperado sob a trava do turno, grava o contado, a diferença
     * e a justificativa (obrigatória quando |diferença| excede a tolerância) e passa o turno a FECHADO. Com o turno
     * fechado, venda, suprimento e sangria são recusados (409 TURNO_FECHADO, também por gatilho no banco).
     * Reenvio com a mesma chave devolve o fechamento original.
     */
    @Transactional
    public ResultadoFechamento fechar(SessaoUsuario ator, UUID turnoId, String chave, BigDecimal contadoBruto,
                                      String justificativa) {
        UUID lojaId = ator.lojaId();
        String chaveNorm = chave(chave);
        BigDecimal contado = valor(contadoBruto, true, "O valor contado deve ser zero ou mais");
        String just = justificativa == null || justificativa.isBlank() ? null : justificativa.trim();
        if (just != null && (just.length() < 3 || just.length() > 200)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "JUSTIFICATIVA_INVALIDA",
                    "A justificativa deve ter de 3 a 200 caracteres.");
        }
        String impressao = impressao("FECHAMENTO", turnoId.toString(), contado.toPlainString(), just == null ? "" : just);

        TurnoTrava turno = travarTurno(lojaId, turnoId);
        if (!turno.operadorId().equals(ator.usuarioId())) {
            throw new NegocioException(HttpStatus.FORBIDDEN, "TURNO_DE_OUTRO_OPERADOR",
                    "Só o operador que abriu o turno pode fechá-lo.");
        }
        var existente = jdbc.sql("select id, impressao from fechamento_turno where loja_id = :l and chave_operacao = :c")
                .param("l", lojaId).param("c", chaveNorm).query(ExistenteLinha.class).optional();
        if (existente.isPresent()) {
            Fechamento original = obterFechamento(lojaId, existente.get().id());
            if (!existente.get().impressao().equals(impressao) || !original.turnoId().equals(turnoId)) {
                throw conflitoChave();
            }
            return new ResultadoFechamento(original, true);
        }
        if (!turno.status().equals("ABERTO")) {
            throw new NegocioException(HttpStatus.CONFLICT, "TURNO_FECHADO", "O turno já está fechado.");
        }
        Conciliacao c = montarConciliacao(lojaId, turnoId, "ABERTO");
        if (c.sangriasPendentes() > 0) {
            throw new NegocioException(HttpStatus.CONFLICT, "SANGRIAS_PENDENTES", "Há " + c.sangriasPendentes()
                    + " sangria(s) aguardando autorização. Peça a decisão do gerente antes de fechar o turno.");
        }
        BigDecimal diferenca = contado.subtract(c.esperado());
        if (diferenca.abs().compareTo(toleranciaFechamento) > 0 && just == null) {
            throw new NegocioException(HttpStatus.UNPROCESSABLE_ENTITY, "JUSTIFICATIVA_OBRIGATORIA",
                    "Há diferença de " + diferenca.toPlainString() + " entre o contado e o esperado ("
                            + c.esperado().toPlainString() + "). Informe a justificativa.");
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                insert into fechamento_turno (id, loja_id, turno_id, chave_operacao, impressao, operador_id, fundo_inicial,
                    total_vendas, total_suprimentos, total_sangrias, total_devolucoes, total_recebimentos, esperado, contado,
                    diferenca, justificativa, total_cartao_debito, total_cartao_credito, total_pix)
                values (:id, :l, :t, :chave, :imp, :op, :fundo, :vendas, :sup, :sang, :dev, :rec, :esp, :cont, :dif, :just,
                        :deb, :cre, :pix)
                """)
                .param("id", id).param("l", lojaId).param("t", turnoId).param("chave", chaveNorm).param("imp", impressao)
                .param("op", ator.usuarioId()).param("fundo", c.fundoInicial()).param("vendas", c.totalVendas())
                .param("sup", c.totalSuprimentos()).param("sang", c.totalSangrias()).param("dev", c.totalDevolucoes())
                .param("rec", c.totalRecebimentos()).param("esp", c.esperado()).param("cont", contado).param("dif", diferenca).param("just", just)
                .param("deb", c.totalCartaoDebito()).param("cre", c.totalCartaoCredito()).param("pix", c.totalPix()).update();
        jdbc.sql("update turno_caixa set status = 'FECHADO', fechado_em = now() where id = :id and loja_id = :l")
                .param("id", turnoId).param("l", lojaId).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "CAIXA_TURNO_FECHADO", "TURNO_CAIXA", turnoId.toString(),
                "esperado=" + c.esperado().toPlainString() + " contado=" + contado.toPlainString()
                        + " diferenca=" + diferenca.toPlainString() + (just == null ? "" : " justificativa=" + just));
        return new ResultadoFechamento(obterFechamento(lojaId, id), false);
    }

    private static final String SELECT_FECHAMENTO = """
            select id, turno_id, operador_id, fundo_inicial, total_vendas, total_suprimentos, total_sangrias,
                   total_devolucoes, total_recebimentos, esperado, contado, diferenca, justificativa, total_cartao_debito,
                   total_cartao_credito, total_pix, fechado_em
            from fechamento_turno
            """;

    @Transactional(readOnly = true)
    public Fechamento obterFechamento(UUID lojaId, UUID id) {
        return jdbc.sql(SELECT_FECHAMENTO + " where id = :id and loja_id = :l").param("id", id).param("l", lojaId)
                .query(Fechamento.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "FECHAMENTO_NAO_ENCONTRADO",
                        "Fechamento não encontrado."));
    }

    @Transactional(readOnly = true)
    public Fechamento fechamentoDoTurno(UUID lojaId, UUID turnoId) {
        return jdbc.sql(SELECT_FECHAMENTO + " where turno_id = :t and loja_id = :l").param("t", turnoId).param("l", lojaId)
                .query(Fechamento.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "FECHAMENTO_NAO_ENCONTRADO",
                        "Este turno ainda não foi fechado."));
    }

    // ---------- consulta ----------

    @Transactional(readOnly = true)
    public Turno obterTurno(UUID lojaId, UUID id) {
        return jdbc.sql(SELECT_TURNO + " where t.id = :id and t.loja_id = :l" + GROUP_TURNO)
                .param("id", id).param("l", lojaId).query(Turno.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "TURNO_NAO_ENCONTRADO",
                        "Turno não encontrado."));
    }

    @Transactional(readOnly = true)
    public List<Turno> listarTurnos(UUID lojaId, String status, String terminal, UUID operadorId, int limite, int deslocamento) {
        if (status != null && !STATUS_TURNO.contains(status)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "STATUS_INVALIDO", "O status deve ser ABERTO ou FECHADO.");
        }
        return jdbc.sql(SELECT_TURNO + """
                 where t.loja_id = :l and (cast(:st as varchar) is null or t.status = :st)
                   and (cast(:term as varchar) is null or lower(t.terminal) = lower(:term))
                   and (cast(:op as uuid) is null or t.operador_id = :op)
                """ + GROUP_TURNO + " order by t.aberto_em desc, t.id limit :lim offset :off")
                .param("l", lojaId).param("st", status).param("term", terminal == null ? null : terminal.trim())
                .param("op", operadorId).param("lim", limite(limite)).param("off", Math.max(deslocamento, 0))
                .query(Turno.class).list();
    }

    @Transactional(readOnly = true)
    public Movimento obterMovimento(UUID lojaId, UUID id) {
        return jdbc.sql(SELECT_MOVIMENTO + " where id = :id and loja_id = :l")
                .param("id", id).param("l", lojaId).query(Movimento.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "MOVIMENTO_NAO_ENCONTRADO",
                        "Movimento de caixa não encontrado."));
    }

    @Transactional(readOnly = true)
    public List<Movimento> listarMovimentos(UUID lojaId, UUID turnoId, String status, String tipo, int limite, int deslocamento) {
        if (status != null && !STATUS_MOVIMENTO.contains(status)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "STATUS_INVALIDO",
                    "O status deve ser CONFIRMADO, PENDENTE ou REJEITADO.");
        }
        if (tipo != null && !TIPOS_MOVIMENTO.contains(tipo)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "TIPO_INVALIDO",
                    "O tipo deve ser FUNDO_INICIAL, SUPRIMENTO, SANGRIA, VENDA, DEVOLUCAO, RECEBIMENTO ou ESTORNO_RECEB.");
        }
        return jdbc.sql(SELECT_MOVIMENTO + """
                 where loja_id = :l and (cast(:t as uuid) is null or turno_id = :t)
                   and (cast(:st as varchar) is null or status = :st) and (cast(:tp as varchar) is null or tipo = :tp)
                 order by criado_em desc, id limit :lim offset :off
                """)
                .param("l", lojaId).param("t", turnoId).param("st", status).param("tp", tipo)
                .param("lim", limite(limite)).param("off", Math.max(deslocamento, 0)).query(Movimento.class).list();
    }

    // ---------- apoio ----------

    private TurnoTrava travarTurno(UUID lojaId, UUID turnoId) {
        return jdbc.sql("select id, operador_id, status from turno_caixa where id = :id and loja_id = :l for update")
                .param("id", turnoId).param("l", lojaId).query(TurnoTrava.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "TURNO_NAO_ENCONTRADO",
                        "Turno não encontrado."));
    }

    private BigDecimal saldo(UUID turnoId) {
        return jdbc.sql("""
                select coalesce(sum(case when tipo in ('SANGRIA', 'DEVOLUCAO', 'ESTORNO_RECEB') then -valor else valor end), 0)
                from caixa_movimento where turno_id = :t and status = 'CONFIRMADO'
                """).param("t", turnoId).query(BigDecimal.class).single();
    }

    private static void exigirSaldo(BigDecimal saldo, BigDecimal valor) {
        if (saldo.compareTo(valor) < 0) {
            throw new NegocioException(HttpStatus.CONFLICT, "SALDO_CAIXA_INSUFICIENTE",
                    "A sangria de " + valor.toPlainString() + " é maior que o saldo do turno (" + saldo.toPlainString() + ").");
        }
    }

    private static String chave(String chave) {
        String norm = chave == null ? "" : chave.trim();
        if (norm.isEmpty() || norm.length() > 80) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CHAVE_OPERACAO_INVALIDA",
                    "Informe a chave da operação (até 80 caracteres), gerada uma vez por operação.");
        }
        return norm;
    }

    private static String motivo(String motivo, String codigo, String mensagem) {
        String norm = motivo == null ? "" : motivo.trim();
        if (norm.length() < 3 || norm.length() > 200) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, codigo, mensagem);
        }
        return norm;
    }

    private static BigDecimal valor(BigDecimal v, boolean aceitaZero, String regra) {
        boolean ok = v != null && v.stripTrailingZeros().scale() <= 2 && v.compareTo(MAX_VALOR) <= 0
                && (aceitaZero ? v.signum() >= 0 : v.signum() > 0);
        if (!ok) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "VALOR_INVALIDO", regra + ", com até 2 casas decimais.");
        }
        return v.setScale(2);
    }

    private static NegocioException conflitoChave() {
        return new NegocioException(HttpStatus.CONFLICT, "CHAVE_OPERACAO_REUTILIZADA",
                "Esta chave de operação já foi usada com outro conteúdo.");
    }

    private static int limite(int limite) {
        return limite <= 0 ? LIMITE_PADRAO : Math.min(limite, LIMITE_MAXIMO);
    }

    private static String impressao(String... partes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(String.join("\n", partes).getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
