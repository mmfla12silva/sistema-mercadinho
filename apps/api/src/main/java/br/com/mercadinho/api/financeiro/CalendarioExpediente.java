package br.com.mercadinho.api.financeiro;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Set;

/**
 * Dias sem expediente da loja (recomendação padrão aprovada): domingos, feriados nacionais e o que a loja cadastrar (feriados municipais e dias da semana). O vencimento do fiado que
 * cai em um deles passa para o próximo dia com expediente. Só o vencimento muda; o prazo aplicado (15 ou 30 dias) é
 * gravado como está.
 */
public final class CalendarioExpediente {

    /** Feriados nacionais de data fixa, como "mês-dia". */
    private static final Set<String> FIXOS = Set.of("01-01", "04-21", "05-01", "09-07", "10-12", "11-02", "11-15", "11-20", "12-25");

    private CalendarioExpediente() {
    }

    /** Dias sem expediente que a loja cadastrou: datas avulsas (feriado municipal, recesso) e dias da semana. */
    public record Calendario(Set<LocalDate> datas, Set<DayOfWeek> diasSemana) {
        public static final Calendario PADRAO = new Calendario(Set.of(), Set.of());
    }

    /** Teto de dias procurados; o cadastro da loja mantém um dia da semana aberto, então não é atingido na prática. */
    private static final int LIMITE_BUSCA = 800;

    public static boolean semExpediente(LocalDate dia) {
        return semExpediente(dia, Calendario.PADRAO);
    }

    public static boolean semExpediente(LocalDate dia, Calendario loja) {
        if (loja.datas().contains(dia) || loja.diasSemana().contains(dia.getDayOfWeek())) {
            return true;
        }
        if (dia.getDayOfWeek() == DayOfWeek.SUNDAY) {
            return true;
        }
        String chave = String.format("%02d-%02d", dia.getMonthValue(), dia.getDayOfMonth());
        return FIXOS.contains(chave) || dia.equals(pascoa(dia.getYear()).minusDays(2));
    }

    /** O próprio dia, se houver expediente; senão o primeiro dia seguinte com expediente. */
    public static LocalDate proximoComExpediente(LocalDate dia) {
        return proximoComExpediente(dia, Calendario.PADRAO);
    }

    /** Idem, somando os dias sem expediente cadastrados pela loja aos domingos e feriados nacionais. */
    public static LocalDate proximoComExpediente(LocalDate dia, Calendario loja) {
        LocalDate d = dia;
        for (int i = 0; semExpediente(d, loja); i++) {
            if (i >= LIMITE_BUSCA) {
                throw new IllegalStateException("Calendário da loja sem dia com expediente a partir de " + dia);
            }
            d = d.plusDays(1);
        }
        return d;
    }

    /** Domingo de Páscoa (algoritmo gregoriano anônimo), base da Sexta-feira Santa. */
    static LocalDate pascoa(int ano) {
        int a = ano % 19;
        int b = ano / 100;
        int c = ano % 100;
        int d = b / 4;
        int e = b % 4;
        int f = (b + 8) / 25;
        int g = (b - f + 1) / 3;
        int h = (19 * a + b - d - g + 15) % 30;
        int i = c / 4;
        int k = c % 4;
        int l = (32 + 2 * e + 2 * i - h - k) % 7;
        int m = (a + 11 * h + 22 * l) / 451;
        int mes = (h + l - 7 * m + 114) / 31;
        int dia = (h + l - 7 * m + 114) % 31 + 1;
        return LocalDate.of(ano, mes, dia);
    }
}
