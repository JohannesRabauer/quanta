package dev.rabauer.quanta.backend.counterpart;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Works out deadlines that are written as a period ("innerhalb von 14 Tagen", "by Friday", "bis Ende September").
 * They count from the document's date, because the day a letter arrived is not known. Public holidays are ignored.
 */
final class Periods {

    private static final Map<String, Integer> NUMBERS = Map.ofEntries(
            Map.entry("einem", 1), Map.entry("einer", 1), Map.entry("eines", 1), Map.entry("one", 1), Map.entry("a", 1),
            Map.entry("zwei", 2), Map.entry("two", 2), Map.entry("drei", 3), Map.entry("three", 3),
            Map.entry("vier", 4), Map.entry("four", 4), Map.entry("fünf", 5), Map.entry("five", 5),
            Map.entry("sechs", 6), Map.entry("six", 6), Map.entry("sieben", 7), Map.entry("seven", 7),
            Map.entry("acht", 8), Map.entry("eight", 8), Map.entry("zehn", 10), Map.entry("ten", 10),
            Map.entry("vierzehn", 14), Map.entry("fourteen", 14));

    private static final String COUNT = "(\\d{1,3}|" + String.join("|", NUMBERS.keySet()) + ")";
    private static final String UNIT = "(werktag|arbeitstag|tag|woche|monat|(?:working|business)\\s+day|day|week|month)";

    /** "last/past" in between means a period that is over, so nothing but the number may follow the preposition. */
    private static final Pattern WITHIN = Pattern.compile("(?<!\\p{L})(?:innerhalb(?:\\s+von)?|binnen|within|in(?:\\s+den\\s+nächsten|\\s+the\\s+next)?)"
            + "\\s+(?:the\\s+next\\s+|der\\s+nächsten\\s+)?" + COUNT + "(?:\\s*\\([\\p{L}\\d]+\\))?\\s+" + UNIT + "(?:en|e|n|s)?(?!\\p{L})");

    /** Payment terms: "14 Tage netto", "30 days from the invoice date". */
    private static final Pattern TERM = Pattern.compile("(?<![\\p{L}\\d])" + COUNT + "\\s+" + UNIT + "(?:en|e|n|s)?\\s+"
            + "(?:netto|net|nach\\s+(?:erhalt|zugang|zustellung|rechnung)|ab\\s+(?:erhalt|zugang|rechnung)|after|from)");

    private static final List<List<String>> WEEKDAYS = List.of(List.of("montag", "monday"), List.of("dienstag", "tuesday"),
            List.of("mittwoch", "wednesday"), List.of("donnerstag", "thursday"), List.of("freitag", "friday"),
            List.of("samstag", "sonnabend", "saturday"), List.of("sonntag", "sunday"));
    private static final Pattern BY_WEEKDAY = Pattern.compile("(?<!\\p{L})(?:bis|by|until|spätestens(?:\\s+am)?|no later than)\\s+"
            + "(?:zum\\s+|spätestens\\s+)?(?:(?:kommenden|nächsten|next|this|diesen)\\s+)?(\\p{L}+tag|mittwoch|sonnabend|\\p{L}+day)(?!\\p{L})");

    private static final Pattern END_OF = Pattern.compile("(?<!\\p{L})(?:bis|by|until|before)\\s+(?:spätestens\\s+)?(?:zum\\s+|the\\s+)?"
            + "(?:ende|end)\\s+(?:(?:des|of|the|this|dieses)\\s+)*(monats|month|\\p{L}+)(?:\\s+(\\d{4}))?(?!\\p{L})");

    private Periods() {
    }

    static Optional<LocalDate> resolve(String quote, LocalDate from) {
        if (quote == null || from == null) {
            return Optional.empty();
        }
        String text = quote.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        for (Pattern pattern : List.of(WITHIN, TERM)) {
            Matcher m = pattern.matcher(text);
            if (m.find()) {
                Integer named = NUMBERS.get(m.group(1));
                int count = named != null ? named : Integer.parseInt(m.group(1));
                return count == 0 ? Optional.empty() : Optional.of(add(from, count, m.group(2)));
            }
        }
        Matcher end = END_OF.matcher(text);
        if (end.find()) {
            return endOf(end.group(1), end.group(2), from);
        }
        Matcher weekday = BY_WEEKDAY.matcher(text);
        if (weekday.find()) {
            for (int i = 0; i < WEEKDAYS.size(); i++) {
                if (WEEKDAYS.get(i).contains(weekday.group(1))) {
                    return Optional.of(from.with(TemporalAdjusters.next(DayOfWeek.of(i + 1))));
                }
            }
        }
        return Optional.empty();
    }

    private static LocalDate add(LocalDate from, int count, String unit) {
        return switch (unit) {
            case "tag", "day" -> from.plusDays(count);
            case "woche", "week" -> from.plusWeeks(count);
            case "monat", "month" -> from.plusMonths(count);
            default -> workingDays(from, count);
        };
    }

    private static LocalDate workingDays(LocalDate from, int count) {
        LocalDate day = from;
        for (int left = count; left > 0; ) {
            day = day.plusDays(1);
            if (day.getDayOfWeek().getValue() < DayOfWeek.SATURDAY.getValue()) {
                left--;
            }
        }
        return day;
    }

    private static Optional<LocalDate> endOf(String month, String year, LocalDate from) {
        if (month.equals("monats") || month.equals("month")) {
            return Optional.of(from.with(TemporalAdjusters.lastDayOfMonth()));
        }
        int number = DueDates.monthNumber(month);
        if (number == 0) {
            return Optional.empty();
        }
        if (year != null) {
            return Optional.of(YearMonth.of(Integer.parseInt(year), number).atEndOfMonth());
        }
        LocalDate thisYear = YearMonth.of(from.getYear(), number).atEndOfMonth();
        return Optional.of(thisYear.isBefore(from) ? YearMonth.of(from.getYear() + 1, number).atEndOfMonth() : thisYear);
    }
}
