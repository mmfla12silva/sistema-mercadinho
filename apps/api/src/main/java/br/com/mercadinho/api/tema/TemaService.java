package br.com.mercadinho.api.tema;

import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.comum.NegocioException;
import java.time.OffsetDateTime;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Tema visual da loja (UX-02): a cor primária que pinta botões, links e itens selecionados nos quatro canais.
 *
 * <p>A API valida a cor (não só o cliente): formato {@code #RRGGBB} e contraste mínimo de 4,5:1 contra branco (texto
 * dos botões) e contra o fundo claro {@code #F8FAFC} (links), o critério AA de texto normal da WCAG 2.1. Gravar exige
 * LOJA_CONFIGURAR na loja da sessão, a versão vista pelo cliente (409 se estiver velha) e é auditado com o valor
 * anterior e o novo. Loja sem gravação usa o padrão, versão 0.
 */
@Service
public class TemaService {

    public static final String COR_PADRAO = "#0F766E";
    public static final double CONTRASTE_MINIMO = 4.5;
    private static final String BRANCO = "#FFFFFF";
    private static final String FUNDO_CLARO = "#F8FAFC";
    private static final Pattern FORMATO = Pattern.compile("^#[0-9A-Fa-f]{6}$");

    /** {@code personalizado} é falso quando a loja usa a cor padrão. */
    public record Tema(int versao, String corPrimaria, boolean personalizado, OffsetDateTime atualizadoEm) {
    }

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;

    public TemaService(JdbcClient jdbc, AuditoriaService auditoria) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
    }

    @Transactional(readOnly = true)
    public Tema obter(UUID lojaId) {
        return jdbc.sql("select versao, cor_primaria, atualizada_em from loja_tema where loja_id = :l")
                .param("l", lojaId)
                .query((rs, n) -> {
                    String cor = rs.getString("cor_primaria");
                    return new Tema(rs.getInt("versao"), cor, !COR_PADRAO.equals(cor),
                            rs.getObject("atualizada_em", OffsetDateTime.class));
                })
                .optional().orElseGet(() -> new Tema(0, COR_PADRAO, false, null));
    }

    @Transactional
    public Tema salvar(SessaoUsuario ator, int versao, String corInformada) {
        String cor = validar(corInformada);
        UUID lojaId = ator.lojaId();
        // trava a linha da loja: gravações simultâneas se enfileiram e a segunda vê a versão nova
        jdbc.sql("select id from loja where id = :l for update").param("l", lojaId).query(UUID.class).single();
        Tema atual = obter(lojaId);
        if (atual.versao() != versao) {
            throw new NegocioException(HttpStatus.CONFLICT, "VERSAO_DESATUALIZADA",
                    "O tema foi alterado por outra pessoa (versão atual " + atual.versao() + "). Recarregue e confira antes de salvar.");
        }
        int nova = atual.versao() + 1;
        jdbc.sql("""
                insert into loja_tema (loja_id, versao, cor_primaria, atualizada_por) values (:l, :v, :c, :op)
                on conflict (loja_id) do update set versao = :v, cor_primaria = :c, atualizada_em = now(), atualizada_por = :op
                """).param("l", lojaId).param("v", nova).param("c", cor).param("op", ator.usuarioId()).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "LOJA_TEMA_ALTERADO", "LOJA_TEMA", lojaId.toString(),
                "v" + atual.versao() + "->v" + nova + " corPrimaria: " + atual.corPrimaria() + " -> " + cor);
        return obter(lojaId);
    }

    /** Normaliza para maiúsculas e recusa cor fora do formato ou sem contraste suficiente. */
    static String validar(String cor) {
        if (cor == null || !FORMATO.matcher(cor.trim()).matches()) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "COR_INVALIDA", "Informe a cor no formato #RRGGBB.");
        }
        String normalizada = cor.trim().toUpperCase(Locale.ROOT);
        double contraBranco = razaoContraste(normalizada, BRANCO);
        double contraFundo = razaoContraste(normalizada, FUNDO_CLARO);
        if (Math.min(contraBranco, contraFundo) < CONTRASTE_MINIMO) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CONTRASTE_INSUFICIENTE",
                    "A cor " + normalizada + " é clara demais: o contraste com branco e com o fundo claro deve ser de pelo menos "
                            + "4,5:1 (obtido " + String.format(Locale.forLanguageTag("pt-BR"), "%.2f", Math.min(contraBranco, contraFundo))
                            + ":1). Escolha uma cor mais escura.");
        }
        return normalizada;
    }

    static double luminancia(String hex) {
        double[] c = new double[3];
        for (int i = 0; i < 3; i++) {
            double v = Integer.parseInt(hex.substring(1 + 2 * i, 3 + 2 * i), 16) / 255.0;
            c[i] = v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
        }
        return 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2];
    }

    static double razaoContraste(String a, String b) {
        double la = luminancia(a);
        double lb = luminancia(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }
}
