package br.com.mercadinho.api.migracao;

import br.com.mercadinho.api.comum.NegocioException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;

/**
 * Leitura da planilha de saldos de abertura (MIG-02): CSV com um título ou crédito por linha. Reaproveita o leitor
 * de tabela da carga inicial (separador, aspas, BOM) e mapeia as colunas pelo cabeçalho, com sinônimos comuns ou
 * mapeamento explícito. As células seguem como texto: a validação fica no serviço.
 */
final class PlanilhaAbertura {

    /** Células já mapeadas. `numero` é a linha da planilha (o cabeçalho é a linha 1). */
    record Linha(int numero, String tipo, String documento, String pessoa, String referencia, String vencimento,
                 String original, String baixado, String saldo) {
        /** Representação estável das células, usada na impressão digital da carga. */
        String canonica() {
            return String.join("\u001f", tipo.trim().toUpperCase(), documento.replaceAll("\\D", ""),
                    pessoa.trim().toLowerCase(), referencia.trim().toLowerCase(), vencimento.trim(), original.trim(),
                    baixado.trim(), saldo.trim());
        }
    }

    static final int MAX_LINHAS = 5000;
    static final List<String> CAMPOS = List.of("tipo", "documento", "pessoa", "referencia", "vencimento", "original",
            "baixado", "saldo");

    private static final Map<String, Set<String>> SINONIMOS = Map.of(
            "tipo", Set.of("tipo", "natureza", "categoria"),
            "documento", Set.of("documento", "cpf", "cnpj", "cpfcnpj", "doc", "documentopessoa"),
            "pessoa", Set.of("pessoa", "nome", "cliente", "fornecedor", "devedor", "credor"),
            "referencia", Set.of("referencia", "numero", "titulo", "nota", "caderneta", "documentoref", "numerodocumento"),
            "vencimento", Set.of("vencimento", "venc", "datavencimento", "datadevencimento"),
            "original", Set.of("original", "valororiginal", "valortotal", "valor", "total"),
            "baixado", Set.of("baixado", "valorbaixado", "pago", "valorpago", "recebido", "valorrecebido", "abatido"),
            "saldo", Set.of("saldo", "saldoaberto", "emaberto", "saldodevedor", "saldoemaberto"));

    private static final List<DateTimeFormatter> DATAS = List.of(
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT),
            DateTimeFormatter.ofPattern("dd/MM/uuuu").withResolverStyle(ResolverStyle.STRICT));

    private PlanilhaAbertura() {
    }

    static List<Linha> ler(String csv, Map<String, String> mapeamento) {
        if (csv == null || csv.isBlank()) {
            throw erro("PLANILHA_VAZIA", "A planilha está vazia.");
        }
        List<List<String>> tabela = PlanilhaCarga.tabela(csv);
        if (tabela.size() < 2) {
            throw erro("PLANILHA_VAZIA", "A planilha precisa do cabeçalho e de ao menos uma linha de saldo.");
        }
        Map<String, Integer> colunas = mapear(tabela.get(0), mapeamento == null ? Map.of() : mapeamento);
        List<Linha> linhas = new ArrayList<>();
        for (int i = 1; i < tabela.size(); i++) {
            List<String> c = tabela.get(i);
            if (c.stream().allMatch(String::isBlank)) {
                continue;
            }
            linhas.add(new Linha(i + 1, celula(c, colunas, "tipo"), celula(c, colunas, "documento"),
                    celula(c, colunas, "pessoa"), celula(c, colunas, "referencia"), celula(c, colunas, "vencimento"),
                    celula(c, colunas, "original"), celula(c, colunas, "baixado"), celula(c, colunas, "saldo")));
        }
        if (linhas.isEmpty()) {
            throw erro("PLANILHA_VAZIA", "A planilha não tem linhas de saldo.");
        }
        if (linhas.size() > MAX_LINHAS) {
            throw erro("PLANILHA_GRANDE", "A migração aceita até " + MAX_LINHAS + " linhas por envio; divida a planilha.");
        }
        return linhas;
    }

    /** Aceita `2026-12-31` e `31/12/2026`; devolve nulo se não for uma data de calendário válida. */
    static LocalDate data(String bruto) {
        String s = bruto == null ? "" : bruto.trim();
        for (DateTimeFormatter f : DATAS) {
            try {
                return LocalDate.parse(s, f);
            } catch (java.time.format.DateTimeParseException ignorada) {
                // tenta o próximo formato
            }
        }
        return null;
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
            int i = nomes.indexOf(PlanilhaCarga.chave(e.getValue()));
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
        List<String> faltam = new ArrayList<>();
        if (!colunas.containsKey("tipo")) {
            faltam.add("tipo");
        }
        if (!colunas.containsKey("pessoa") && !colunas.containsKey("documento")) {
            faltam.add("pessoa ou documento");
        }
        if (!colunas.containsKey("saldo") && !colunas.containsKey("original")) {
            faltam.add("saldo ou valor original");
        }
        if (!colunas.containsKey("vencimento")) {
            faltam.add("vencimento");
        }
        if (!faltam.isEmpty()) {
            throw erro("COLUNA_OBRIGATORIA_AUSENTE", "Não encontrei as colunas obrigatórias: " + String.join(", ", faltam)
                    + ". Informe o mapeamento do campo para o nome da coluna.");
        }
        return colunas;
    }

    private static NegocioException erro(String codigo, String mensagem) {
        return new NegocioException(HttpStatus.BAD_REQUEST, codigo, mensagem);
    }
}
