package br.com.mercadinho.api.relatorio;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;

/**
 * Montagem de CSV para abrir direto no Excel em pt-BR: UTF-8 com BOM, separador ponto e vírgula, vírgula decimal,
 * linhas terminadas em CRLF e aspas duplas quando o texto traz separador, aspas ou quebra de linha.
 *
 * <p>Texto que o usuário digitou (descrição, justificativa, nome) e que começa com {@code = + - @}, tabulação ou
 * retorno de carro é prefixado com apóstrofo para a planilha não interpretá-lo como fórmula (injeção de CSV).
 * Números não passam por essa proteção: um valor negativo continua numérico.
 */
final class Csv {

    private static final byte[] BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};

    private final StringBuilder corpo = new StringBuilder();

    Csv linha(Object... celulas) {
        for (int i = 0; i < celulas.length; i++) {
            if (i > 0) {
                corpo.append(';');
            }
            corpo.append(celula(celulas[i]));
        }
        corpo.append("\r\n");
        return this;
    }

    static String celula(Object valor) {
        if (valor == null) {
            return "";
        }
        if (valor instanceof BigDecimal n) {
            return n.toPlainString().replace('.', ',');
        }
        if (valor instanceof Number || valor instanceof Boolean) {
            return valor.toString();
        }
        String texto = valor.toString();
        if (!texto.isEmpty() && "=+-@\t\r".indexOf(texto.charAt(0)) >= 0) {
            texto = "'" + texto;
        }
        if (texto.contains(";") || texto.contains("\"") || texto.contains("\n") || texto.contains("\r")) {
            texto = "\"" + texto.replace("\"", "\"\"") + "\"";
        }
        return texto;
    }

    byte[] bytes() {
        byte[] texto = corpo.toString().getBytes(StandardCharsets.UTF_8);
        byte[] saida = new byte[BOM.length + texto.length];
        System.arraycopy(BOM, 0, saida, 0, BOM.length);
        System.arraycopy(texto, 0, saida, BOM.length, texto.length);
        return saida;
    }
}
