package br.com.mercadinho.api.privacidade;

import br.com.mercadinho.api.configuracao.FusoDaLoja;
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
import org.springframework.security.crypto.password.PasswordEncoder;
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
                           int clientesElegiveis, boolean anonimizouClientes, int clientesAnonimizados,
                           int operadorRevogadoMeses, int operadoresElegiveis, boolean anonimizouOperadores,
                           int operadoresAnonimizados) {
    }

    /** Prazos e textos da loja. {@code versao} 0 = ainda não configurada (valem os padrões provisórios). */
    public record Politica(int versao, int prazoSolicitacaoDias, int sessaoRetencaoDias, int clienteSemMovimentoMeses,
                           int operadorRevogadoMeses, String encarregadoNome, String encarregadoContato,
                           String avisoPrivacidade, OffsetDateTime atualizadaEm) {
    }

    /** Parte da política que qualquer operador que cadastra clientes pode ler (para informar o titular). */
    public record Aviso(int versao, String encarregadoNome, String encarregadoContato, String avisoPrivacidade) {
    }

    /** Operador com acesso revogado na loja. {@code elegivel}: sem acesso ativo em nenhuma loja. */
    public record Operador(UUID id, String nome, String email, OffsetDateTime revogadoEm, boolean anonimizado,
                           boolean elegivel, boolean alemDoPrazo) {
    }

    public record Suporte(OffsetDateTime geradoEm, String versaoEsquema, int usuariosAtivos, int sessoesAtivas,
                          int clientes, int clientesAnonimizados, int solicitacoesAbertas, int solicitacoesVencidas,
                          Map<String, Integer> auditoriaUltimas24h, int retencaoSessaoDias,
                          int clienteSemMovimentoMeses, int prazoSolicitacaoDias, int politicaVersao) {
    }

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;
    private final ClienteService clientes;
    private final PasswordEncoder encoder;
    private final FusoDaLoja fusos;
    private final int padraoPrazoSolicitacaoDias;
    private final int padraoSessaoRetencaoDias;
    private final int padraoClienteSemMovimentoMeses;
    private final int padraoOperadorRevogadoMeses;

    public PrivacidadeService(JdbcClient jdbc, AuditoriaService auditoria, ClienteService clientes, PasswordEncoder encoder,
                              FusoDaLoja fusos,
                              @Value("${mercadinho.privacidade.prazo-solicitacao-dias:15}") int prazoSolicitacaoDias,
                              @Value("${mercadinho.privacidade.sessao-retencao-dias:30}") int sessaoRetencaoDias,
                              @Value("${mercadinho.privacidade.cliente-sem-movimento-meses:60}") int clienteSemMovimentoMeses,
                              @Value("${mercadinho.privacidade.operador-revogado-meses:12}") int operadorRevogadoMeses) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
        this.clientes = clientes;
        this.encoder = encoder;
        this.fusos = fusos;
        this.padraoPrazoSolicitacaoDias = prazoSolicitacaoDias;
        this.padraoSessaoRetencaoDias = sessaoRetencaoDias;
        this.padraoClienteSemMovimentoMeses = clienteSemMovimentoMeses;
        this.padraoOperadorRevogadoMeses = operadorRevogadoMeses;
    }

    // ---------- política da loja (prazos, aviso e encarregado) ----------

    /** Política vigente da loja; sem configuração, os padrões provisórios de {@code application.yml} (versão 0). */
    @Transactional(readOnly = true)
    public Politica politica(UUID lojaId) {
        return jdbc.sql("""
                select versao, prazo_solicitacao_dias, sessao_retencao_dias, cliente_sem_movimento_meses,
                       operador_revogado_meses, encarregado_nome, encarregado_contato, aviso_privacidade, atualizada_em
                from loja_politica_privacidade where loja_id = :l
                """).param("l", lojaId).query(Politica.class).optional()
                .orElseGet(() -> new Politica(0, padraoPrazoSolicitacaoDias, padraoSessaoRetencaoDias,
                        padraoClienteSemMovimentoMeses, padraoOperadorRevogadoMeses, null, null, null, null));
    }

    @Transactional(readOnly = true)
    public Aviso aviso(UUID lojaId) {
        Politica p = politica(lojaId);
        return new Aviso(p.versao(), p.encarregadoNome(), p.encarregadoContato(), p.avisoPrivacidade());
    }

    /**
     * Grava os prazos e textos da loja. {@code versaoEsperada} é a versão que o administrador viu (0 se nunca
     * configurada): outra alteração no meio tempo devolve 409 {@code POLITICA_DESATUALIZADA}. Os limites protegem contra
     * prazos que apagariam dados cedo demais ou que nunca venceriam.
     */
    @Transactional
    public Politica salvarPolitica(SessaoUsuario ator, int versaoEsperada, Politica n) {
        intervalo("prazoSolicitacaoDias", n.prazoSolicitacaoDias(), 1, 60);
        intervalo("sessaoRetencaoDias", n.sessaoRetencaoDias(), 1, 365);
        intervalo("clienteSemMovimentoMeses", n.clienteSemMovimentoMeses(), 12, 240);
        intervalo("operadorRevogadoMeses", n.operadorRevogadoMeses(), 1, 120);
        String nome = limpar(n.encarregadoNome(), 120, "encarregadoNome");
        String contato = limpar(n.encarregadoContato(), 200, "encarregadoContato");
        String aviso = limpar(n.avisoPrivacidade(), 4000, "avisoPrivacidade");
        jdbc.sql("select id from loja where id = :l for update").param("l", ator.lojaId()).query(UUID.class).single();
        int atual = jdbc.sql("select versao from loja_politica_privacidade where loja_id = :l")
                .param("l", ator.lojaId()).query(Integer.class).optional().orElse(0);
        if (atual != versaoEsperada) {
            throw new NegocioException(HttpStatus.CONFLICT, "POLITICA_DESATUALIZADA",
                    "A política foi alterada por outra pessoa (versão " + atual + "). Recarregue e confira antes de salvar.");
        }
        String sql = atual == 0
                ? """
                  insert into loja_politica_privacidade (loja_id, prazo_solicitacao_dias, sessao_retencao_dias,
                      cliente_sem_movimento_meses, operador_revogado_meses, encarregado_nome, encarregado_contato,
                      aviso_privacidade, atualizada_por)
                  values (:l, :a, :b, :c, :d, :e, :f, :g, :u)
                  """
                : """
                  update loja_politica_privacidade set versao = versao + 1, prazo_solicitacao_dias = :a,
                      sessao_retencao_dias = :b, cliente_sem_movimento_meses = :c, operador_revogado_meses = :d,
                      encarregado_nome = :e, encarregado_contato = :f, aviso_privacidade = :g, atualizada_em = now(),
                      atualizada_por = :u where loja_id = :l
                  """;
        jdbc.sql(sql).param("l", ator.lojaId()).param("a", n.prazoSolicitacaoDias()).param("b", n.sessaoRetencaoDias())
                .param("c", n.clienteSemMovimentoMeses()).param("d", n.operadorRevogadoMeses()).param("e", nome)
                .param("f", contato).param("g", aviso).param("u", ator.usuarioId()).update();
        auditoria.registrar(ator.lojaId(), ator.usuarioId(), "POLITICA_PRIVACIDADE_ALTERADA", "LOJA", ator.lojaId().toString(),
                "versao=" + (atual + 1) + " solicitacaoDias=" + n.prazoSolicitacaoDias() + " sessaoDias="
                        + n.sessaoRetencaoDias() + " clienteMeses=" + n.clienteSemMovimentoMeses() + " operadorMeses="
                        + n.operadorRevogadoMeses() + " aviso=" + (aviso == null ? 0 : aviso.length()) + "c");
        return politica(ator.lojaId());
    }

    private static void intervalo(String campo, int valor, int min, int max) {
        if (valor < min || valor > max) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PRAZO_INVALIDO",
                    "O prazo " + campo + " deve ficar entre " + min + " e " + max + ".");
        }
    }

    private static String limpar(String v, int max, String campo) {
        String t = v == null || v.isBlank() ? null : v.trim();
        if (t != null && t.length() > max) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "TEXTO_INVALIDO", "O campo " + campo + " aceita até " + max + " caracteres.");
        }
        return t;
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
        LocalDate prazo = fusos.hoje(ator.lojaId()).plusDays(politica(ator.lojaId()).prazoSolicitacaoDias());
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
    public Descarte descartar(UUID lojaId, UUID operadorId, boolean simular, boolean anonimizarClientes,
                              boolean anonimizarOperadores) {
        Politica pol = politica(lojaId);
        OffsetDateTime corteSessao = OffsetDateTime.now().minusDays(pol.sessaoRetencaoDias());
        OffsetDateTime corteCliente = OffsetDateTime.now().minusMonths(pol.clienteSemMovimentoMeses());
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
        List<UUID> operadoresElegiveis = operadoresAlemDoPrazo(lojaId, pol.operadorRevogadoMeses());
        int operadoresAnonimizados = 0;
        if (!simular && anonimizarOperadores) {
            for (UUID id : operadoresElegiveis) {
                if (anonimizarUsuario(lojaId, operadorId, id, "retencao")) {
                    operadoresAnonimizados++;
                }
            }
        }
        if (!simular && (sessoes > 0 || anonimizados > 0 || operadoresAnonimizados > 0 || operadorId != null)) {
            auditoria.registrar(lojaId, operadorId, "DESCARTE_RETENCAO_EXECUTADO", "LOJA", lojaId.toString(),
                    "sessoes=" + sessoes + " clientesAnonimizados=" + anonimizados + " operadoresAnonimizados="
                            + operadoresAnonimizados);
        }
        return new Descarte(simular, pol.sessaoRetencaoDias(), sessoes, pol.clienteSemMovimentoMeses(), elegiveis.size(),
                !simular && anonimizarClientes, anonimizados, pol.operadorRevogadoMeses(), operadoresElegiveis.size(),
                !simular && anonimizarOperadores, operadoresAnonimizados);
    }

    // ---------- dados de operadores ----------

    /** Operadores com acesso revogado nesta loja, com o que decide se o cadastro pode ser anonimizado. */
    @Transactional(readOnly = true)
    public List<Operador> operadores(UUID lojaId) {
        int meses = politica(lojaId).operadorRevogadoMeses();
        return jdbc.sql("""
                select u.id, u.nome, u.email, v.revogado_em, (u.anonimizado_em is not null) as anonimizado,
                       (u.anonimizado_em is null and not exists
                           (select 1 from vinculo_loja x where x.usuario_id = u.id and x.ativo)) as elegivel,
                       (v.revogado_em < :corte) as alem_do_prazo
                from vinculo_loja v join usuario u on u.id = v.usuario_id
                where v.loja_id = :l and not v.ativo
                order by v.revogado_em desc, u.id limit 200
                """).param("l", lojaId).param("corte", OffsetDateTime.now().minusMonths(meses))
                .query(Operador.class).list();
    }

    /** Ids dos operadores revogados nesta loja além do prazo, ainda sem acesso ativo em nenhuma loja e não anonimizados. */
    private List<UUID> operadoresAlemDoPrazo(UUID lojaId, int meses) {
        return jdbc.sql("""
                select u.id from vinculo_loja v join usuario u on u.id = v.usuario_id
                where v.loja_id = :l and not v.ativo and v.revogado_em < :corte and u.anonimizado_em is null
                  and not exists (select 1 from vinculo_loja x where x.usuario_id = u.id and x.ativo)
                order by v.revogado_em, u.id
                """).param("l", lojaId).param("corte", OffsetDateTime.now().minusMonths(meses)).query(UUID.class).list();
    }

    /**
     * Anonimiza o cadastro de um operador cujo acesso foi revogado: nome, e-mail e senha deixam de existir e o
     * cadastro fica inativo. Registros que o citam (vendas, caixa, auditoria) guardam só o identificador. Recusa com
     * 409 {@code OPERADOR_COM_ACESSO_ATIVO} se ele ainda tem acesso em alguma loja. Idempotente.
     */
    @Transactional
    public boolean anonimizarOperador(SessaoUsuario ator, UUID usuarioId, String motivo) {
        String m = motivo == null ? "" : motivo.trim();
        if (m.length() < 5 || m.length() > 300) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "MOTIVO_INVALIDO",
                    "Registre o motivo (5 a 300 caracteres), sem repetir nome, e-mail ou documento.");
        }
        return anonimizarUsuario(ator.lojaId(), ator.usuarioId(), usuarioId, "motivo=" + m);
    }

    private boolean anonimizarUsuario(UUID lojaId, UUID atorId, UUID usuarioId, String origem) {
        Integer vinculo = jdbc.sql("select count(*) from vinculo_loja where usuario_id = :u and loja_id = :l and not ativo")
                .param("u", usuarioId).param("l", lojaId).query(Integer.class).single();
        if (vinculo == 0) {
            throw new NegocioException(HttpStatus.NOT_FOUND, "OPERADOR_NAO_ENCONTRADO",
                    "Não há operador com acesso revogado nesta loja com esse identificador.");
        }
        Boolean ja = jdbc.sql("select anonimizado_em is not null from usuario where id = :u for update")
                .param("u", usuarioId).query(Boolean.class).single();
        if (ja) {
            return false;
        }
        Integer ativos = jdbc.sql("select count(*) from vinculo_loja where usuario_id = :u and ativo")
                .param("u", usuarioId).query(Integer.class).single();
        if (ativos > 0) {
            throw new NegocioException(HttpStatus.CONFLICT, "OPERADOR_COM_ACESSO_ATIVO",
                    "O operador ainda tem acesso ativo em uma loja. Revogue o acesso antes de anonimizar o cadastro.");
        }
        jdbc.sql("""
                update usuario set nome = 'Operador anonimizado', email = :email, senha_hash = :hash, ativo = false,
                                   anonimizado_em = now() where id = :u
                """).param("email", "anonimizado-" + usuarioId + "@anonimo.invalid")
                .param("hash", encoder.encode(UUID.randomUUID().toString())).param("u", usuarioId).update();
        jdbc.sql("update sessao set revogada_em = coalesce(revogada_em, now()) where usuario_id = :u").param("u", usuarioId).update();
        auditoria.registrar(lojaId, atorId, "OPERADOR_ANONIMIZADO", "USUARIO", usuarioId.toString(), origem);
        return true;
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
                .param("l", lojaId).param("h", fusos.hoje(lojaId)).query(Integer.class).single();
        Map<String, Integer> acoes = new java.util.TreeMap<>();
        jdbc.sql("select acao, cast(count(*) as integer) as n from auditoria where loja_id = :l and criada_em > now() - interval '24 hours' group by acao")
                .param("l", lojaId).query((rs, i) -> {
                    acoes.put(rs.getString("acao"), rs.getInt("n"));
                    return null;
                }).list();
        Politica pol = politica(lojaId);
        return new Suporte(OffsetDateTime.now(), versao, usuarios, sessoes, total, anon, abertas, vencidas, acoes,
                pol.sessaoRetencaoDias(), pol.clienteSemMovimentoMeses(), pol.prazoSolicitacaoDias(), pol.versao());
    }

    private int inteiro(String sql, UUID lojaId) {
        return jdbc.sql(sql).param("l", lojaId).query(Integer.class).single();
    }
}
