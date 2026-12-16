package br.com.mercadinho.api.maquininha;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.caixa.CaixaService;
import br.com.mercadinho.api.comum.NegocioException;
import br.com.mercadinho.api.configuracao.ConfiguracaoService;
import br.com.mercadinho.api.maquininha.MaquininhaProvedor.Pedido;
import br.com.mercadinho.api.maquininha.MaquininhaProvedor.ProvedorIndisponivelException;
import br.com.mercadinho.api.maquininha.MaquininhaProvedor.Resposta;
import br.com.mercadinho.api.maquininha.MaquininhaProvedor.Situacao;
import br.com.mercadinho.api.venda.VendaService.Meio;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Cobrança no terminal de cartão (PDV-05, #92). A tentativa é gravada e confirmada <b>antes</b> de falar com o
 * provedor; só então o valor exato é enviado. Se a resposta se perder (timeout, queda, reinício), a tentativa original
 * é consultada pela correlação: nunca se cobra de novo sem esclarecê-la, e enquanto houver tentativa em aberto no
 * terminal nenhuma outra cobrança nasce nele. Aprovação gera uma única transação, que a venda vincula uma única vez
 * ({@link #vincularAVenda}). Cancelamento e estorno exigem permissão, ficam ligados à transação original e são
 * auditados. Nada aqui guarda PAN, CVV ou segredo.
 *
 * <p>Os passos de leitura e gravação rodam em transações curtas; a chamada ao provedor de uma <i>nova</i> cobrança
 * acontece fora de transação, para não segurar trava de turno durante a espera do cliente no terminal.
 */
@Service
public class MaquininhaService {

    private static final Logger LOG = LoggerFactory.getLogger(MaquininhaService.class);
    private static final Set<String> EM_ABERTO = Set.of("INICIADA", "PENDENTE");
    private static final BigDecimal VALOR_MAXIMO = new BigDecimal("999999.99");

    public record Transacao(UUID id, UUID turnoId, String terminal, UUID operadorId, String chaveOperacao,
                            String provedor, Meio meio, BigDecimal valor, int parcelas, String status,
                            String referenciaProvedor, String bandeira, String ultimosDigitos, String motivo,
                            boolean resolucaoManual, BigDecimal valorEstornado, UUID vendaId,
                            OffsetDateTime criadaEm, OffsetDateTime atualizadaEm) {
    }

    public record Evento(UUID id, String tipo, String status, BigDecimal valor, String chaveOperacao, UUID operadorId,
                         String referencia, String detalhe, OffsetDateTime criadoEm) {
    }

    public record TransacaoDetalhada(Transacao transacao, List<Evento> eventos) {
    }

    /** {@code repetido}: a chave já existia e a tentativa original foi devolvida, sem nova cobrança. */
    public record Resultado(Transacao transacao, boolean repetido) {
    }

    private record Existente(UUID id, String impressao) {
    }

    private record Bloqueio(UUID id, String status) {
    }

    private static final String SELECT = """
            select id, turno_id, terminal, operador_id, chave_operacao, provedor, meio, valor, parcelas, status,
                   referencia_provedor, bandeira, ultimos_digitos, motivo, resolucao_manual, valor_estornado, venda_id,
                   criada_em, atualizada_em
            from cartao_transacao
            """;

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;
    private final CaixaService caixa;
    private final ConfiguracaoService configuracao;
    private final MaquininhaProvedor provedor;
    private final Acesso acesso;
    private final TransactionTemplate tx;
    private final int parcelasMaximas;

    public MaquininhaService(JdbcClient jdbc, AuditoriaService auditoria, CaixaService caixa,
                             ConfiguracaoService configuracao, MaquininhaProvedor provedor, Acesso acesso,
                             PlatformTransactionManager tm,
                             @Value("${mercadinho.maquininha.parcelas-maximas:1}") int parcelasMaximas) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
        this.caixa = caixa;
        this.configuracao = configuracao;
        this.provedor = provedor;
        this.acesso = acesso;
        this.tx = new TransactionTemplate(tm);
        this.parcelasMaximas = Math.max(1, parcelasMaximas);
    }

    /** Verdadeiro quando a loja já homologou um provedor; sem ele o registro manual do cartão segue como antes. */
    public boolean integrada() {
        return provedor.configurado();
    }

    public int parcelasMaximas() {
        return parcelasMaximas;
    }

    // ---------- cobrança ----------

    /**
     * Inicia a cobrança do valor exato no terminal do turno. Reenvio com a mesma chave e o mesmo conteúdo devolve a
     * tentativa original (consultando o provedor se ela ainda estiver em aberto); com outro conteúdo é conflito.
     */
    public Resultado iniciar(SessaoUsuario ator, String chave, UUID turnoId, Meio meio, BigDecimal valorPedido,
                             Integer parcelasPedidas) {
        exigirConfigurada();
        UUID lojaId = ator.lojaId();
        String chaveNorm = normalizarChave(chave);
        BigDecimal valor = normalizarValor(valorPedido);
        if (meio != Meio.CARTAO_DEBITO && meio != Meio.CARTAO_CREDITO) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "MEIO_INVALIDO",
                    "A maquininha cobra apenas cartão de débito ou de crédito.");
        }
        int parcelas = parcelasPedidas == null ? 1 : parcelasPedidas;
        if (parcelas < 1 || (meio == Meio.CARTAO_DEBITO && parcelas != 1) || parcelas > parcelasMaximas) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PARCELAS_INVALIDAS", meio == Meio.CARTAO_DEBITO
                    ? "Débito é sempre à vista."
                    : "Parcelamento de 1 a " + parcelasMaximas + " vez(es) neste piloto. A loja ainda define o parcelamento aprovado.");
        }
        String impressao = turnoId + "|" + meio + "|" + valor.toPlainString() + "|" + parcelas;

        Resultado criado = tx.execute(status -> {
            caixa.travarTurnoParaVenda(ator, turnoId); // turno do operador, aberto; serializa as cobranças do turno
            Existente existente = porChave(lojaId, chaveNorm);
            if (existente != null) {
                if (!existente.impressao().equals(impressao)) {
                    throw new NegocioException(HttpStatus.CONFLICT, "CHAVE_OPERACAO_REUTILIZADA",
                            "Esta chave de operação já foi usada com outro conteúdo.");
                }
                return new Resultado(obter(lojaId, existente.id()), true);
            }
            if (!configuracao.meioAtivo(lojaId, meio.name())) {
                throw new NegocioException(HttpStatus.CONFLICT, "MEIO_PAGAMENTO_INATIVO",
                        "O meio de pagamento " + meio + " não está habilitado nesta loja.");
            }
            String terminal = jdbc.sql("select terminal from turno_caixa where id = :t and loja_id = :l")
                    .param("t", turnoId).param("l", lojaId).query(String.class).single();
            Bloqueio aberta = emAbertoNoTerminal(lojaId, terminal);
            if (aberta != null) {
                throw new NegocioException(HttpStatus.CONFLICT, "TRANSACAO_CARTAO_PENDENTE",
                        "Há uma tentativa de cartão em aberto neste terminal (id " + aberta.id() + "). Consulte-a e "
                                + "concilie antes de cobrar de novo, para não cobrar o cliente duas vezes.");
            }
            UUID id = UUID.randomUUID();
            jdbc.sql("""
                    insert into cartao_transacao (id, loja_id, turno_id, terminal, operador_id, chave_operacao, impressao,
                                                  correlacao, provedor, meio, valor, parcelas, status)
                    values (:id, :l, :t, :term, :op, :chave, :imp, :corr, :prov, :meio, :valor, :parc, 'INICIADA')
                    """)
                    .param("id", id).param("l", lojaId).param("t", turnoId).param("term", terminal)
                    .param("op", ator.usuarioId()).param("chave", chaveNorm).param("imp", impressao)
                    .param("corr", correlacao(id)).param("prov", provedor.nome()).param("meio", meio.name())
                    .param("valor", valor).param("parc", parcelas).update();
            evento(lojaId, id, "INICIO", "INICIADA", valor, null, ator.usuarioId(), null, null, null);
            auditoria.registrar(lojaId, ator.usuarioId(), "CARTAO_COBRANCA_INICIADA", "CARTAO_TRANSACAO", id.toString(),
                    "turno=" + turnoId + " terminal=" + terminal + " meio=" + meio + " valor=" + valor.toPlainString()
                            + " parcelas=" + parcelas);
            return new Resultado(obter(lojaId, id), false);
        });
        Transacao t = criado.transacao();
        if (criado.repetido()) { // reenvio: esclarece a tentativa original, nunca cria outra
            return new Resultado(EM_ABERTO.contains(t.status()) ? consultarEAplicar(lojaId, t) : t, true);
        }

        Resposta resposta;
        try {
            resposta = provedor.iniciar(new Pedido(lojaId, t.terminal(), correlacao(t.id()), meio, valor, parcelas));
        } catch (ProvedorIndisponivelException e) {
            LOG.warn("Sem retorno do terminal para a transação de cartão {}: consultando a tentativa original", t.id());
            return new Resultado(consultarEAplicar(lojaId, t), false);
        } catch (RuntimeException e) {
            LOG.error("Falha inesperada no adaptador da maquininha para a transação {}", t.id(), e);
            return new Resultado(consultarEAplicar(lojaId, t), false);
        }
        return new Resultado(aplicar(lojaId, t.id(), resposta, "RETORNO", ator.usuarioId()), false);
    }

    /**
     * Consulta o provedor sobre uma tentativa em aberto e aplica o desfecho. Tentativa já encerrada é devolvida
     * como está. Não cobra nada.
     */
    public Transacao consultar(SessaoUsuario ator, UUID id) {
        Transacao t = obter(ator.lojaId(), id);
        if (!EM_ABERTO.contains(t.status())) {
            return t;
        }
        exigirConfigurada();
        return consultarEAplicar(ator.lojaId(), t);
    }

    private Transacao consultarEAplicar(UUID lojaId, Transacao t) {
        try {
            Resposta resposta = provedor.consultar(correlacao(t.id()));
            // O provedor não ter a tentativa só vale como "não cobrado" depois de a consulta ter respondido de fato.
            Resposta efetiva = resposta.situacao() == Situacao.NAO_ENCONTRADA
                    ? new Resposta(Situacao.CANCELADA, null, null, null, "O provedor não recebeu a cobrança: nada foi cobrado.")
                    : resposta;
            return aplicar(lojaId, t.id(), efetiva, "CONSULTA", null);
        } catch (ProvedorIndisponivelException e) {
            return aplicar(lojaId, t.id(), new Resposta(Situacao.INDETERMINADA, null, null, null,
                    "Sem retorno do terminal. Consulte de novo ou concilie antes de cobrar outra vez."), "CONSULTA", null);
        }
    }

    // ---------- cancelamento e estorno ----------

    /**
     * Cancela a tentativa em aberto (PDV_OPERAR) ou desfaz uma aprovação ainda sem venda (exige ESTORNO_APROVAR).
     * Aprovação já ligada a uma venda só sai por {@link #estornar}.
     */
    public Transacao cancelar(SessaoUsuario ator, UUID id, String motivoPedido) {
        String motivo = exigirMotivo(motivoPedido);
        Transacao previa = obter(ator.lojaId(), id);
        if ("APROVADA".equals(previa.status()) && previa.vendaId() == null
                && !ator.permissoes().contains(Permissao.ESTORNO_APROVAR)) {
            throw acesso.negar(ator, "ACESSO_NEGADO", "permissao exigida=" + Permissao.ESTORNO_APROVAR
                    + " (cancelar aprovação) transacao=" + id);
        }
        exigirConfigurada();
        boolean[] jaAprovada = {false};
        Transacao resultado = tx.execute(status -> {
            Transacao t = travar(ator.lojaId(), id);
            if (t.vendaId() != null) {
                throw new NegocioException(HttpStatus.CONFLICT, "TRANSACAO_VINCULADA_A_VENDA",
                        "A aprovação já pertence a uma venda: use o estorno, ligado à devolução ou ao cancelamento da venda.");
            }
            if (!EM_ABERTO.contains(t.status()) && !"APROVADA".equals(t.status())) {
                throw new NegocioException(HttpStatus.CONFLICT, "TRANSACAO_ENCERRADA",
                        "A transação está " + t.status() + " e não pode ser cancelada.");
            }
            if (EM_ABERTO.contains(t.status())) {
                // Antes de cancelar uma tentativa sem desfecho, o terminal é consultado: se o cliente já aprovou, a
                // cobrança é real e só quem tem ESTORNO_APROVAR a desfaz (o operador comum não cancela às cegas).
                Resposta atual = null;
                try {
                    atual = provedor.consultar(correlacao(id));
                } catch (ProvedorIndisponivelException e) {
                    LOG.warn("Consulta indisponível antes de cancelar a transação {}", id);
                }
                if (atual != null && atual.situacao() == Situacao.APROVADA) {
                    gravarDesfecho(ator.lojaId(), t, atual, "CONSULTA", ator.usuarioId()); // persiste: a aprovação é real
                    jaAprovada[0] = true;
                    return obter(ator.lojaId(), id);
                }
            }
            Resposta r;
            try {
                r = provedor.cancelar(correlacao(id), motivo);
            } catch (ProvedorIndisponivelException e) {
                throw indisponivel();
            }
            if (r.situacao() == Situacao.APROVADA) { // o cliente aprovou enquanto cancelávamos
                gravarDesfecho(ator.lojaId(), t, r, "CONSULTA", ator.usuarioId()); // persiste: a aprovação é real
                jaAprovada[0] = true;
                return obter(ator.lojaId(), id);
            }
            if (r.situacao() != Situacao.CANCELADA && r.situacao() != Situacao.NAO_ENCONTRADA) {
                throw new NegocioException(HttpStatus.CONFLICT, "CANCELAMENTO_RECUSADO",
                        "O terminal não confirmou o cancelamento" + (r.motivo() == null ? "." : ": " + r.motivo()));
            }
            // Cancelamento pedido é sempre aplicado (também sobre uma aprovação sem venda): a referência fica gravada.
            jdbc.sql("""
                    update cartao_transacao set status = 'CANCELADA', motivo = :m, atualizada_em = now()
                    where id = :id and loja_id = :l
                    """).param("m", motivo).param("id", id).param("l", ator.lojaId()).update();
            evento(ator.lojaId(), id, "CANCELAMENTO", "CANCELADA", t.valor(), null, ator.usuarioId(), null,
                    t.referenciaProvedor(), motivo);
            auditoria.registrar(ator.lojaId(), ator.usuarioId(), "CARTAO_COBRANCA_CANCELADA", "CARTAO_TRANSACAO",
                    id.toString(), "valor=" + t.valor().toPlainString() + " antes=" + t.status() + " motivo=" + motivo);
            return obter(ator.lojaId(), id);
        });
        if (jaAprovada[0]) {
            throw new NegocioException(HttpStatus.CONFLICT, "TRANSACAO_JA_APROVADA",
                    "A cobrança foi aprovada no terminal antes do cancelamento (transação " + resultado.id()
                            + "). Vincule-a à venda ou desfaça a aprovação com o cancelamento autorizado.");
        }
        return resultado;
    }

    /**
     * Estorna, total ou parcialmente, uma aprovação já usada numa venda (exige ESTORNO_APROVAR). Fica ligado à
     * transação original, ao operador e ao motivo; a chave torna o reenvio seguro (nunca estorna duas vezes). A
     * restituição da venda é registrada pela devolução ou pelo cancelamento (PDV-03) com a referência devolvida aqui.
     */
    public ResultadoEstorno estornar(SessaoUsuario ator, UUID id, String chave, BigDecimal valorPedido,
                                     String motivoPedido) {
        String chaveNorm = normalizarChave(chave);
        String motivo = exigirMotivo(motivoPedido);
        exigirConfigurada();
        return tx.execute(status -> {
            Transacao t = travar(ator.lojaId(), id);
            Evento anterior = jdbc.sql("""
                    select id, tipo, status, valor, chave_operacao, operador_id, referencia, detalhe, criado_em
                    from cartao_transacao_evento where transacao_id = :t and tipo = 'ESTORNO' and chave_operacao = :c
                    """).param("t", id).param("c", chaveNorm).query(Evento.class).optional().orElse(null);
            if (anterior != null) {
                if (valorPedido != null && normalizarValor(valorPedido).compareTo(anterior.valor()) != 0) {
                    throw new NegocioException(HttpStatus.CONFLICT, "CHAVE_OPERACAO_REUTILIZADA",
                            "Esta chave de estorno já foi usada com outro valor.");
                }
                return new ResultadoEstorno(t, anterior.referencia(), true);
            }
            if (t.vendaId() == null || !Set.of("APROVADA").contains(t.status())) {
                throw new NegocioException(HttpStatus.CONFLICT, "TRANSACAO_NAO_ESTORNAVEL",
                        "Só se estorna uma aprovação já vinculada a uma venda e ainda não estornada por completo (situação: "
                                + t.status() + "). Antes da venda, use o cancelamento.");
            }
            BigDecimal restante = t.valor().subtract(t.valorEstornado());
            BigDecimal valor = valorPedido == null ? restante : normalizarValor(valorPedido);
            if (valor.compareTo(restante) > 0) {
                throw new NegocioException(HttpStatus.CONFLICT, "ESTORNO_MAIOR_QUE_O_COBRADO",
                        "Restam " + restante.toPlainString() + " a estornar nesta transação.");
            }
            Resposta r;
            try {
                r = provedor.estornar(correlacao(id), correlacao(id) + "-E-" + chaveNorm, valor, motivo);
            } catch (ProvedorIndisponivelException e) {
                throw indisponivel();
            }
            if (r.situacao() != Situacao.ESTORNADA || r.referencia() == null) {
                throw new NegocioException(HttpStatus.CONFLICT, "ESTORNO_RECUSADO",
                        "O terminal não confirmou o estorno" + (r.motivo() == null ? "." : ": " + r.motivo()));
            }
            BigDecimal novoEstornado = t.valorEstornado().add(valor);
            boolean total = novoEstornado.compareTo(t.valor()) == 0;
            jdbc.sql("""
                    update cartao_transacao set valor_estornado = :e, status = :s, atualizada_em = now()
                    where id = :id and loja_id = :l
                    """).param("e", novoEstornado).param("s", total ? "ESTORNADA" : "APROVADA")
                    .param("id", id).param("l", ator.lojaId()).update();
            evento(ator.lojaId(), id, "ESTORNO", total ? "ESTORNADA" : "APROVADA", valor, chaveNorm, ator.usuarioId(),
                    null, r.referencia(), motivo);
            auditoria.registrar(ator.lojaId(), ator.usuarioId(), "CARTAO_ESTORNADO", "CARTAO_TRANSACAO", id.toString(),
                    "venda=" + t.vendaId() + " valor=" + valor.toPlainString() + " referenciaEstorno=" + r.referencia()
                            + " motivo=" + motivo);
            return new ResultadoEstorno(obter(ator.lojaId(), id), r.referencia(), false);
        });
    }

    /** {@code referenciaEstorno} é a que a devolução ou o cancelamento da venda (PDV-03) informa na restituição. */
    public record ResultadoEstorno(Transacao transacao, String referenciaEstorno, boolean repetido) {
    }

    // ---------- registro manual autorizado (queda de internet ou falha do terminal, #30) ----------

    public enum ResolucaoManual { COBRADA, NAO_COBRADA }

    /**
     * Encerra uma tentativa em aberto que o provedor não esclareceu (exige CAIXA_AUTORIZAR): {@code COBRADA} com a
     * referência do comprovante do terminal (a venda a vincula depois), ou {@code NAO_COBRADA}. Se o provedor já
     * souber o desfecho, ele prevalece e nada manual é gravado. Libera o terminal para outra cobrança.
     */
    public Transacao resolverManualmente(SessaoUsuario ator, UUID id, ResolucaoManual acao, String referencia,
                                         String motivoPedido) {
        String motivo = exigirMotivo(motivoPedido);
        String ref = referencia == null ? null : referencia.trim();
        if (acao == ResolucaoManual.COBRADA && (ref == null || ref.isEmpty() || ref.length() > 80)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "REFERENCIA_OBRIGATORIA",
                    "Informe a referência (NSU ou autorização) do comprovante do terminal, com até 80 caracteres.");
        }
        Transacao previa = obter(ator.lojaId(), id);
        if (!EM_ABERTO.contains(previa.status())) {
            throw new NegocioException(HttpStatus.CONFLICT, "TRANSACAO_ENCERRADA",
                    "Só tentativas em aberto (INICIADA ou PENDENTE) são resolvidas manualmente; esta está " + previa.status() + ".");
        }
        Transacao esclarecida = provedor.configurado() ? consultarEAplicar(ator.lojaId(), previa) : previa;
        if (!EM_ABERTO.contains(esclarecida.status())) {
            return esclarecida; // o provedor esclareceu: prevalece sobre o registro manual
        }
        return tx.execute(status -> {
            Transacao t = travar(ator.lojaId(), id);
            if (!EM_ABERTO.contains(t.status())) {
                return t;
            }
            Resposta r = acao == ResolucaoManual.COBRADA
                    ? new Resposta(Situacao.APROVADA, ref, null, null, motivo)
                    : new Resposta(Situacao.CANCELADA, null, null, null, motivo);
            try {
                jdbc.sql("""
                        update cartao_transacao set status = :s, referencia_provedor = :ref, motivo = :m,
                               resolucao_manual = true, atualizada_em = now()
                        where id = :id and loja_id = :l
                        """).param("s", r.situacao().name()).param("ref", r.referencia()).param("m", r.motivo())
                        .param("id", id).param("l", ator.lojaId()).update();
            } catch (DuplicateKeyException e) {
                throw new NegocioException(HttpStatus.CONFLICT, "REFERENCIA_PAGAMENTO_JA_REGISTRADA",
                        "Esta referência já pertence a outra transação desta loja.");
            }
            evento(ator.lojaId(), id, "RESOLUCAO_MANUAL", r.situacao().name(), t.valor(), null, ator.usuarioId(), null,
                    r.referencia(), motivo);
            auditoria.registrar(ator.lojaId(), ator.usuarioId(), "CARTAO_RESOLUCAO_MANUAL", "CARTAO_TRANSACAO",
                    id.toString(), "acao=" + acao + " valor=" + t.valor().toPlainString() + " referencia="
                            + (r.referencia() == null ? "-" : r.referencia()) + " motivo=" + motivo);
            return obter(ator.lojaId(), id);
        });
    }

    // ---------- vínculo com a venda (chamado por VendaService, na mesma transação) ----------

    /**
     * Confere os pagamentos de cartão de uma venda que está sendo gravada. Referência de uma transação da maquininha:
     * precisa estar APROVADA, do mesmo turno, sem venda e com o valor <b>exato</b>; então fica ligada à venda (uma
     * aprovação, um pagamento, uma venda). Referência desconhecida é registro manual: com a maquininha integrada,
     * exige CAIXA_AUTORIZAR e que o terminal não tenha tentativa integrada em aberto; vendas de contingência
     * (sem rede, PDV-04) seguem a política própria e só passam pela conferência de quem já existe.
     */
    public void vincularAVenda(SessaoUsuario ator, UUID turnoId, UUID vendaId, boolean contingencia,
                               List<PagamentoCartao> pagamentos) {
        UUID lojaId = ator.lojaId();
        for (PagamentoCartao pg : pagamentos) {
            Transacao t = jdbc.sql(SELECT + " where loja_id = :l and meio = :m and lower(referencia_provedor) = lower(:r) for update")
                    .param("l", lojaId).param("m", pg.meio().name()).param("r", pg.referencia())
                    .query(Transacao.class).optional().orElse(null);
            if (t == null) {
                if (provedor.configurado() && !contingencia) {
                    exigirRegistroManualAutorizado(ator, turnoId, pg);
                }
                continue;
            }
            if (!t.turnoId().equals(turnoId)) {
                throw new NegocioException(HttpStatus.CONFLICT, "TRANSACAO_CARTAO_DE_OUTRO_TURNO",
                        "A transação " + pg.referencia() + " foi cobrada em outro turno.");
            }
            if (!"APROVADA".equals(t.status())) {
                throw new NegocioException(HttpStatus.CONFLICT, "TRANSACAO_CARTAO_NAO_APROVADA",
                        "A transação " + pg.referencia() + " está " + t.status() + " e não pode pagar a venda.");
            }
            if (t.vendaId() != null) {
                throw new NegocioException(HttpStatus.CONFLICT, "REFERENCIA_PAGAMENTO_JA_REGISTRADA",
                        "A transação " + pg.referencia() + " já pertence a outra venda desta loja.");
            }
            if (t.valor().compareTo(pg.valor()) != 0) {
                throw new NegocioException(HttpStatus.CONFLICT, "VALOR_DIVERGE_DA_TRANSACAO_CARTAO",
                        "A transação " + pg.referencia() + " cobrou " + t.valor().toPlainString()
                                + " e o pagamento informa " + pg.valor().toPlainString() + ".");
            }
            jdbc.sql("update cartao_transacao set venda_id = :v, atualizada_em = now() where id = :id and loja_id = :l")
                    .param("v", vendaId).param("id", t.id()).param("l", lojaId).update();
            evento(lojaId, t.id(), "VINCULO_VENDA", t.status(), t.valor(), null, ator.usuarioId(), null,
                    t.referenciaProvedor(), "venda=" + vendaId);
            auditoria.registrar(lojaId, ator.usuarioId(), "CARTAO_VINCULADO_VENDA", "CARTAO_TRANSACAO",
                    t.id().toString(), "venda=" + vendaId + " valor=" + t.valor().toPlainString());
        }
    }

    public record PagamentoCartao(Meio meio, BigDecimal valor, String referencia) {
    }

    private void exigirRegistroManualAutorizado(SessaoUsuario ator, UUID turnoId, PagamentoCartao pg) {
        if (!ator.permissoes().contains(Permissao.CAIXA_AUTORIZAR)) {
            throw new NegocioException(HttpStatus.FORBIDDEN, "REGISTRO_MANUAL_NAO_AUTORIZADO",
                    "A referência " + pg.referencia() + " não veio da maquininha integrada. O registro manual de cartão "
                            + "exige a autorização de quem tem permissão de autorizar no caixa.");
        }
        String terminal = jdbc.sql("select terminal from turno_caixa where id = :t and loja_id = :l")
                .param("t", turnoId).param("l", ator.lojaId()).query(String.class).single();
        Bloqueio aberta = emAbertoNoTerminal(ator.lojaId(), terminal);
        if (aberta != null) {
            throw new NegocioException(HttpStatus.CONFLICT, "TRANSACAO_CARTAO_PENDENTE_CONCILIAR",
                    "Há uma tentativa integrada em aberto neste terminal (id " + aberta.id() + "). Concilie-a antes de "
                            + "registrar o cartão manualmente, para não cobrar nem registrar duas vezes.");
        }
        auditoria.registrar(ator.lojaId(), ator.usuarioId(), "CARTAO_REGISTRO_MANUAL", "TURNO", turnoId.toString(),
                "meio=" + pg.meio() + " valor=" + pg.valor().toPlainString() + " referencia=" + pg.referencia());
    }

    // ---------- consulta ----------

    public TransacaoDetalhada detalhar(UUID lojaId, UUID id) {
        Transacao t = obter(lojaId, id);
        List<Evento> eventos = jdbc.sql("""
                select id, tipo, status, valor, chave_operacao, operador_id, referencia, detalhe, criado_em
                from cartao_transacao_evento where transacao_id = :t and loja_id = :l order by criado_em, id
                """).param("t", id).param("l", lojaId).query(Evento.class).list();
        return new TransacaoDetalhada(t, eventos);
    }

    /** {@code apenasEmAberto}: INICIADA e PENDENTE, as pendências que a conciliação (FIN-02, #29) precisa tratar. */
    public List<Transacao> listar(UUID lojaId, UUID turnoId, String situacao, boolean apenasEmAberto, int limite) {
        return jdbc.sql(SELECT + """
                where loja_id = :l
                  and (cast(:turno as uuid) is null or turno_id = cast(:turno as uuid))
                  and (cast(:situacao as varchar) is null or status = cast(:situacao as varchar))
                  and (not :aberto or status in ('INICIADA', 'PENDENTE'))
                order by criada_em desc, id limit :limite
                """)
                .param("l", lojaId).param("turno", turnoId).param("situacao", situacao).param("aberto", apenasEmAberto)
                .param("limite", Math.max(1, Math.min(limite, 200))).query(Transacao.class).list();
    }

    public Transacao obter(UUID lojaId, UUID id) {
        return jdbc.sql(SELECT + " where id = :id and loja_id = :l").param("id", id).param("l", lojaId)
                .query(Transacao.class).optional().orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND,
                        "TRANSACAO_CARTAO_NAO_ENCONTRADA", "Transação de cartão não encontrada nesta loja."));
    }

    /** Tentativas em aberto da loja, para o resumo da conciliação. */
    public List<Transacao> emAberto(UUID lojaId) {
        return listar(lojaId, null, null, true, 200);
    }

    // ---------- internos ----------

    private Transacao travar(UUID lojaId, UUID id) {
        return jdbc.sql(SELECT + " where id = :id and loja_id = :l for update").param("id", id).param("l", lojaId)
                .query(Transacao.class).optional().orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND,
                        "TRANSACAO_CARTAO_NAO_ENCONTRADA", "Transação de cartão não encontrada nesta loja."));
    }

    private Existente porChave(UUID lojaId, String chave) {
        return jdbc.sql("select id, impressao from cartao_transacao where loja_id = :l and chave_operacao = :c")
                .param("l", lojaId).param("c", chave).query(Existente.class).optional().orElse(null);
    }

    private Bloqueio emAbertoNoTerminal(UUID lojaId, String terminal) {
        return jdbc.sql("""
                select id, status from cartao_transacao
                where loja_id = :l and terminal = :t and status in ('INICIADA', 'PENDENTE')
                order by criada_em limit 1
                """).param("l", lojaId).param("t", terminal).query(Bloqueio.class).optional().orElse(null);
    }

    /** Aplica o retorno do provedor sob trava de linha; repetir o mesmo retorno não muda nada nem duplica eventos. */
    private Transacao aplicar(UUID lojaId, UUID id, Resposta r, String tipo, UUID operadorId) {
        return tx.execute(status -> {
            Transacao t = travar(lojaId, id);
            gravarDesfecho(lojaId, t, r, tipo, operadorId);
            return obter(lojaId, id);
        });
    }

    private void gravarDesfecho(UUID lojaId, Transacao t, Resposta r, String tipo, UUID operadorId) {
        String novo = desfecho(r);
        if (!EM_ABERTO.contains(t.status())) {
            // Já encerrada: o mesmo retorno é ignorado. Aprovação que o provedor confirma depois de recusa ou
            // cancelamento local é cobrança real: volta a PENDENTE para a conciliação, nunca é escondida.
            boolean divergente = r.situacao() == Situacao.APROVADA && Set.of("RECUSADA", "CANCELADA").contains(t.status())
                    && t.vendaId() == null;
            if (!divergente) {
                return;
            }
            novo = "PENDENTE";
            r = new Resposta(Situacao.INDETERMINADA, r.referencia(), r.bandeira(), r.ultimosDigitos(),
                    "Divergência: o provedor informa aprovação de uma tentativa já encerrada como " + t.status() + ".");
        }
        if (novo.equals(t.status()) && r.referencia() == null && java.util.Objects.equals(r.motivo(), t.motivo())) {
            evento(lojaId, t.id(), tipo, novo, t.valor(), null, operadorId, null, null, "sem novidade");
            return;
        }
        String motivoFinal = r.motivo();
        if ("APROVADA".equals(novo) && referenciaDeOutra(lojaId, t, r.referencia())) {
            // identificador do provedor repetido: não aprova duas transações com ele; segue para a conciliação
            novo = "PENDENTE";
            motivoFinal = "O identificador devolvido pelo provedor já pertence a outra transação.";
        }
        jdbc.sql("""
                update cartao_transacao set status = :s, referencia_provedor = coalesce(:ref, referencia_provedor),
                       bandeira = coalesce(:b, bandeira), ultimos_digitos = coalesce(:u, ultimos_digitos),
                       motivo = :m, atualizada_em = now()
                where id = :id and loja_id = :l
                """).param("s", novo).param("ref", "PENDENTE".equals(novo) ? null : r.referencia())
                .param("b", r.bandeira()).param("u", r.ultimosDigitos()).param("m", motivoFinal)
                .param("id", t.id()).param("l", lojaId).update();
        evento(lojaId, t.id(), tipo, novo, t.valor(), null, operadorId, null, r.referencia(), r.motivo());
        if (!novo.equals(t.status())) {
            auditoria.registrar(lojaId, operadorId, "CARTAO_COBRANCA_" + novo, "CARTAO_TRANSACAO", t.id().toString(),
                    "valor=" + t.valor().toPlainString() + " referencia=" + (r.referencia() == null ? "-" : r.referencia()));
        }
    }

    private boolean referenciaDeOutra(UUID lojaId, Transacao t, String referencia) {
        return referencia != null && jdbc.sql("""
                select count(*) from cartao_transacao
                where loja_id = :l and meio = :m and lower(referencia_provedor) = lower(:r) and id <> :id
                """).param("l", lojaId).param("m", t.meio().name()).param("r", referencia).param("id", t.id())
                .query(Long.class).single() > 0;
    }

    /** APROVADA sem identificador do provedor não vira aprovação: fica PENDENTE para esclarecimento. */
    private static String desfecho(Resposta r) {
        return switch (r.situacao()) {
            case APROVADA -> r.referencia() == null ? "PENDENTE" : "APROVADA";
            case RECUSADA -> "RECUSADA";
            case CANCELADA -> "CANCELADA";
            default -> "PENDENTE";
        };
    }

    private void evento(UUID lojaId, UUID transacaoId, String tipo, String status, BigDecimal valor, String chave,
                        UUID operadorId, UUID devolucaoId, String referencia, String detalhe) {
        jdbc.sql("""
                insert into cartao_transacao_evento (id, loja_id, transacao_id, tipo, status, valor, chave_operacao,
                                                     operador_id, devolucao_id, referencia, detalhe)
                values (:id, :l, :t, :tipo, :s, :v, :c, :op, :dev, :ref, :det)
                """)
                .param("id", UUID.randomUUID()).param("l", lojaId).param("t", transacaoId).param("tipo", tipo)
                .param("s", status).param("v", valor).param("c", chave).param("op", operadorId).param("dev", devolucaoId)
                .param("ref", referencia)
                .param("det", detalhe == null ? null : detalhe.substring(0, Math.min(detalhe.length(), 300))).update();
    }

    private void exigirConfigurada() {
        if (!provedor.configurado()) {
            throw new NegocioException(HttpStatus.CONFLICT, "MAQUININHA_NAO_CONFIGURADA",
                    "A maquininha ainda não foi homologada para esta loja (#92). Use o registro manual autorizado do cartão.");
        }
    }

    private static NegocioException indisponivel() {
        return new NegocioException(HttpStatus.SERVICE_UNAVAILABLE, "MAQUININHA_INDISPONIVEL",
                "O terminal não respondeu. Nada foi alterado: tente de novo com a mesma chave ou consulte a transação.");
    }

    private static String correlacao(UUID id) {
        return "MQ-" + id;
    }

    private static String normalizarChave(String chave) {
        String c = chave == null ? "" : chave.trim();
        if (c.isEmpty() || c.length() > 80) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CHAVE_OPERACAO_INVALIDA",
                    "Informe a chave de operação, com até 80 caracteres.");
        }
        return c;
    }

    private static BigDecimal normalizarValor(BigDecimal v) {
        if (v == null || v.signum() <= 0 || v.stripTrailingZeros().scale() > 2 || v.compareTo(VALOR_MAXIMO) > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "VALOR_INVALIDO",
                    "Informe um valor positivo, com até 2 casas decimais, até " + VALOR_MAXIMO.toPlainString() + ".");
        }
        return v.setScale(2, java.math.RoundingMode.UNNECESSARY);
    }

    private static String exigirMotivo(String motivo) {
        String m = motivo == null ? "" : motivo.trim();
        if (m.length() < 5 || m.length() > 200) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "MOTIVO_OBRIGATORIO",
                    "Informe o motivo, de 5 a 200 caracteres.");
        }
        return m;
    }
}
