package br.com.mercadinho.api.migracao;

import br.com.mercadinho.api.comum.NegocioException;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;

/**
 * Leitura da planilha da carga inicial (CSV exportado do Excel ou LibreOffice). Detecta o separador
 * (`;`, `,` ou tabulação), aceita aspas e BOM, mapeia as colunas pelo cabeçalho (com sinônimos comuns ou
 * mapeamento explícito) e devolve as células de cada linha como texto: a validação fica na carga.
 */
final class PlanilhaCarga {

    /** Células já mapeadas, ainda como texto. `numero` é a linha da planilha (o cabeçalho é a linha 1). */
    record Linha(int numero, String sku, String descricao, String unidade, String preco, String saldo,
                 String codigos) {
        /** Representação estável das células, usada na impressão digital da carga. */
        String canonica() {
            return String.join("\u001f", sku.trim().toLowerCase(), descricao.trim(), unidade.trim().toUpperCase(),
                    preco.trim(), saldo.trim(), codigos.trim());
        }
    }

    static final int MAX_LINHAS = 5000;
    static final List<String> CAMPOS = List.of("sku", "descricao", "unidade", "preco", "saldo", "codigos");
    private static final List<String> OBRIGATORIOS = List.of("sku", "descricao", "unidade", "preco");

    private static final Map<String, Set<String>> SINONIMOS = Map.of(
            "sku", Set.of("sku", "codigointerno", "codigoproduto", "cod", "codigo", "referencia", "ref"),
            "descricao", Set.of("descricao", "produto", "nome", "descricaoproduto", "item"),
            "unidade", Set.of("unidade", "un", "und", "unid", "medida"),
            "preco", Set.of("preco", "precovenda", "precodevenda", "valor", "valorvenda", "pv"),
            "saldo", Set.of("saldo", "estoque", "quantidade", "qtd", "qtde", "contagem", "inventario"),
            "codigos", Set.of("codigos", "codigodebarras", "codigobarras", "barras", "ean", "gtin", "codbarras"));

    private PlanilhaCarga() {
    }

    static List<Linha> ler(String csv, Map<String, String> mapeamento) {
        if (csv == null || csv.isBlank()) {
            throw erro("PLANILHA_VAZIA", "A planilha está vazia.");
        }
        List<List<String>> tabela = tabela(csv);
        if (tabela.size() < 2) {
            throw erro("PLANILHA_VAZIA", "A planilha precisa do cabeçalho e de ao menos uma linha de produto.");
        }
        Map<String, Integer> colunas = mapear(tabela.get(0), mapeamento == null ? Map.of() : mapeamento);
        List<Linha> linhas = new ArrayList<>();
        for (int i = 1; i < tabela.size(); i++) {
            List<String> c = tabela.get(i);
            if (c.stream().allMatch(String::isBlank)) {
                continue;
            }
            linhas.add(new Linha(i + 1, celula(c, colunas, "sku"), celula(c, colunas, "descricao"),
                    celula(c, colunas, "unidade"), celula(c, colunas, "preco"), celula(c, colunas, "saldo"),
                    celula(c, colunas, "codigos")));
        }
        if (linhas.isEmpty()) {
            throw erro("PLANILHA_VAZIA", "A planilha não tem linhas de produto.");
        }
        if (linhas.size() > MAX_LINHAS) {
            throw erro("PLANILHA_GRANDE", "A carga aceita até " + MAX_LINHAS + " linhas por envio; divida a planilha.");
        }
        return linhas;
    }

    /** Aceita `1234.56`, `1234,56` e `1.234,56`. O ponto só é milhar quando há vírgula decimal. */
    static BigDecimal numero(String bruto) {
        String s = bruto.trim().replace("R$", "").replace(" ", "");
        if (s.contains(",")) {
            s = s.replace(".", "").replace(',', '.');
        } else if (s.chars().filter(ch -> ch == '.').count() > 1) {
            throw new NumberFormatException(bruto);
        }
        return new BigDecimal(s);
    }

    private static String celula(List<String> celulas, Map<String, Integer> colunas, String campo) {
        Integer i = colunas.get(campo);
        return i == null || i >= celulas.size() ? "" : celulas.get(i).trim();
    }

    private static Map<String, Integer> mapear(List<String> cabecalho, Map<String, String> mapeamento) {
        List<String> nomes = cabecalho.stream().map(PlanilhaCarga::chave).toList();
        Map<String, Integer> colunas = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : mapeamento.entrySet()) {
            if (!CAMPOS.contains(e.getKey())) {
                throw erro("CAMPO_DESCONHECIDO", "Campo de mapeamento desconhecido: " + e.getKey() + ".");
            }
            int i = nomes.indexOf(chave(e.getValue()));
            if (i < 0) {
                throw erro("COLUNA_NAO_ENCONTRADA", "A coluna \"" + e.getValue() + "\" não existe no cabeçalho.");
            }
            colunas.put(e.getKey(), i);
        }
        for (String campo : CAMPOS) {
            if (colunas.containsKey(campo)) {
                continue;
            }
            for (int i = 0; i < nomes.size(); i++) {
                if (SINONIMOS.get(campo).contains(nomes.get(i)) && !colunas.containsValue(i)) {
                    colunas.put(campo, i);
                    break;
                }
            }
        }
        List<String> faltam = OBRIGATORIOS.stream().filter(c -> !colunas.containsKey(c)).toList();
        if (!faltam.isEmpty()) {
            throw erro("COLUNA_OBRIGATORIA_AUSENTE",
                    "Não encontrei as colunas obrigatórias: " + String.join(", ", faltam)
                            + ". Informe o mapeamento do campo para o nome da coluna.");
        }
        return colunas;
    }

    private static String chave(String nome) {
        String s = Normalizer.normalize(nome == null ? "" : nome.replace("﻿", ""), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toLowerCase();
        return s.replaceAll("[^a-z0-9]", "");
    }

    private static List<List<String>> tabela(String texto) {
        String t = texto.startsWith("﻿") ? texto.substring(1) : texto;
        char sep = separador(t);
        List<List<String>> linhas = new ArrayList<>();
        List<String> atual = new ArrayList<>();
        StringBuilder c = new StringBuilder();
        boolean aspas = false;
        for (int i = 0; i < t.length(); i++) {
            char ch = t.charAt(i);
            if (aspas) {
                if (ch == '"') {
                    if (i + 1 < t.length() && t.charAt(i + 1) == '"') {
                        c.append('"');
                        i++;
                    } else {
                        aspas = false;
                    }
                } else {
                    c.append(ch);
                }
            } else if (ch == '"') {
                aspas = true;
            } else if (ch == sep) {
                atual.add(c.toString());
                c.setLength(0);
            } else if (ch == '\n') {
                atual.add(c.toString());
                c.setLength(0);
                linhas.add(atual);
                atual = new ArrayList<>();
            } else if (ch != '\r') {
                c.append(ch);
            }
        }
        if (aspas) {
            throw erro("PLANILHA_INVALIDA", "Há aspas sem fechamento na planilha.");
        }
        if (c.length() > 0 || !atual.isEmpty()) {
            atual.add(c.toString());
            linhas.add(atual);
        }
        return linhas;
    }

    /** Separador mais frequente, fora de aspas, na primeira linha (o cabeçalho). */
    private static char separador(String t) {
        int pontoVirgula = 0;
        int virgula = 0;
        int tab = 0;
        boolean aspas = false;
        for (int i = 0; i < t.length(); i++) {
            char ch = t.charAt(i);
            if (ch == '"') {
                aspas = !aspas;
            } else if (!aspas) {
                if (ch == '\n') {
                    break;
                }
                if (ch == ';') {
                    pontoVirgula++;
                } else if (ch == ',') {
                    virgula++;
                } else if (ch == '\t') {
                    tab++;
                }
            }
        }
        if (tab > pontoVirgula && tab > virgula) {
            return '\t';
        }
        return virgula > pontoVirgula ? ',' : ';';
    }

    private static NegocioException erro(String codigo, String mensagem) {
        return new NegocioException(HttpStatus.BAD_REQUEST, codigo, mensagem);
    }
}
