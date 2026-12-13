package br.com.mercadinho.api.privacidade;

import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.cliente.ClienteService;
import br.com.mercadinho.api.comum.NegocioException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Privacidade operacional (SEC-01): solicitações de titulares de dados, descarte por retenção e diagnóstico de
 * suporte sem dados pessoais. Tudo é restrito à loja da sessão e auditado.
 *
 * <p><b>Retenção.</b> Sessões vencidas ou revogadas são apagadas depois de {@code sessao-retencao-dias}. Clientes sem
 * movimento por {@code cliente-sem-movimento-meses}, sem fiado em aberto, podem ser anonimizados (só quando o
 * administrador pede). Vendas, títulos, estoque, caixa e auditoria seguem pelo prazo legal e pela política da loja:
 * a API não os apaga. Os prazos padrão são provisórios e dependem de validação jurídica e contábil da loja.
 */
@Service
public class PrivacidadeService {

    public static final Set<String> TIPOS = Set.of("ACESSO", "CORRECAO", "ANONIMIZACAO");

    public record Solicitacao(UUID id, UUID clienteId, String tipo, String descricao, String status, LocalDate prazoAte,
                              UUID abertaPor, OffsetDateTime abertaEm, UUID resolvidaPor, OffsetDateTime resolvidaEm,
                              String resolucao) {
    }

    public record Descarte(boolean simulado, int retencaoSessaoDias, int sessoesVencidas, int clienteSemMovimentoMeses,
                           int clientesElegiveis, boolean anonimizouClientes, int clientesAnonimizados) {
    }

    public record Suporte(OffsetDateTime geradoEm, String versaoEsquema, int usuariosAtivos, int sessoesAtivas,
                          int clientes, int clientesAnonimizados, int solicitacoesAbertas, int solicitacoesVencidas,
                          Map<String, Integer> auditoriaUltimas24h, int retencaoSessaoDias,
                          int clienteSemMovimentoMeses, int prazoSolicitacaoDias) {
    }

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;
    private final ClienteService clientes;
    private final ZoneId fuso;
    private final int prazoSolicitacaoDias;
    private final int sessaoRetencaoDias;
    private final int clienteSemMovimentoMeses;

    public PrivacidadeService(JdbcClient jdbc, AuditoriaService auditoria, ClienteService clientes,
                              @Value("${mercadinho.relatorio.fuso:America/Sao_Paulo}") String fuso,
                              @Value("${mercadinho.privacidade.prazo-solicitacao-dias:15}") int prazoSolicitacaoDias,
                              @Value("${mercadinho.privacidade.sessao-retencao-dias:30}") int sessaoRetencaoDias,
                              @Value("${mercadinho.privacidade.cliente-sem-movimento-meses:60}") int clienteSemMovimentoMeses) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
        this.clientes = clientes;
        this.fuso = ZoneId.of(fuso);
        this.prazoSolicitacaoDias = prazoSolicitacaoDias;
        this.sessaoRetencaoDias = sessaoRetencaoDias;
        this.clienteSemMovimentoMeses = clienteSemMovimentoMeses;
    }

    // ---------- solicitações do titular ----------

    @Transactional
    public Solicitacao abrir(SessaoUsuario ator, UUID clienteId, String tipo, String descricao) {
        if (tipo == null || !TIPOS.contains(tipo)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "TIPO_INVALIDO", "O tipo deve ser ACESSO, CORRECAO ou ANONIMIZACAO.");
        }
        String d = descricao == null || descricao.isBlank() ? null : descricao.trim();
        if (d != null && d.length() > 300) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "DESCRICAO_INVALIDA", "A descrição aceita até 300 caracteres.");
        }
        Integer existe = jdbc.sql("select count(*) from cliente where id = :id and loja_id = :l")
                .param("id", clienteId).param("l", ator.lojaId()).query(Integer.class).single();
        if (existe == 0) {
            throw new NegocioException(HttpStatus.NOT_FOUND, "CLIENTE_NAO_ENCONTRADO", "Cliente não encontrado nesta loja.");
        }
        UUID id = UUID.randomUUID();
        LocalDate prazo = LocalDate.now(fuso).plusDays(prazoSolicitacaoDias);
        jdbc.sql("""
                insert into solicitacao_titular (id, loja_id, cliente_id, tipo, descricao, prazo_ate, aberta_por)
                values (:id, :l, :c, :t, :d, :p, :u)
                """).param("id", id).param("l", ator.lojaId()).param("c", clienteId).param("t", tipo).param("d", d)
                .param("p", prazo).param("u", ator.usuarioId()).update();
        auditoria.registrar(ator.lojaId(), ator.usuarioId(), "SOLICITACAO_TITULAR_ABERTA", "SOLICITACAO_TITULAR",
                id.toString(), "tipo=" + tipo + " cliente=" + clienteId + " prazo=" + prazo);
        return obter(ator.lojaId(), id);
    }

    @Transactional(readOnly = true)
    public List<Solicitacao> listar(UUID lojaId, String status) {
        return jdbc.sql(SELECT + """
                 where loja_id = :l and (cast(:s as varchar) is null or status = cast(:s as varchar))
                 order by (status = 'ABERTA') desc, prazo_ate, aberta_em, id limit 200
                """).param("l", lojaId).param("s", status == null || status.isBlank() ? null : status)
                .query(Solicitacao.class).list();
    }

    /**
     * Resolve a solicitação. {@code ATENDIDA} de uma anonimização anonimiza o cadastro na mesma transação (recusada
     * com 409 se há fiado em aberto: nesse caso nada muda e o administrador pode negar com a justificativa).
     */
    @Transactional
    public Solicitacao resolver(SessaoUsuario ator, UUID solicitacaoId, String decisao, String resolucao) {
        if (!"ATENDIDA".equals(decisao) && !"NEGADA".equals(decisao)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "DECISAO_INVALIDA", "A decisão deve ser ATENDIDA ou NEGADA.");
        }
        String r = resolucao == null ? "" : resolucao.trim();
        if (r.length() < 5 || r.length() > 300) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "RESOLUCAO_INVALIDA",
                    "Registre como a solicitação foi tratada (5 a 300 caracteres), sem repetir documento ou contato.");
        }
        Solicitacao s = jdbc.sql(SELECT + " where id = :id and loja_id = :l for update")
                .param("id", solicitacaoId).param("l", ator.lojaId()).query(Solicitacao.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "SOLICITACAO_NAO_ENCONTRADA",
                        "Solicitação não encontrada nesta loja."));
        if (!"ABERTA".equals(s.status())) {
            throw new NegocioException(HttpStatus.CONFLICT, "SOLICITACAO_JA_RESOLVIDA", "A solicitação já foi resolvida.");
        }
        if ("ATENDIDA".equals(decisao) && "ANONIMIZACAO".equals(s.tipo())) {
            clientes.anonimizar(ator.lojaId(), ator.usuarioId(), s.clienteId(), "solicitacao=" + s.id());
        }
        jdbc.sql("""
                update solicitacao_titular set status = :st, resolvida_por = :u, resolvida_em = now(), resolucao = :r
                where id = :id and loja_id = :l
                """).param("st", decisao).param("u", ator.usuarioId()).param("r", r).param("id", solicitacaoId)
                .param("l", ator.lojaId()).update();
        auditoria.registrar(ator.lojaId(), ator.usuarioId(), "SOLICITACAO_TITULAR_RESOLVIDA", "SOLICITACAO_TITULAR",
                solicitacaoId.toString(), "tipo=" + s.tipo() + " decisao=" + decisao);
        return obter(ator.lojaId(), solicitacaoId);
    }

    private static final String SELECT = """
            select id, cliente_id, tipo, descricao, status, prazo_ate, aberta_por, aberta_em, resolvida_por,
                   resolvida_em, resolucao from solicitacao_titular
            """;

    private Solicitacao obter(UUID lojaId, UUID id) {
        return jdbc.sql(SELECT + " where id = :id and loja_id = :l").param("id", id).param("l", lojaId)
                .query(Solicitacao.class).single();
    }

    // ---------- retenção e descarte ----------

    /**
     * Executa (ou simula) o descarte da loja: apaga sessões vencidas ou revogadas há mais do que a retenção e, só se
     * {@code anonimizarClientes}, anonimiza os clientes sem movimento além do prazo. {@code ator} nulo é o descarte
     * agendado, que nunca anonimiza clientes.
     */
    @Transactional
    public Descarte descartar(UUID lojaId, UUID operadorId, boolean simular, boolean anonimizarClientes) {
        OffsetDateTime corteSessao = OffsetDateTime.now().minusDays(sessaoRetencaoDias);
        OffsetDateTime corteCliente = OffsetDateTime.now().minusMonths(clienteSemMovimentoMeses);
        String filtroSessao = " from sessao where loja_id = :l and (expira_em < :c or (revogada_em is not null and revogada_em < :c))";
        int sessoes = simular
                ? jdbc.sql("select count(*)" + filtroSessao).param("l", lojaId).param("c", corteSessao).query(Integer.class).single()
                : jdbc.sql("delete" + filtroSessao).param("l", lojaId).param("c", corteSessao).update();
        List<UUID> elegiveis = clientes.elegiveisParaAnonimizacao(lojaId, corteCliente);
        int anonimizados = 0;
        if (!simular && anonimizarClientes) {
            for (UUID id : elegiveis) {
                if (clientes.anonimizar(lojaId, operadorId, id, "retencao")) {
                    anonimizados++;
                }
            }
        }
        if (!simular && (sessoes > 0 || anonimizados > 0 || operadorId != null)) {
            auditoria.registrar(lojaId, operadorId, "DESCARTE_RETENCAO_EXECUTADO", "LOJA", lojaId.toString(),
                    "sessoes=" + sessoes + " clientesAnonimizados=" + anonimizados);
        }
        return new Descarte(simular, sessaoRetencaoDias, sessoes, clienteSemMovimentoMeses, elegiveis.size(),
                !simular && anonimizarClientes, anonimizados);
    }

    // ---------- diagnóstico de suporte ----------

    /** Somente contagens e configuração: nenhum nome, documento, contato, e-mail, token ou identificador de pessoa. */
    @Transactional(readOnly = true)
    public Suporte suporte(UUID lojaId) {
        String versao = jdbc.sql("select version from flyway_schema_history where success and version is not null "
                + "order by installed_rank desc limit 1").query(String.class).optional().orElse("desconhecida");
        int usuarios = inteiro("select count(*) from vinculo_loja v join usuario u on u.id = v.usuario_id "
                + "where v.loja_id = :l and u.ativo and v.ativo", lojaId);
        int sessoes = inteiro("select count(*) from sessao where loja_id = :l and revogada_em is null and expira_em > now()", lojaId);
        int total = inteiro("select count(*) from cliente where loja_id = :l", lojaId);
        int anon = inteiro("select count(*) from cliente where loja_id = :l and anonimizado_em is not null", lojaId);
        int abertas = inteiro("select count(*) from solicitacao_titular where loja_id = :l and status = 'ABERTA'", lojaId);
        int vencidas = jdbc.sql("select count(*) from solicitacao_titular where loja_id = :l and status = 'ABERTA' and prazo_ate < :h")
                .param("l", lojaId).param("h", LocalDate.now(fuso)).query(Integer.class).single();
        Map<String, Integer> acoes = new java.util.TreeMap<>();
        jdbc.sql("select acao, cast(count(*) as integer) as n from auditoria where loja_id = :l and criada_em > now() - interval '24 hours' group by acao")
                .param("l", lojaId).query((rs, i) -> {
                    acoes.put(rs.getString("acao"), rs.getInt("n"));
                    return null;
                }).list();
        return new Suporte(OffsetDateTime.now(), versao, usuarios, sessoes, total, anon, abertas, vencidas, acoes,
                sessaoRetencaoDias, clienteSemMovimentoMeses, prazoSolicitacaoDias);
    }

    private int inteiro(String sql, UUID lojaId) {
        return jdbc.sql(sql).param("l", lojaId).query(Integer.class).single();
    }
}
