package br.com.mercadinho.api.fiscal;

import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.comum.NegocioException;
import br.com.mercadinho.api.fiscal.EmissorFiscal.EmissorIndisponivelException;
import br.com.mercadinho.api.fiscal.EmissorFiscal.Pedido;
import br.com.mercadinho.api.fiscal.EmissorFiscal.Resposta;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ciclo do documento fiscal da venda (FISC-01), independente do emissor (porta {@link EmissorFiscal}).
 *
 * <p><b>Um documento por venda:</b> a venda tem no máximo um documento ({@code unique (loja, venda)}) e uma
 * {@code correlacao} fixa, enviada ao emissor. Reprocessar a mesma venda nunca cria outro documento.
 *
 * <p><b>Retorno incerto:</b> a chamada ao emissor acontece fora de transação, entre dois commits. Antes de enviar, o
 * documento vira ENVIANDO (ou CANCELANDO); se o retorno se perde, ele vira INCERTO (ou CANCELAMENTO_INCERTO), e um
 * envio interrompido por queda do processo fica ENVIANDO e é tratado do mesmo jeito. Nesses estados a API
 * <b>consulta o emissor pela correlação antes de qualquer novo envio</b>: só reenvia se o emissor disser que não
 * recebeu o documento; se a consulta também falhar, recusa com RETORNO_INCERTO e mantém o estado.
 *
 * <p><b>Cancelamento:</b> só vale para venda cancelada no PDV (PDV-03) e para documento autorizado. Devolução parcial
 * não cancela o documento: o tratamento fiscal dela depende do responsável fiscal (pendente na homologação).
 */
@Service
public class FiscalService {

    public record Evento(UUID id, String tipo, String resultado, String detalhe, OffsetDateTime criadoEm) {
    }

    public record Documento(UUID id, UUID vendaId, String correlacao, String situacao, String numeroFiscal,
                            String chaveAcesso, String protocolo, String motivo, int tentativas,
                            OffsetDateTime atualizadoEm, List<Evento> eventos) {
    }

    private record Linha(UUID id, UUID vendaId, String correlacao, String situacao, String numeroFiscal,
                         String chaveAcesso, String protocolo, String motivo, int tentativas,
                         OffsetDateTime ultimoEnvioEm, OffsetDateTime atualizadoEm) {
    }

    private record VendaTrava(UUID id, long numero, BigDecimal total) {
    }

    private enum Acao { NADA, CONSULTAR, ENVIAR }

    private record Plano(Acao acao, Linha doc, long numeroVenda, BigDecimal total) {
    }

    private static final String SELECT_DOC = """
            select id, venda_id, correlacao, situacao, numero_fiscal, chave_acesso, protocolo, motivo, tentativas,
                   ultimo_envio_em, atualizado_em
            from fiscal_documento where loja_id = :l and venda_id = :v
            """;

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;
    private final EmissorFiscal emissor;
    private final TransactionTemplate tx;
    private final long envioTimeoutSegundos;

    public FiscalService(JdbcClient jdbc, AuditoriaService auditoria, EmissorFiscal emissor, TransactionTemplate tx,
                         @Value("${mercadinho.fiscal.envio-timeout-segundos:60}") long envioTimeoutSegundos) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
        this.emissor = emissor;
        this.tx = tx;
        this.envioTimeoutSegundos = envioTimeoutSegundos;
    }

    // ---------- emissão ----------

    public Documento emitir(SessaoUsuario ator, UUID vendaId) {
        exigirConfigurado();
        Plano plano = na(() -> planejarEmissao(ator, vendaId));
        if (plano.acao() == Acao.NADA) {
            return documento(ator.lojaId(), vendaId);
        }
        if (plano.acao() == Acao.CONSULTAR) {
            // retorno incerto: esclarece o estado no emissor antes de qualquer novo envio
            String situacao = consultarEReconciliar(ator, plano.doc());
            if (!situacao.equals("PENDENTE")) {
                if (situacao.equals("INCERTO")) {
                    throw new NegocioException(HttpStatus.CONFLICT, "RETORNO_INCERTO",
                            "O emissor não confirmou o estado do documento. Consulte de novo antes de reenviar.");
                }
                return documento(ator.lojaId(), vendaId);
            }
        }
        enviar(ator, plano);
        return documento(ator.lojaId(), vendaId);
    }

    private Plano planejarEmissao(SessaoUsuario ator, UUID vendaId) {
        VendaTrava venda = travarVenda(ator.lojaId(), vendaId);
        boolean cancelada = vendaCancelada(ator.lojaId(), vendaId);
        jdbc.sql("""
                insert into fiscal_documento (id, loja_id, venda_id, correlacao, situacao)
                values (:id, :l, :v, :c, 'PENDENTE') on conflict (loja_id, venda_id) do nothing
                """).param("id", UUID.randomUUID()).param("l", ator.lojaId()).param("v", vendaId)
                .param("c", "MERC-" + UUID.randomUUID().toString().replace("-", "")).update();
        Linha doc = travarDocumento(ator.lojaId(), vendaId);
        Acao acao = switch (doc.situacao()) {
            case "AUTORIZADO", "CANCELADO", "CANCELANDO", "CANCELAMENTO_INCERTO" -> Acao.NADA;
            case "INCERTO" -> Acao.CONSULTAR;
            case "ENVIANDO" -> {
                if (recente(doc)) {
                    throw new NegocioException(HttpStatus.CONFLICT, "EMISSAO_EM_ANDAMENTO",
                            "Há um envio em andamento para esta venda. Aguarde e consulte o documento.");
                }
                yield Acao.CONSULTAR;
            }
            default -> Acao.ENVIAR; // PENDENTE e REJEITADO (reenvio depois de corrigir a causa)
        };
        if (cancelada && acao != Acao.NADA) {
            // desfaz também a criação do documento pendente desta chamada
            throw new NegocioException(HttpStatus.CONFLICT, "VENDA_CANCELADA", "Venda cancelada não gera documento fiscal.");
        }
        return new Plano(acao, doc, venda.numero(), venda.total());
    }

    private void enviar(SessaoUsuario ator, Plano plano) {
        UUID lojaId = ator.lojaId();
        UUID docId = plano.doc().id();
        boolean marcado = na(() -> {
            Linha doc = travarDocumento(lojaId, plano.doc().vendaId());
            if (!doc.situacao().equals("PENDENTE") && !doc.situacao().equals("REJEITADO")) {
                return false; // outra requisição já tratou este documento
            }
            jdbc.sql("""
                    update fiscal_documento set situacao = 'ENVIANDO', tentativas = tentativas + 1,
                           ultimo_envio_em = now(), atualizado_em = now() where id = :id and loja_id = :l
                    """).param("id", docId).param("l", lojaId).update();
            evento(lojaId, docId, ator.usuarioId(), "ENVIO", "ENVIANDO", "Tentativa " + (doc.tentativas() + 1));
            return true;
        });
        if (!marcado) {
            return;
        }
        Resposta resposta;
        try {
            resposta = emissor.emitir(new Pedido(lojaId, plano.doc().vendaId(), plano.numeroVenda(), plano.total(),
                    plano.doc().correlacao()));
        } catch (EmissorIndisponivelException e) {
            na(() -> {
                concluir(ator, docId, "ENVIANDO", "INCERTO", null, "ENVIO", "INCERTO", "Retorno do emissor perdido");
                return null;
            });
            return;
        }
        na(() -> {
            switch (resposta.situacao()) {
                case AUTORIZADO -> concluir(ator, docId, "ENVIANDO", "AUTORIZADO", resposta, "ENVIO", "AUTORIZADO", null);
                case REJEITADO -> concluir(ator, docId, "ENVIANDO", "REJEITADO", resposta, "ENVIO", "REJEITADO", resposta.motivo());
                default -> concluir(ator, docId, "ENVIANDO", "INCERTO", null, "ENVIO", "INCERTO",
                        "Resposta inesperada do emissor: " + resposta.situacao());
            }
            return null;
        });
    }

    // ---------- consulta e reconciliação ----------

    /** Consulta o emissor pela correlação e reconcilia um documento com retorno incerto. */
    public Documento consultar(SessaoUsuario ator, UUID vendaId) {
        exigirConfigurado();
        Linha doc = existente(ator.lojaId(), vendaId);
        consultarEReconciliar(ator, doc);
        return documento(ator.lojaId(), vendaId);
    }

    /** Devolve a situação local resultante. */
    private String consultarEReconciliar(SessaoUsuario ator, Linha doc) {
        Resposta r;
        try {
            r = emissor.consultar(doc.correlacao());
        } catch (EmissorIndisponivelException e) {
            r = Resposta.de(EmissorFiscal.Situacao.INDETERMINADO);
        }
        Resposta resposta = r;
        return na(() -> {
            Linha atual = travarDocumento(ator.lojaId(), doc.vendaId());
            String nova = reconciliar(atual.situacao(), resposta);
            if (!nova.equals(atual.situacao())) {
                jdbc.sql("""
                        update fiscal_documento set situacao = :s, numero_fiscal = coalesce(:n, numero_fiscal),
                               chave_acesso = coalesce(:c, chave_acesso), protocolo = coalesce(:p, protocolo),
                               motivo = :m, atualizado_em = now() where id = :id and loja_id = :l
                        """).param("s", nova).param("n", resposta.numeroFiscal()).param("c", resposta.chaveAcesso())
                        .param("p", resposta.protocolo()).param("m", corta(resposta.motivo(), 300))
                        .param("id", atual.id()).param("l", ator.lojaId()).update();
                auditoria.registrar(ator.lojaId(), ator.usuarioId(), "FISCAL_RECONCILIADO", "VENDA",
                        atual.vendaId().toString(), atual.situacao() + " -> " + nova);
            }
            evento(ator.lojaId(), atual.id(), ator.usuarioId(), "CONSULTA", resposta.situacao().name(),
                    "Local " + atual.situacao() + (nova.equals(atual.situacao()) ? "" : " -> " + nova));
            return nova;
        });
    }

    /** Estado local resultante da resposta do emissor; documentos em estado estável só registram a consulta. */
    static String reconciliar(String local, Resposta r) {
        return switch (local) {
            case "ENVIANDO", "INCERTO" -> switch (r.situacao()) {
                case AUTORIZADO -> "AUTORIZADO";
                case REJEITADO -> "REJEITADO";
                case CANCELADO -> "CANCELADO";
                case NAO_ENCONTRADO -> "PENDENTE"; // o emissor não recebeu: pode reenviar com a mesma correlação
                case INDETERMINADO -> "INCERTO";
            };
            case "CANCELANDO", "CANCELAMENTO_INCERTO" -> switch (r.situacao()) {
                case CANCELADO -> "CANCELADO";
                case AUTORIZADO -> "AUTORIZADO"; // o cancelamento não chegou: pode pedir de novo
                default -> "CANCELAMENTO_INCERTO";
            };
            default -> local;
        };
    }

    // ---------- cancelamento ----------

    public Documento cancelar(SessaoUsuario ator, UUID vendaId, String motivo) {
        exigirConfigurado();
        String motivoNorm = motivo == null ? "" : motivo.trim();
        if (motivoNorm.length() < 3 || motivoNorm.length() > 200) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "MOTIVO_INVALIDO", "Informe o motivo (de 3 a 200 caracteres).");
        }
        Plano plano = na(() -> planejarCancelamento(ator, vendaId));
        if (plano.acao() == Acao.NADA) {
            return documento(ator.lojaId(), vendaId);
        }
        if (plano.acao() == Acao.CONSULTAR) {
            String situacao = consultarEReconciliar(ator, plano.doc());
            if (situacao.equals("CANCELAMENTO_INCERTO")) {
                throw new NegocioException(HttpStatus.CONFLICT, "RETORNO_INCERTO",
                        "O emissor não confirmou o cancelamento. Consulte de novo antes de repetir.");
            }
            if (!situacao.equals("AUTORIZADO")) {
                return documento(ator.lojaId(), vendaId);
            }
        }
        enviarCancelamento(ator, plano, motivoNorm);
        return documento(ator.lojaId(), vendaId);
    }

    private Plano planejarCancelamento(SessaoUsuario ator, UUID vendaId) {
        VendaTrava venda = travarVenda(ator.lojaId(), vendaId);
        Linha doc = travarDocumento(ator.lojaId(), vendaId);
        if (!vendaCancelada(ator.lojaId(), vendaId)) {
            throw new NegocioException(HttpStatus.CONFLICT, "CANCELAMENTO_EXIGE_VENDA_CANCELADA",
                    "Cancele a venda no PDV antes de cancelar o documento fiscal.");
        }
        Acao acao = switch (doc.situacao()) {
            case "CANCELADO" -> Acao.NADA;
            case "AUTORIZADO" -> Acao.ENVIAR;
            case "CANCELAMENTO_INCERTO" -> Acao.CONSULTAR;
            case "CANCELANDO" -> {
                if (recente(doc)) {
                    throw new NegocioException(HttpStatus.CONFLICT, "CANCELAMENTO_EM_ANDAMENTO",
                            "Há um cancelamento em andamento para esta venda. Aguarde e consulte o documento.");
                }
                yield Acao.CONSULTAR;
            }
            case "INCERTO", "ENVIANDO" -> throw new NegocioException(HttpStatus.CONFLICT, "EMISSAO_INCERTA",
                    "O retorno da emissão é incerto. Consulte o documento antes de cancelar.");
            default -> throw new NegocioException(HttpStatus.CONFLICT, "DOCUMENTO_NAO_AUTORIZADO",
                    "Não há documento autorizado para cancelar nesta venda.");
        };
        return new Plano(acao, doc, venda.numero(), venda.total());
    }

    private void enviarCancelamento(SessaoUsuario ator, Plano plano, String motivo) {
        UUID lojaId = ator.lojaId();
        UUID docId = plano.doc().id();
        boolean marcado = na(() -> {
            Linha doc = travarDocumento(lojaId, plano.doc().vendaId());
            if (!doc.situacao().equals("AUTORIZADO")) {
                return false;
            }
            jdbc.sql("""
                    update fiscal_documento set situacao = 'CANCELANDO', ultimo_envio_em = now(), atualizado_em = now()
                    where id = :id and loja_id = :l
                    """).param("id", docId).param("l", lojaId).update();
            evento(lojaId, docId, ator.usuarioId(), "CANCELAMENTO", "CANCELANDO", corta(motivo, 300));
            return true;
        });
        if (!marcado) {
            return;
        }
        Resposta resposta;
        try {
            resposta = emissor.cancelar(plano.doc().correlacao(), motivo);
        } catch (EmissorIndisponivelException e) {
            na(() -> {
                concluir(ator, docId, "CANCELANDO", "CANCELAMENTO_INCERTO", null, "CANCELAMENTO", "INCERTO",
                        "Retorno do emissor perdido");
                return null;
            });
            return;
        }
        na(() -> {
            if (resposta.situacao() == EmissorFiscal.Situacao.CANCELADO) {
                concluir(ator, docId, "CANCELANDO", "CANCELADO", resposta, "CANCELAMENTO", "CANCELADO", null);
            } else if (resposta.situacao() == EmissorFiscal.Situacao.REJEITADO) {
                // o documento segue autorizado: o responsável fiscal decide o tratamento
                concluir(ator, docId, "CANCELANDO", "AUTORIZADO", null, "CANCELAMENTO", "REJEITADO", resposta.motivo());
            } else {
                concluir(ator, docId, "CANCELANDO", "CANCELAMENTO_INCERTO", null, "CANCELAMENTO", "INCERTO",
                        "Resposta inesperada do emissor: " + resposta.situacao());
            }
            return null;
        });
    }

    // ---------- consulta local ----------

    public Documento documento(UUID lojaId, UUID vendaId) {
        Linha l = existente(lojaId, vendaId);
        List<Evento> eventos = jdbc.sql("""
                select id, tipo, resultado, detalhe, criado_em from fiscal_evento
                where documento_id = :d and loja_id = :l order by criado_em, id
                """).param("d", l.id()).param("l", lojaId).query(Evento.class).list();
        return new Documento(l.id(), l.vendaId(), l.correlacao(), l.situacao(), l.numeroFiscal(), l.chaveAcesso(),
                l.protocolo(), l.motivo(), l.tentativas(), l.atualizadoEm(), eventos);
    }

    // ---------- apoio ----------

    /** Fecha a operação em andamento (só se o documento ainda estiver no estado esperado) e audita. */
    private void concluir(SessaoUsuario ator, UUID docId, String de, String para, Resposta r, String tipoEvento,
                          String resultado, String detalhe) {
        int n = jdbc.sql("""
                update fiscal_documento set situacao = :para, numero_fiscal = coalesce(:n, numero_fiscal),
                       chave_acesso = coalesce(:c, chave_acesso), protocolo = coalesce(:p, protocolo),
                       motivo = :m, atualizado_em = now()
                where id = :id and loja_id = :l and situacao = :de
                """).param("para", para).param("de", de).param("n", r == null ? null : r.numeroFiscal())
                .param("c", r == null ? null : r.chaveAcesso()).param("p", r == null ? null : r.protocolo())
                .param("m", corta(detalhe, 300)).param("id", docId).param("l", ator.lojaId()).update();
        if (n == 0) {
            return; // a consulta já reconciliou este documento; não sobrescreve
        }
        evento(ator.lojaId(), docId, ator.usuarioId(), tipoEvento, resultado, detalhe);
        auditoria.registrar(ator.lojaId(), ator.usuarioId(), "FISCAL_" + para, "DOCUMENTO_FISCAL", docId.toString(), detalhe);
    }

    private void evento(UUID lojaId, UUID docId, UUID operadorId, String tipo, String resultado, String detalhe) {
        jdbc.sql("""
                insert into fiscal_evento (id, loja_id, documento_id, operador_id, tipo, resultado, detalhe)
                values (:id, :l, :d, :o, :t, :r, :det)
                """).param("id", UUID.randomUUID()).param("l", lojaId).param("d", docId).param("o", operadorId)
                .param("t", tipo).param("r", resultado).param("det", corta(detalhe, 300)).update();
    }

    private VendaTrava travarVenda(UUID lojaId, UUID vendaId) {
        return jdbc.sql("select id, numero, total from venda where id = :id and loja_id = :l for update")
                .param("id", vendaId).param("l", lojaId).query(VendaTrava.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "VENDA_NAO_ENCONTRADA", "Venda não encontrada."));
    }

    private Linha travarDocumento(UUID lojaId, UUID vendaId) {
        return jdbc.sql(SELECT_DOC + " for update").param("l", lojaId).param("v", vendaId).query(Linha.class).optional()
                .orElseThrow(() -> semDocumento());
    }

    private Linha existente(UUID lojaId, UUID vendaId) {
        return jdbc.sql(SELECT_DOC).param("l", lojaId).param("v", vendaId).query(Linha.class).optional()
                .orElseThrow(() -> semDocumento());
    }

    private static NegocioException semDocumento() {
        return new NegocioException(HttpStatus.NOT_FOUND, "DOCUMENTO_FISCAL_NAO_ENCONTRADO",
                "Esta venda ainda não tem documento fiscal.");
    }

    private boolean vendaCancelada(UUID lojaId, UUID vendaId) {
        return Boolean.TRUE.equals(jdbc.sql("""
                select exists (select 1 from venda_devolucao where loja_id = :l and venda_id = :v and tipo = 'CANCELAMENTO')
                """).param("l", lojaId).param("v", vendaId).query(Boolean.class).single());
    }

    private boolean recente(Linha doc) {
        return doc.ultimoEnvioEm() != null && doc.ultimoEnvioEm().isAfter(OffsetDateTime.now().minusSeconds(envioTimeoutSegundos));
    }

    private void exigirConfigurado() {
        if (!emissor.configurado()) {
            throw new NegocioException(HttpStatus.CONFLICT, "FISCAL_NAO_CONFIGURADO",
                    "O emissor fiscal ainda não foi configurado para a loja (cenário fiscal em definição).");
        }
    }

    private <T> T na(Supplier<T> trabalho) {
        return tx.execute(status -> trabalho.get());
    }

    private static String corta(String texto, int max) {
        return texto == null ? null : texto.substring(0, Math.min(texto.length(), max));
    }
}
