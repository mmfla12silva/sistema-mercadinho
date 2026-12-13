package br.com.mercadinho.api.contingencia;

import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.comum.NegocioException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Política de contingência do caixa offline (PDV-04). O que a loja ainda não decidiu fica desligado: sem política
 * gravada, nenhuma venda é aceita como contingência. A API é quem decide; o cliente só copia a política para
 * saber o que oferecer sem rede, e a API a reconfere quando a venda chega.
 *
 * <p>Fora do escopo desta política, por decisão do produto: fiado e venda para cliente identificado nunca entram
 * em contingência, porque exigem o saldo confirmado online.
 */
@Service
public class ContingenciaService {

    public static final int MAX_TERMINAIS = 50;

    /** Regra vigente da loja. `versao` 0 é a regra padrão (nada permitido), ainda não gravada. */
    public record Politica(int versao, boolean vendaAvulsa, boolean cartaoPix, List<String> terminais,
                           OffsetDateTime atualizadaEm) {
    }

    public record PoliticaPedido(int versao, boolean vendaAvulsa, boolean cartaoPix, List<String> terminais) {
    }

    /** O que um terminal pode fazer sem rede, na regra vigente. */
    public record Situacao(int versao, String terminal, boolean permitida, boolean terminalPermitido,
                           boolean vendaAvulsa, boolean cartaoPix, String fechamento) {
    }

    private record Linha(int versao, boolean vendaAvulsa, boolean cartaoPix, OffsetDateTime atualizadaEm) {
    }

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;

    public ContingenciaService(JdbcClient jdbc, AuditoriaService auditoria) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
    }

    @Transactional(readOnly = true)
    public Politica politica(UUID lojaId) {
        Linha l = jdbc.sql("""
                select versao, venda_avulsa, cartao_pix, atualizada_em from contingencia_politica where loja_id = :l
                """).param("l", lojaId).query(Linha.class).optional().orElse(null);
        List<String> terminais = jdbc.sql("select terminal from contingencia_terminal where loja_id = :l order by terminal")
                .param("l", lojaId).query(String.class).list();
        return l == null ? new Politica(0, false, false, terminais, null)
                : new Politica(l.versao(), l.vendaAvulsa(), l.cartaoPix(), terminais, l.atualizadaEm());
    }

    /** Situação do terminal na regra vigente. Terminal vazio ou fora da lista nunca opera em contingência. */
    @Transactional(readOnly = true)
    public Situacao situacao(UUID lojaId, String terminal) {
        Politica p = politica(lojaId);
        String t = terminal == null ? "" : terminal.trim();
        boolean terminalOk = !t.isEmpty() && p.terminais().stream().anyMatch(x -> x.equalsIgnoreCase(t));
        return new Situacao(p.versao(), t, p.vendaAvulsa() && terminalOk, terminalOk, p.vendaAvulsa(), p.cartaoPix(),
                "MANTER_TURNO_ABERTO");
    }

    @Transactional
    public Politica atualizar(SessaoUsuario ator, PoliticaPedido pedido) {
        UUID lojaId = ator.lojaId();
        List<String> terminais = normalizar(pedido.terminais());
        if (pedido.vendaAvulsa() && terminais.isEmpty()) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "TERMINAIS_OBRIGATORIOS",
                    "Para permitir venda em contingência, indique ao menos um terminal.");
        }
        if (pedido.cartaoPix() && !pedido.vendaAvulsa()) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "POLITICA_INCOERENTE",
                    "Cartão e Pix em contingência dependem de a venda avulsa em contingência estar permitida.");
        }
        // Serializa as gravações da mesma loja (a linha da política pode ainda não existir).
        jdbc.sql("select id from loja where id = :l for update").param("l", lojaId).query(UUID.class).single();
        Politica atual = politica(lojaId);
        if (atual.versao() != pedido.versao()) {
            throw new NegocioException(HttpStatus.CONFLICT, "VERSAO_DESATUALIZADA",
                    "A política de contingência foi alterada por outra pessoa (versão atual " + atual.versao()
                            + "). Recarregue e confira antes de salvar.");
        }
        int nova = atual.versao() + 1;
        jdbc.sql("""
                insert into contingencia_politica (loja_id, versao, venda_avulsa, cartao_pix, atualizada_por)
                values (:l, :v, :a, :c, :op)
                on conflict (loja_id) do update set versao = :v, venda_avulsa = :a, cartao_pix = :c,
                    atualizada_em = now(), atualizada_por = :op
                """).param("l", lojaId).param("v", nova).param("a", pedido.vendaAvulsa()).param("c", pedido.cartaoPix())
                .param("op", ator.usuarioId()).update();
        jdbc.sql("delete from contingencia_terminal where loja_id = :l").param("l", lojaId).update();
        for (String t : terminais) {
            jdbc.sql("insert into contingencia_terminal (loja_id, terminal) values (:l, :t)")
                    .param("l", lojaId).param("t", t).update();
        }
        jdbc.sql("""
                insert into contingencia_politica_historico (id, loja_id, versao, venda_avulsa, cartao_pix, terminais, alterada_por)
                values (:id, :l, :v, :a, :c, :t, :op)
                """).param("id", UUID.randomUUID()).param("l", lojaId).param("v", nova).param("a", pedido.vendaAvulsa())
                .param("c", pedido.cartaoPix()).param("t", String.join(",", terminais)).param("op", ator.usuarioId()).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "CONTINGENCIA_POLITICA_ALTERADA", "CONTINGENCIA_POLITICA",
                lojaId.toString(), "v" + atual.versao() + "->v" + nova + " vendaAvulsa=" + pedido.vendaAvulsa()
                        + " cartaoPix=" + pedido.cartaoPix() + " terminais=" + String.join(",", terminais));
        return politica(lojaId);
    }

    /**
     * Confere, na hora em que a venda de contingência chega, se a regra vigente a aceita. Devolve a versão da regra,
     * gravada na venda. Recusa é definitiva (409): o cliente mostra o motivo e a venda fica para decisão do gerente.
     */
    @Transactional(readOnly = true)
    public int exigirVendaPermitida(UUID lojaId, String terminal, boolean temCartaoOuPix) {
        Situacao s = situacao(lojaId, terminal);
        if (!s.vendaAvulsa()) {
            throw new NegocioException(HttpStatus.CONFLICT, "CONTINGENCIA_NAO_PERMITIDA",
                    "A loja não permite venda em contingência (sem rede). A venda não foi registrada.");
        }
        if (!s.terminalPermitido()) {
            throw new NegocioException(HttpStatus.CONFLICT, "CONTINGENCIA_TERMINAL_NAO_PERMITIDO",
                    "O terminal " + (s.terminal().isEmpty() ? "do turno" : s.terminal())
                            + " não está autorizado a vender em contingência.");
        }
        if (temCartaoOuPix && !s.cartaoPix()) {
            throw new NegocioException(HttpStatus.CONFLICT, "CONTINGENCIA_MEIO_NAO_PERMITIDO",
                    "Em contingência, a loja só aceita dinheiro. Cartão e Pix exigem a rede.");
        }
        return s.versao();
    }

    private static List<String> normalizar(List<String> bruto) {
        List<String> saida = new ArrayList<>();
        if (bruto != null) {
            for (String t : bruto) {
                String c = t == null ? "" : t.trim();
                if (c.isEmpty() || c.length() > 40) {
                    throw new NegocioException(HttpStatus.BAD_REQUEST, "TERMINAL_INVALIDO",
                            "Cada terminal deve ter de 1 a 40 caracteres.");
                }
                if (saida.stream().noneMatch(x -> x.equalsIgnoreCase(c))) {
                    saida.add(c.toUpperCase(Locale.ROOT));
                }
            }
        }
        if (saida.size() > MAX_TERMINAIS) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "TERMINAIS_DEMAIS", "Informe no máximo " + MAX_TERMINAIS + " terminais.");
        }
        return saida;
    }
}
