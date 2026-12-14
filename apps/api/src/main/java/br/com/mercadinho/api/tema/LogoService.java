package br.com.mercadinho.api.tema;

import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.comum.NegocioException;
import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.Iterator;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Logotipo próprio da loja (UX-02). Sem arquivo, os canais usam a marca padrão.
 *
 * <p>A API valida o arquivo (não só o cliente): PNG com assinatura e dimensões lidas sem decodificar a imagem, ou SVG em
 * UTF-8 sem script, evento, objeto externo, referência de rede ou declaração de entidade. O SVG também é exibido pelos
 * clientes só como imagem (sem executar script), então a recusa é uma segunda barreira. Gravar exige LOJA_CONFIGURAR
 * na loja da sessão e a versão vista pelo cliente (409 se estiver velha), e é auditado.
 */
@Service
public class LogoService {

    public static final int TAMANHO_MAXIMO = 512 * 1024;
    public static final int LADO_MAXIMO_PX = 2048;
    public static final String PNG = "image/png";
    public static final String SVG = "image/svg+xml";
    private static final byte[] ASSINATURA_PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    /** Tudo o que faz um SVG executar código, buscar recurso fora do arquivo ou expandir entidades. */
    private static final Pattern SVG_PROIBIDO = Pattern.compile(
            "<\\s*(script|foreignobject|iframe|embed|object|image|use|animate|set|handler|audio|video|link|meta)\\b"
                    + "|\\son[a-z]+\\s*="
                    + "|javascript:|vbscript:|data:"
                    + "|<!\\s*(doctype|entity)|<\\?xml-stylesheet"
                    + "|@import|url\\(\\s*['\"]?\\s*(https?:|//|data:)"
                    + "|(href|src)\\s*=\\s*['\"]?\\s*[^#'\"\\s]");

    /** {@code dados} é o arquivo em base64; ambos nulos quando a loja usa a marca padrão. */
    public record Logo(int versao, String tipo, String dados, boolean personalizado, OffsetDateTime atualizadoEm) {
    }

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;

    public LogoService(JdbcClient jdbc, AuditoriaService auditoria) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
    }

    @Transactional(readOnly = true)
    public Logo obter(UUID lojaId) {
        return jdbc.sql("select versao, tipo, dados, atualizada_em from loja_logo where loja_id = :l")
                .param("l", lojaId)
                .query((rs, n) -> {
                    byte[] bytes = rs.getBytes("dados");
                    return new Logo(rs.getInt("versao"), rs.getString("tipo"),
                            bytes == null ? null : Base64.getEncoder().encodeToString(bytes), bytes != null,
                            rs.getObject("atualizada_em", OffsetDateTime.class));
                })
                .optional().orElseGet(() -> new Logo(0, null, null, false, null));
    }

    @Transactional
    public Logo salvar(SessaoUsuario ator, int versao, String tipo, String dadosBase64) {
        byte[] bytes = validar(tipo, dadosBase64);
        return gravar(ator, versao, tipo, bytes, "enviado (" + tipo + ", " + bytes.length + " bytes)");
    }

    /** Volta à marca padrão: grava a linha sem arquivo e incrementa a versão. */
    @Transactional
    public Logo restaurarPadrao(SessaoUsuario ator, int versao) {
        return gravar(ator, versao, null, null, "restaurada a marca padrão");
    }

    private Logo gravar(SessaoUsuario ator, int versao, String tipo, byte[] bytes, String resumo) {
        UUID lojaId = ator.lojaId();
        // trava a linha da loja: gravações simultâneas se enfileiram e a segunda vê a versão nova
        jdbc.sql("select id from loja where id = :l for update").param("l", lojaId).query(UUID.class).single();
        Logo atual = obter(lojaId);
        if (atual.versao() != versao) {
            throw new NegocioException(HttpStatus.CONFLICT, "VERSAO_DESATUALIZADA",
                    "O logotipo foi alterado por outra pessoa (versão atual " + atual.versao() + "). Recarregue e confira antes de salvar.");
        }
        int nova = atual.versao() + 1;
        jdbc.sql("""
                insert into loja_logo (loja_id, versao, tipo, dados, atualizada_por) values (:l, :v, :t, :d, :op)
                on conflict (loja_id) do update set versao = :v, tipo = :t, dados = :d, atualizada_em = now(), atualizada_por = :op
                """).param("l", lojaId).param("v", nova).param("t", tipo).param("d", bytes).param("op", ator.usuarioId()).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "LOJA_LOGO_ALTERADO", "LOJA_LOGO", lojaId.toString(),
                "v" + atual.versao() + "->v" + nova + " logotipo " + resumo);
        return obter(lojaId);
    }

    /** Decodifica o base64 e confere tipo, tamanho e conteúdo. Devolve os bytes do arquivo. */
    static byte[] validar(String tipo, String dadosBase64) {
        if (!PNG.equals(tipo) && !SVG.equals(tipo)) {
            throw erro("LOGO_TIPO_INVALIDO", "Envie o logotipo em PNG ou SVG.");
        }
        if (dadosBase64 == null || dadosBase64.isBlank()) {
            throw erro("LOGO_VAZIO", "O arquivo do logotipo está vazio.");
        }
        // recusa antes de decodificar: base64 de 512 KB tem no máximo ~700 mil caracteres
        if (dadosBase64.length() > (TAMANHO_MAXIMO / 3 + 2) * 4) {
            throw erro("LOGO_GRANDE_DEMAIS", "O logotipo deve ter no máximo 512 KB.");
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(dadosBase64.trim());
        } catch (IllegalArgumentException e) {
            throw erro("LOGO_INVALIDO", "O arquivo do logotipo não está em base64 válido.");
        }
        if (bytes.length == 0) {
            throw erro("LOGO_VAZIO", "O arquivo do logotipo está vazio.");
        }
        if (bytes.length > TAMANHO_MAXIMO) {
            throw erro("LOGO_GRANDE_DEMAIS", "O logotipo deve ter no máximo 512 KB.");
        }
        if (PNG.equals(tipo)) validarPng(bytes);
        else validarSvg(bytes);
        return bytes;
    }

    private static void validarPng(byte[] bytes) {
        if (bytes.length < ASSINATURA_PNG.length) throw erro("LOGO_INVALIDO", "O arquivo não é um PNG válido.");
        for (int i = 0; i < ASSINATURA_PNG.length; i++) {
            if (bytes[i] != ASSINATURA_PNG[i]) throw erro("LOGO_INVALIDO", "O arquivo não é um PNG válido.");
        }
        // lê só o cabeçalho: largura e altura, sem decodificar os pixels (evita imagem que explode em memória)
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> leitores = ImageIO.getImageReadersByFormatName("png");
            if (in == null || !leitores.hasNext()) throw erro("LOGO_INVALIDO", "O arquivo não é um PNG válido.");
            ImageReader leitor = leitores.next();
            try {
                leitor.setInput(in, true, true);
                int largura = leitor.getWidth(0);
                int altura = leitor.getHeight(0);
                if (largura < 1 || altura < 1 || largura > LADO_MAXIMO_PX || altura > LADO_MAXIMO_PX) {
                    throw erro("LOGO_DIMENSOES", "O PNG deve ter no máximo " + LADO_MAXIMO_PX + " x " + LADO_MAXIMO_PX
                            + " pixels (o enviado tem " + largura + " x " + altura + ").");
                }
            } finally {
                leitor.dispose();
            }
        } catch (NegocioException e) {
            throw e;
        } catch (Exception e) {
            throw erro("LOGO_INVALIDO", "O arquivo não é um PNG válido.");
        }
    }

    private static void validarSvg(byte[] bytes) {
        String texto;
        try {
            texto = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw erro("LOGO_INVALIDO", "O SVG deve estar em UTF-8.");
        }
        String minusculo = texto.toLowerCase(Locale.ROOT).replace("\u0000", "");
        if (!minusculo.stripLeading().startsWith("<svg") && !minusculo.stripLeading().startsWith("<?xml")) {
            throw erro("LOGO_INVALIDO", "O arquivo não é um SVG válido.");
        }
        if (!minusculo.contains("<svg")) throw erro("LOGO_INVALIDO", "O arquivo não é um SVG válido.");
        var proibido = SVG_PROIBIDO.matcher(minusculo);
        if (proibido.find()) {
            throw erro("LOGO_SVG_INSEGURO", "O SVG contém um recurso não permitido (script, evento, imagem ou link externo). "
                    + "Exporte o logotipo só com formas e texto, ou use PNG.");
        }
    }

    private static NegocioException erro(String codigo, String mensagem) {
        return new NegocioException(HttpStatus.BAD_REQUEST, codigo, mensagem);
    }
}
