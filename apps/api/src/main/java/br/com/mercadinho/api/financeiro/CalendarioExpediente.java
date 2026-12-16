package br.com.mercadinho.api.financeiro;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Set;

/**
 * Dias sem expediente da loja (recomendação padrão aprovada): domingos e feriados nacionais. O vencimento do fiado que
 * cai em um deles passa para o próximo dia com expediente. Só o vencimento muda; o prazo aplicado (15 ou 30 dias) é
 * gravado como está.
 */
public final class CalendarioExpediente {

    /** Feriados nacionais de data fixa, como "mês-dia". */
    private static final Set<String> FIXOS = Set.of("01-01", "04-21", "05-01", "09-07", "10-12", "11-02", "11-15", "11-20", "12-25");

    private CalendarioExpediente() {
    }

    public static boolean semExpediente(LocalDate dia) {
        if (dia.getDayOfWeek() == DayOfWeek.SUNDAY) {
            return true;
        }
        String chave = String.format("%02d-%02d", dia.getMonthValue(), dia.getDayOfMonth());
        return FIXOS.contains(chave) || dia.equals(pascoa(dia.getYear()).minusDays(2));
    }

    /** O próprio dia, se houver expediente; senão o primeiro dia seguinte com expediente. */
    public static LocalDate proximoComExpediente(LocalDate dia) {
        LocalDate d = dia;
        while (semExpediente(d)) {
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
