package dev.rabauer.quanta.backend.counterpart;

import dev.rabauer.quanta.backend.counterpart.ContractTerms.CancelTo;

import java.time.Period;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Lengths of time in contract clauses: "24 Monate", "einer Frist von vier Wochen", "a twelve-month term". */
final class Durations {

    private static final List<String> GERMAN = List.of("null", "ein", "zwei", "drei", "vier", "fünf", "sechs", "sieben", "acht", "neun", "zehn", "elf", "zwölf",
            "dreizehn", "vierzehn", "fünfzehn", "sechzehn", "siebzehn", "achtzehn", "neunzehn");
    private static final List<String> GERMAN_TENS = List.of("zwanzig", "dreißig", "vierzig", "fünfzig", "sechzig", "siebzig", "achtzig", "neunzig");
    private static final List<String> ENGLISH = List.of("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
            "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen");
    private static final List<String> ENGLISH_TENS = List.of("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety");
    private static final Map<String, Integer> NUMBERS = numbers();

    private static final String COUNT = "(\\d{1,3}|" + NUMBERS.keySet().stream().sorted(Comparator.comparing(String::length).reversed()).collect(Collectors.joining("|")) + ")";

    /** A bracket may repeat the number ("drei (3) Monate"), and a word may stand in between ("12 volle Monate"). */
    private static final Pattern LENGTH = Pattern.compile("(?<![\\p{L}\\d.,-])" + COUNT
            + "(?:\\s*\\([\\p{L}\\d-]+\\))?[\\s-]*(?:(?:volle[nr]?|ganze[nrs]?|weitere[nrs]?|full|further|additional|more|calendar|consecutive|clear|whole)\\s+)?"
            + "(?:kalender|vertrags|versicherungs|mitglieds)?(tag|tägig|woche|wöchig|monat|quartal|vierteljahr|halbjahr|jahr|jährig|day|week|fortnight|month|quarter|year)(?:en|es|e|s|n|ige[nrs]?|ig|e[nrs])?(?!\\p{L})");

    private static final Pattern MONTHLY = Pattern.compile("(?<!\\p{L})(?:monatlich kündbar|monatlich gekündigt|monthly notice|month[- ]to[- ]month|cancel(?:led)? monthly)");
    private static final Pattern ANY_TIME = Pattern.compile("(?<!\\p{L})(?:jederzeit|täglich kündbar|(?:at )?any ?time|whenever you (?:like|want|wish))(?!\\p{L})");
    private static final Pattern WITHIN_ONE = Pattern.compile("(?:innerhalb|binnen|dauer|frist|ablauf|während) $");
    private static final Pattern HALF_YEAR = Pattern.compile("halbe[ns] jahr|half a year");
    private static final Pattern YEARLY = Pattern.compile("(?<!\\p{L})(?:weiteres jahr|von jahr zu jahr|jahr für jahr|year to year|another year)");

    private static final Pattern YEAR_END = Pattern.compile("jahresende|(?:ende|schluss) (?:des|eines|jeden|jedes) (?:laufenden |jeweiligen )?(?:kalender|geschäfts)?jahres"
            + "|31\\. ?(?:12\\.|dezember)(?! ?\\d)|end of (?:the|a|each|any) (?:calendar )?year|31 december(?! \\d)|last day of (?:the|a|each|any) (?:calendar )?year");
    private static final Pattern QUARTER_END = Pattern.compile("quartalsende|ende (?:des|eines|jeden|jedes) (?:kalender)?(?:quartals|vierteljahres)|end of (?:the|a|each|any) (?:calendar )?quarter");
    private static final Pattern MONTH_END = Pattern.compile("monatsende|monatsletzten|ende (?:des|eines|jeden|jedes) (?:laufenden |jeweiligen |folgenden )?(?:kalender)?monats"
            + "|end of (?:the|a|each|any) (?:calendar )?month|last day of (?:the|a|each|any) (?:calendar )?month|letzten tag (?:des|eines) (?:kalender)?monats");

    private Durations() {
    }

    private static Map<String, Integer> numbers() {
        Map<String, Integer> all = new HashMap<>(Map.of("eine", 1, "einem", 1, "einer", 1, "eines", 1, "einen", 1, "a", 1, "an", 1));
        for (int i = 1; i < GERMAN.size(); i++) {
            all.put(GERMAN.get(i), i);
            all.put(ENGLISH.get(i), i);
        }
        for (int tens = 0; tens < GERMAN_TENS.size(); tens++) {
            int value = 10 * (tens + 2);
            all.put(GERMAN_TENS.get(tens), value);
            all.put(ENGLISH_TENS.get(tens), value);
            for (int i = 1; i < 10; i++) {
                all.put(GERMAN.get(i) + "und" + GERMAN_TENS.get(tens), value + i);
                all.put(ENGLISH_TENS.get(tens) + "-" + ENGLISH.get(i), value + i);
                all.put(ENGLISH_TENS.get(tens) + " " + ENGLISH.get(i), value + i);
            }
        }
        return Map.copyOf(all);
    }

    static List<Period> in(String quote) {
        List<Period> found = new ArrayList<>();
        if (quote == null) {
            return found;
        }
        String text = normal(quote);
        for (Matcher m = LENGTH.matcher(text); m.find(); ) {
            if (m.group(1).equals("eines") && !WITHIN_ONE.matcher(text.substring(0, m.start())).find()) {
                continue; // "am 5. eines Monats", "bis Ende März eines Jahres"
            }
            Integer named = NUMBERS.get(m.group(1));
            int count = named != null ? named : Integer.parseInt(m.group(1));
            found.add(switch (m.group(2)) {
                case "tag", "tägig", "day" -> Period.ofDays(count);
                case "woche", "wöchig", "week" -> Period.ofWeeks(count);
                case "fortnight" -> Period.ofWeeks(2 * count);
                case "monat", "month" -> Period.ofMonths(count);
                case "quartal", "vierteljahr", "quarter" -> Period.ofMonths(3 * count);
                case "halbjahr" -> Period.ofMonths(6 * count);
                default -> Period.ofMonths(12 * count);
            });
        }
        if (HALF_YEAR.matcher(text).find()) {
            found.add(Period.ofMonths(6));
        }
        if (found.isEmpty() && YEARLY.matcher(text).find()) {
            found.add(Period.ofMonths(12));
        }
        return found;
    }

    /** The notice of clauses without a number: "monatlich kündbar" is a month, "jederzeit kündbar" none at all. */
    static List<Period> noticeIn(String quote) {
        List<Period> found = in(quote);
        if (found.isEmpty() && quote != null) {
            if (MONTHLY.matcher(normal(quote)).find()) {
                found.add(Period.ofMonths(1));
            } else if (ANY_TIME.matcher(normal(quote)).find()) {
                found.add(Period.ZERO);
            }
        }
        return found;
    }

    static CancelTo cancelTo(String quote) {
        String text = quote == null ? "" : normal(quote);
        return YEAR_END.matcher(text).find() ? CancelTo.YEAR_END : QUARTER_END.matcher(text).find() ? CancelTo.QUARTER_END
                : MONTH_END.matcher(text).find() ? CancelTo.MONTH_END : CancelTo.ANY_DAY;
    }

    private static String normal(String text) {
        return text.toLowerCase(Locale.ROOT).replaceAll("[*_|]+", " ").replaceAll("\\s+", " ");
    }
}
