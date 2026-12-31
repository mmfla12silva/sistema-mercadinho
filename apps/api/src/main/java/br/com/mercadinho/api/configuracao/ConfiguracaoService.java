package br.com.mercadinho.api.configuracao;

import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.comum.NegocioException;
import java.math.BigDecimal;
import br.com.mercadinho.api.financeiro.CalendarioExpediente;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Configuração da loja: política de alçadas e fiado, meios de pagamento, terminais e nome.
 *
 * <p><b>Padrão sem configuração:</b> loja sem linha em {@code loja_politica} usa os valores padrão (versão 0), que
 * reproduzem o comportamento anterior: todo desconto exige aprovação, sangria acima do valor de
 * {@code mercadinho.caixa.limite-sangria-sem-autorizacao} exige autorização, sem alçada superior de estorno e
 * ajuste, todos os meios habilitados e terminal livre.
 *
 * <p><b>Alterações:</b> exigem LOJA_CONFIGURAR na loja da sessão, travam a linha da loja (gravações simultâneas se
 * enfileiram), usam a versão vista pelo cliente (409 se estiver velha), são auditadas com o valor anterior e o novo
 * e ficam no histórico imutável. Valem para operações futuras: o que já foi registrado guarda a regra do seu
 * registro (sangria pendente, ajuste pendente, vendas e títulos emitidos).
 */
@Service
public class ConfiguracaoService {

    public static final Set<String> MEIOS = Set.of("DINHEIRO", "CARTAO_DEBITO", "CARTAO_CREDITO", "PIX");
    public static final Set<Integer> PRAZOS_FIADO = Set.of(15, 30);
    public static final int PRAZO_FIADO_PADRAO = 15;
    public static final Set<String> EXCEDENTES_FIADO = Set.of("RESTITUIR");

    private static final BigDecimal MAX_VALOR = new BigDecimal("999999999999.99");
    private static final BigDecimal CEM = new BigDecimal("100");

    /** Alçadas e fiado da loja. Limites de estorno e ajuste nulos significam sem alçada superior. */
    public record Politica(int versao, BigDecimal descontoLimitePercentual, BigDecimal sangriaLimite,
                           BigDecimal estornoLimite, BigDecimal ajusteLimite, int fiadoPrazoDias,
                           boolean exigirTerminalCadastrado, OffsetDateTime atualizadaEm, UUID atualizadaPor) {
    }

    /** Valores novos da política; {@code versao} é a que o cliente leu (0 para loja ainda sem configuração gravada). */
    public record PoliticaPedido(int versao, BigDecimal descontoLimitePercentual, BigDecimal sangriaLimite,
                                 BigDecimal estornoLimite, BigDecimal ajusteLimite, int fiadoPrazoDias,
                                 boolean exigirTerminalCadastrado) {
    }

    public record MeioPagamento(String meio, boolean ativo) {
    }

    /** Data sem expediente cadastrada pela loja (feriado municipal, recesso). */
    public record DiaSemExpediente(LocalDate data, String descricao) {
    }

    /**
     * Dias sem expediente da loja além de domingos e feriados nacionais: datas avulsas e dias da semana ISO
     * (1 = segunda ... 6 = sábado).
     */
    public record CalendarioLoja(List<DiaSemExpediente> datas, List<Integer> diasSemana) {
    }

    public record Terminal(UUID id, String codigo, String nome, boolean ativo, OffsetDateTime criadoEm) {
    }

    public record Loja(UUID id, String nome, String fuso) {
    }

    public record Configuracao(Loja loja, Politica politica, List<MeioPagamento> meiosPagamento,
                               List<Terminal> terminais) {
    }

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;
    private final BigDecimal sangriaLimitePadrao;

    public ConfiguracaoService(JdbcClient jdbc, AuditoriaService auditoria,
                               @Value("${mercadinho.caixa.limite-sangria-sem-autorizacao:200.00}") BigDecimal sangriaLimitePadrao) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
        this.sangriaLimitePadrao = sangriaLimitePadrao.setScale(2, java.math.RoundingMode.HALF_UP);
    }

    // ---------- consulta ----------

    @Transactional(readOnly = true)
    public Configuracao obter(UUID lojaId) {
        return new Configuracao(loja(lojaId), politica(lojaId), meiosPagamento(lojaId), terminais(lojaId));
    }

    public Loja loja(UUID lojaId) {
        return jdbc.sql("select id, nome, fuso from loja where id = :l").param("l", lojaId).query(Loja.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "LOJA_NAO_ENCONTRADA", "Loja não encontrada."));
    }

    /** Política vigente da loja (padrão, versão 0, se nunca foi gravada). Usada pelo PDV, caixa e estoque. */
    public Politica politica(UUID lojaId) {
        return jdbc.sql("""
                select versao, desconto_limite_percentual, sangria_limite, estorno_limite, ajuste_limite,
                       fiado_prazo_dias, exigir_terminal_cadastrado, atualizada_em, atualizada_por
                from loja_politica where loja_id = :l
                """).param("l", lojaId).query(Politica.class).optional().orElseGet(this::padrao);
    }

    private Politica padrao() {
        return new Politica(0, BigDecimal.ZERO.setScale(2), sangriaLimitePadrao, null, null, PRAZO_FIADO_PADRAO, false,
                null, null);
    }

    /** Política padrão aprovada pela loja para o excedente da devolução de fiado: restituir ao cliente. */
    public static final String EXCEDENTE_FIADO_PADRAO = "RESTITUIR";

    /** Política do excedente da devolução de fiado parcialmente pago; sem outra gravada, vale {@code RESTITUIR}. */
    public String excedenteDevolucaoFiado(UUID lojaId) {
        return jdbc.sql("select excedente from loja_politica_devolucao_fiado where loja_id = :l").param("l", lojaId)
                .query(String.class).optional().orElse(EXCEDENTE_FIADO_PADRAO);
    }

    /**
     * Grava (ou, com nulo, retira) a política do excedente da devolução de fiado. Só RESTITUIR existe: devolve o
     * excedente ao cliente pelos meios em que ele pagou. Vale para devoluções futuras e é auditada.
     */
    @Transactional
    public String definirExcedenteDevolucaoFiado(SessaoUsuario ator, String excedente) {
        UUID lojaId = ator.lojaId();
        String novo = excedente == null || excedente.isBlank() ? null : excedente.trim().toUpperCase();
        if (novo != null && !EXCEDENTES_FIADO.contains(novo)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "POLITICA_EXCEDENTE_INVALIDA",
                    "Política do excedente desconhecida. Valores aceitos: " + String.join(", ", EXCEDENTES_FIADO) + ".");
        }
        travarLoja(lojaId);
        String anterior = excedenteDevolucaoFiado(lojaId);
        String vigente = novo == null ? EXCEDENTE_FIADO_PADRAO : novo;
        if (anterior.equals(vigente)) {
            return vigente;
        }
        if (novo == null) {
            jdbc.sql("delete from loja_politica_devolucao_fiado where loja_id = :l").param("l", lojaId).update();
        } else {
            jdbc.sql("""
                    insert into loja_politica_devolucao_fiado (loja_id, excedente, atualizada_por) values (:l, :e, :op)
                    on conflict (loja_id) do update set excedente = :e, atualizada_em = now(), atualizada_por = :op
                    """).param("l", lojaId).param("e", novo).param("op", ator.usuarioId()).update();
        }
        auditoria.registrar(lojaId, ator.usuarioId(), "LOJA_POLITICA_DEVOLUCAO_FIADO", "LOJA_POLITICA", lojaId.toString(),
                "excedente=" + anterior + "->" + vigente);
        return vigente;
    }

    // ---------- calendário de expediente ----------

    private static final int MAX_DATAS_SEM_EXPEDIENTE = 400;

    public CalendarioLoja calendario(UUID lojaId) {
        List<DiaSemExpediente> datas = jdbc.sql("""
                select data, descricao from loja_dia_sem_expediente where loja_id = :l order by data
                """).param("l", lojaId).query(DiaSemExpediente.class).list();
        List<Integer> semana = jdbc.sql("select dia_semana from loja_semana_sem_expediente where loja_id = :l order by 1")
                .param("l", lojaId).query(Integer.class).list();
        return new CalendarioLoja(datas, semana);
    }

    /** Calendário no formato usado para calcular vencimentos. */
    public CalendarioExpediente.Calendario calendarioExpediente(UUID lojaId) {
        CalendarioLoja c = calendario(lojaId);
        Set<LocalDate> datas = new HashSet<>();
        c.datas().forEach(d -> datas.add(d.data()));
        Set<DayOfWeek> semana = new HashSet<>();
        c.diasSemana().forEach(d -> semana.add(DayOfWeek.of(d)));
        return new CalendarioExpediente.Calendario(datas, semana);
    }

    /**
     * Substitui o calendário de expediente da loja. Vale para vencimentos futuros: os títulos já emitidos mantêm a
     * data gravada. A loja mantém ao menos um dia da semana (de segunda a sábado) com expediente. Auditado com o
     * calendário anterior e o novo.
     */
    @Transactional
    public CalendarioLoja definirCalendario(SessaoUsuario ator, List<DiaSemExpediente> datasPedidas, List<Integer> semanaPedida) {
        UUID lojaId = ator.lojaId();
        List<DiaSemExpediente> datasIn = datasPedidas == null ? List.of() : datasPedidas;
        List<Integer> semanaIn = semanaPedida == null ? List.of() : semanaPedida;
        if (datasIn.size() > MAX_DATAS_SEM_EXPEDIENTE) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CALENDARIO_INVALIDO",
                    "Informe até " + MAX_DATAS_SEM_EXPEDIENTE + " datas sem expediente.");
        }
        Map<LocalDate, String> datas = new java.util.TreeMap<>();
        for (DiaSemExpediente d : datasIn) {
            String descricao = d == null || d.descricao() == null ? "" : d.descricao().trim();
            if (d == null || d.data() == null || descricao.isEmpty() || descricao.length() > 80) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "CALENDARIO_INVALIDO",
                        "Cada data sem expediente precisa da data e de uma descrição de até 80 caracteres.");
            }
            if (datas.put(d.data(), descricao) != null) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "CALENDARIO_INVALIDO",
                        "A data " + d.data() + " foi informada mais de uma vez.");
            }
        }
        TreeSet<Integer> semana = new TreeSet<>();
        for (Integer d : semanaIn) {
            if (d == null || d < 1 || d > 6) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "CALENDARIO_INVALIDO",
                        "O dia da semana vai de 1 (segunda) a 6 (sábado); o domingo já é dia sem expediente.");
            }
            semana.add(d);
        }
        if (semana.size() >= 6) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CALENDARIO_INVALIDO",
                    "A loja precisa manter ao menos um dia da semana com expediente.");
        }
        travarLoja(lojaId);
        CalendarioLoja anterior = calendario(lojaId);
        jdbc.sql("delete from loja_dia_sem_expediente where loja_id = :l").param("l", lojaId).update();
        jdbc.sql("delete from loja_semana_sem_expediente where loja_id = :l").param("l", lojaId).update();
        for (var e : datas.entrySet()) {
            jdbc.sql("""
                    insert into loja_dia_sem_expediente (loja_id, data, descricao, atualizado_por) values (:l, :d, :t, :op)
                    """).param("l", lojaId).param("d", e.getKey()).param("t", e.getValue()).param("op", ator.usuarioId()).update();
        }
        for (Integer d : semana) {
            jdbc.sql("insert into loja_semana_sem_expediente (loja_id, dia_semana, atualizado_por) values (:l, :d, :op)")
                    .param("l", lojaId).param("d", d).param("op", ator.usuarioId()).update();
        }
        CalendarioLoja depois = calendario(lojaId);
        if (!anterior.equals(depois)) {
            auditoria.registrar(lojaId, ator.usuarioId(), "LOJA_CALENDARIO_EXPEDIENTE", "LOJA_POLITICA", lojaId.toString(),
                    "datas=" + datasTexto(anterior) + "->" + datasTexto(depois) + "; diasSemana=" + anterior.diasSemana()
                            + "->" + depois.diasSemana());
        }
        return depois;
    }

    private static String datasTexto(CalendarioLoja c) {
        return c.datas().stream().map(d -> d.data() + " " + d.descricao()).toList().toString();
    }

    // ---------- identificação obrigatória por valor ----------

    /** Valor a partir do qual a venda exige cliente identificado; nulo = identificação opcional fora do fiado (padrão). */
    public BigDecimal identificacaoValorMinimo(UUID lojaId) {
        return jdbc.sql("select valor_minimo from loja_politica_identificacao where loja_id = :l").param("l", lojaId)
                .query(BigDecimal.class).optional().orElse(null);
    }

    /**
     * Grava (ou, com nulo, retira) o valor a partir do qual a venda exige cliente identificado e com cadastro válido.
     * Vale para vendas futuras e é auditada com o valor anterior e o novo.
     */
    @Transactional
    public BigDecimal definirIdentificacaoValorMinimo(SessaoUsuario ator, BigDecimal valorMinimo) {
        UUID lojaId = ator.lojaId();
        BigDecimal novo = null;
        if (valorMinimo != null) {
            novo = valor(valorMinimo, "valorMinimo", false);
            if (novo.signum() == 0) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "VALOR_INVALIDO",
                        "valorMinimo deve ser maior que zero; para voltar à identificação opcional, envie nulo.");
            }
        }
        travarLoja(lojaId);
        BigDecimal anterior = identificacaoValorMinimo(lojaId);
        if (java.util.Objects.equals(anterior == null ? null : anterior.setScale(2), novo)) {
            return anterior;
        }
        if (novo == null) {
            jdbc.sql("delete from loja_politica_identificacao where loja_id = :l").param("l", lojaId).update();
        } else {
            jdbc.sql("""
                    insert into loja_politica_identificacao (loja_id, valor_minimo, atualizada_por) values (:l, :v, :op)
                    on conflict (loja_id) do update set valor_minimo = :v, atualizada_em = now(), atualizada_por = :op
                    """).param("l", lojaId).param("v", novo).param("op", ator.usuarioId()).update();
        }
        auditoria.registrar(lojaId, ator.usuarioId(), "LOJA_POLITICA_IDENTIFICACAO", "LOJA_POLITICA", lojaId.toString(),
                "valorMinimo=" + (anterior == null ? "opcional" : anterior) + "->" + (novo == null ? "opcional" : novo));
        return novo;
    }

    public List<MeioPagamento> meiosPagamento(UUID lojaId) {
        var configurados = jdbc.sql("select meio, ativo from loja_meio_pagamento where loja_id = :l")
                .param("l", lojaId).query(MeioPagamento.class).list();
        List<MeioPagamento> resultado = new ArrayList<>();
        for (String meio : MEIOS.stream().sorted().toList()) {
            boolean ativo = configurados.stream().filter(m -> m.meio().equals(meio)).map(MeioPagamento::ativo)
                    .findFirst().orElse(true);
            resultado.add(new MeioPagamento(meio, ativo));
        }
        return resultado;
    }

    public boolean meioAtivo(UUID lojaId, String meio) {
        return jdbc.sql("select ativo from loja_meio_pagamento where loja_id = :l and meio = :m")
                .param("l", lojaId).param("m", meio).query(Boolean.class).optional().orElse(true);
    }

    public List<Terminal> terminais(UUID lojaId) {
        return jdbc.sql("""
                select id, codigo, nome, ativo, criado_em from terminal where loja_id = :l order by lower(codigo)
                """).param("l", lojaId).query(Terminal.class).list();
    }

    /**
     * Regra de abertura de turno: com a política exigindo terminal cadastrado, o terminal precisa existir na loja
     * e estar ativo. Sem a exigência, qualquer identificação é aceita, mas um terminal cadastrado e desativado
     * continua recusado (foi tirado de uso de propósito).
     */
    public void conferirTerminalParaTurno(UUID lojaId, String terminal) {
        var cadastrado = jdbc.sql("select ativo from terminal where loja_id = :l and lower(codigo) = lower(:c)")
                .param("l", lojaId).param("c", terminal).query(Boolean.class).optional();
        if (cadastrado.isPresent() && !cadastrado.get()) {
            throw new NegocioException(HttpStatus.CONFLICT, "TERMINAL_INATIVO",
                    "O terminal " + terminal + " está desativado nesta loja.");
        }
        if (cadastrado.isEmpty() && politica(lojaId).exigirTerminalCadastrado()) {
            throw new NegocioException(HttpStatus.CONFLICT, "TERMINAL_NAO_CADASTRADO",
                    "O terminal " + terminal + " não está cadastrado nesta loja.");
        }
    }

    // ---------- alterações ----------

    @Transactional
    public Politica atualizarPolitica(SessaoUsuario ator, PoliticaPedido p) {
        UUID lojaId = ator.lojaId();
        BigDecimal desconto = percentual(p.descontoLimitePercentual());
        BigDecimal sangria = valor(p.sangriaLimite(), "sangriaLimite", false);
        BigDecimal estorno = valor(p.estornoLimite(), "estornoLimite", true);
        BigDecimal ajuste = valor(p.ajusteLimite(), "ajusteLimite", true);
        if (!PRAZOS_FIADO.contains(p.fiadoPrazoDias())) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PRAZO_FIADO_INVALIDO",
                    "O prazo padrão do fiado deve ser 15 ou 30 dias.");
        }
        travarLoja(lojaId);
        Politica atual = politica(lojaId);
        if (atual.versao() != p.versao()) {
            throw new NegocioException(HttpStatus.CONFLICT, "VERSAO_DESATUALIZADA",
                    "A configuração foi alterada por outra pessoa (versão atual " + atual.versao()
                            + "). Recarregue e confira antes de salvar.");
        }
        int nova = atual.versao() + 1;
        jdbc.sql("""
                insert into loja_politica (loja_id, versao, desconto_limite_percentual, sangria_limite, estorno_limite,
                                           ajuste_limite, fiado_prazo_dias, exigir_terminal_cadastrado, atualizada_por)
                values (:l, :v, :d, :s, :e, :a, :f, :t, :op)
                on conflict (loja_id) do update set versao = :v, desconto_limite_percentual = :d, sangria_limite = :s,
                    estorno_limite = :e, ajuste_limite = :a, fiado_prazo_dias = :f, exigir_terminal_cadastrado = :t,
                    atualizada_em = now(), atualizada_por = :op
                """)
                .param("l", lojaId).param("v", nova).param("d", desconto).param("s", sangria).param("e", estorno)
                .param("a", ajuste).param("f", p.fiadoPrazoDias()).param("t", p.exigirTerminalCadastrado())
                .param("op", ator.usuarioId()).update();
        jdbc.sql("""
                insert into loja_politica_historico (id, loja_id, versao, desconto_limite_percentual, sangria_limite,
                    estorno_limite, ajuste_limite, fiado_prazo_dias, exigir_terminal_cadastrado, alterada_por)
                values (:id, :l, :v, :d, :s, :e, :a, :f, :t, :op)
                """)
                .param("id", UUID.randomUUID()).param("l", lojaId).param("v", nova).param("d", desconto)
                .param("s", sangria).param("e", estorno).param("a", ajuste).param("f", p.fiadoPrazoDias())
                .param("t", p.exigirTerminalCadastrado()).param("op", ator.usuarioId()).update();
        Politica depois = politica(lojaId);
        auditoria.registrar(lojaId, ator.usuarioId(), "LOJA_POLITICA_ALTERADA", "LOJA_POLITICA", lojaId.toString(),
                "v" + atual.versao() + "->v" + nova + " " + diff(atual, depois));
        return depois;
    }

    @Transactional
    public Loja renomear(SessaoUsuario ator, String nome) {
        UUID lojaId = ator.lojaId();
        String n = nome == null ? "" : nome.trim();
        if (n.isEmpty() || n.length() > 120) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "NOME_INVALIDO", "Informe o nome da loja (até 120 caracteres).");
        }
        travarLoja(lojaId);
        String anterior = loja(lojaId).nome();
        if (!anterior.equals(n)) {
            jdbc.sql("update loja set nome = :n where id = :l").param("n", n).param("l", lojaId).update();
            auditoria.registrar(lojaId, ator.usuarioId(), "LOJA_NOME_ALTERADO", "LOJA", lojaId.toString(),
                    "nome: '" + anterior + "' -> '" + n + "'");
        }
        return loja(lojaId);
    }

    /** Troca o fuso da loja. Passa a valer na hora para vendas, relatórios, vencimentos e validade. */
    @Transactional
    public Loja definirFuso(SessaoUsuario ator, String fuso) {
        UUID lojaId = ator.lojaId();
        if (fuso == null || !FusoDaLoja.ACEITOS.contains(fuso)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "FUSO_INVALIDO", "Escolha um dos fusos horários do Brasil.");
        }
        travarLoja(lojaId);
        String anterior = loja(lojaId).fuso();
        if (!anterior.equals(fuso)) {
            jdbc.sql("update loja set fuso = :f where id = :l").param("f", fuso).param("l", lojaId).update();
            auditoria.registrar(lojaId, ator.usuarioId(), "LOJA_FUSO_ALTERADO", "LOJA", lojaId.toString(),
                    "fuso: '" + anterior + "' -> '" + fuso + "'");
        }
        return loja(lojaId);
    }

    /** Habilita ou desabilita o meio para vendas futuras. A loja precisa manter ao menos um meio habilitado. */
    @Transactional
    public List<MeioPagamento> definirMeio(SessaoUsuario ator, String meio, boolean ativo) {
        UUID lojaId = ator.lojaId();
        if (meio == null || !MEIOS.contains(meio)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "MEIO_INVALIDO",
                    "O meio deve ser DINHEIRO, CARTAO_DEBITO, CARTAO_CREDITO ou PIX.");
        }
        travarLoja(lojaId);
        boolean anterior = meioAtivo(lojaId, meio);
        if (anterior != ativo) {
            if (!ativo && meiosPagamento(lojaId).stream().filter(m -> m.ativo() && !m.meio().equals(meio)).findAny().isEmpty()) {
                throw new NegocioException(HttpStatus.CONFLICT, "ULTIMO_MEIO_ATIVO",
                        "A loja precisa manter ao menos um meio de pagamento habilitado.");
            }
            jdbc.sql("""
                    insert into loja_meio_pagamento (loja_id, meio, ativo, atualizado_por) values (:l, :m, :a, :op)
                    on conflict (loja_id, meio) do update set ativo = :a, atualizado_em = now(), atualizado_por = :op
                    """).param("l", lojaId).param("m", meio).param("a", ativo).param("op", ator.usuarioId()).update();
            auditoria.registrar(lojaId, ator.usuarioId(), "LOJA_MEIO_PAGAMENTO_ALTERADO", "MEIO_PAGAMENTO", meio,
                    "ativo: " + anterior + " -> " + ativo);
        }
        return meiosPagamento(lojaId);
    }

    @Transactional
    public Terminal criarTerminal(SessaoUsuario ator, String codigo, String nome) {
        UUID lojaId = ator.lojaId();
        String c = codigo == null ? "" : codigo.trim();
        String n = nome == null ? "" : nome.trim();
        if (c.isEmpty() || c.length() > 40 || n.isEmpty() || n.length() > 80) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "TERMINAL_INVALIDO",
                    "Informe o código (até 40 caracteres) e o nome (até 80) do terminal.");
        }
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("insert into terminal (id, loja_id, codigo, nome) values (:id, :l, :c, :n)")
                    .param("id", id).param("l", lojaId).param("c", c).param("n", n).update();
        } catch (DuplicateKeyException e) {
            throw new NegocioException(HttpStatus.CONFLICT, "TERMINAL_DUPLICADO",
                    "Já existe um terminal com o código " + c + " nesta loja.");
        }
        auditoria.registrar(lojaId, ator.usuarioId(), "LOJA_TERMINAL_CRIADO", "TERMINAL", id.toString(),
                "codigo=" + c + " nome=" + n);
        return terminal(lojaId, id);
    }

    /** Altera nome e situação. Desativar não encerra turno aberto (a operação em andamento segue), só impede novas aberturas. */
    @Transactional
    public Terminal atualizarTerminal(SessaoUsuario ator, UUID terminalId, String nome, boolean ativo) {
        UUID lojaId = ator.lojaId();
        String n = nome == null ? "" : nome.trim();
        if (n.isEmpty() || n.length() > 80) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "TERMINAL_INVALIDO", "Informe o nome do terminal (até 80 caracteres).");
        }
        Terminal atual = jdbc.sql("""
                select id, codigo, nome, ativo, criado_em from terminal where id = :id and loja_id = :l for update
                """).param("id", terminalId).param("l", lojaId).query(Terminal.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "TERMINAL_NAO_ENCONTRADO",
                        "Terminal não encontrado nesta loja."));
        if (!atual.nome().equals(n) || atual.ativo() != ativo) {
            jdbc.sql("update terminal set nome = :n, ativo = :a where id = :id and loja_id = :l")
                    .param("n", n).param("a", ativo).param("id", terminalId).param("l", lojaId).update();
            auditoria.registrar(lojaId, ator.usuarioId(), "LOJA_TERMINAL_ALTERADO", "TERMINAL", terminalId.toString(),
                    "codigo=" + atual.codigo() + " nome: '" + atual.nome() + "' -> '" + n + "' ativo: " + atual.ativo()
                            + " -> " + ativo);
        }
        return terminal(lojaId, terminalId);
    }

    private Terminal terminal(UUID lojaId, UUID id) {
        return jdbc.sql("select id, codigo, nome, ativo, criado_em from terminal where id = :id and loja_id = :l")
                .param("id", id).param("l", lojaId).query(Terminal.class).single();
    }

    // ---------- apoio ----------

    /** Serializa as alterações de configuração da loja (política, meios, nome). */
    private void travarLoja(UUID lojaId) {
        jdbc.sql("select id from loja where id = :l for update").param("l", lojaId).query(UUID.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "LOJA_NAO_ENCONTRADA", "Loja não encontrada."));
    }

    private static BigDecimal percentual(BigDecimal v) {
        if (v == null || v.signum() < 0 || v.compareTo(CEM) > 0 || v.stripTrailingZeros().scale() > 2) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PERCENTUAL_INVALIDO",
                    "O limite de desconto deve ficar entre 0 e 100, com até 2 casas decimais.");
        }
        return v.setScale(2, java.math.RoundingMode.UNNECESSARY);
    }

    private static BigDecimal valor(BigDecimal v, String campo, boolean opcional) {
        if (v == null) {
            if (opcional) {
                return null;
            }
            throw new NegocioException(HttpStatus.BAD_REQUEST, "VALOR_INVALIDO", "Informe " + campo + ".");
        }
        if (v.signum() < 0 || v.compareTo(MAX_VALOR) > 0 || v.stripTrailingZeros().scale() > 2) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "VALOR_INVALIDO",
                    campo + " deve ser zero ou mais, com até 2 casas decimais.");
        }
        return v.setScale(2, java.math.RoundingMode.UNNECESSARY);
    }

    private static String diff(Politica a, Politica d) {
        List<String> mudancas = new ArrayList<>();
        comparar(mudancas, "descontoLimitePercentual", a.descontoLimitePercentual(), d.descontoLimitePercentual());
        comparar(mudancas, "sangriaLimite", a.sangriaLimite(), d.sangriaLimite());
        comparar(mudancas, "estornoLimite", a.estornoLimite(), d.estornoLimite());
        comparar(mudancas, "ajusteLimite", a.ajusteLimite(), d.ajusteLimite());
        comparar(mudancas, "fiadoPrazoDias", a.fiadoPrazoDias(), d.fiadoPrazoDias());
        comparar(mudancas, "exigirTerminalCadastrado", a.exigirTerminalCadastrado(), d.exigirTerminalCadastrado());
        return mudancas.isEmpty() ? "sem mudança de valores" : String.join("; ", mudancas);
    }

    private static void comparar(List<String> mudancas, String campo, Object antes, Object depois) {
        boolean igual = antes instanceof BigDecimal x && depois instanceof BigDecimal y ? x.compareTo(y) == 0
                : java.util.Objects.equals(antes, depois);
        if (!igual) {
            mudancas.add(campo + ": " + (antes == null ? "sem limite" : antes) + " -> "
                    + (depois == null ? "sem limite" : depois));
        }
    }

}
