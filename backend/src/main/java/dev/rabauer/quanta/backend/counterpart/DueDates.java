package dev.rabauer.quanta.backend.counterpart;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks the due date a model reports against the words it quotes. Models like to fill in the date of the letter when
 * a sentence has no date; a date counts only if its day and month are written in the quote (German or English).
 */
public final class DueDates {

    private static final Pattern ISO = Pattern.compile("(?<!\\d)(\\d{4})-(\\d{2})-(\\d{2})(?!\\d)");
    private static final Pattern NUMERIC =
            Pattern.compile("(?<![\\d.,])(\\d{1,2})\\.\\s?(\\d{1,2})\\.(?:\\s?(\\d{4}|\\d{2})(?![\\d.,]*\\d))?");
    private static final String MONTH = "(jan|feb|mär|maer|mar|apr|mai|may|jun|jul|aug|sep|okt|oct|nov|dez|dec)\\p{L}*\\.?";
    private static final Pattern DAY_MONTH = Pattern.compile(
            "(?<!\\d)(\\d{1,2})(?:\\.|st|nd|rd|th)?\\s+(?:of\\s+)?" + MONTH + "(?:,?\\s+(\\d{4}))?");
    private static final Pattern MONTH_DAY = Pattern.compile(
            "(?<!\\p{L})" + MONTH + "\\s+(\\d{1,2})(?:st|nd|rd|th)?(?!\\d)(?:,?\\s+(\\d{4}))?");

    /** A date as written; the year is often left out. */
    private record Mention(Integer year, int month, int day) {
    }

    private DueDates() {
    }

    /**
     * The due date, or empty if the quote does not contain it. A year in the quote must match. If the quote has none,
     * the year is worked out here instead of trusting the model: the first such day on or after the document's date.
     */
    public static Optional<LocalDate> verify(String reported, String quote, LocalDate documentDate) {
        LocalDate date;
        try {
            date = LocalDate.parse(reported == null ? "" : reported.strip());
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
        boolean yearMissing = false;
        for (Mention m : mentions(quote)) {
            if (m.month() != date.getMonthValue() || m.day() != date.getDayOfMonth()) {
                continue;
            }
            if (m.year() == null) {
                yearMissing = true;
            } else if (m.year() == date.getYear()) {
                return Optional.of(date);
            }
        }
        if (!yearMissing) {
            return Optional.empty();
        }
        return documentDate == null ? Optional.of(date) : firstOnOrAfter(documentDate, date.getMonthValue(), date.getDayOfMonth());
    }

    private static Optional<LocalDate> firstOnOrAfter(LocalDate start, int month, int day) {
        for (int year = start.getYear(); year <= start.getYear() + 4; year++) { // + 4: 29 February
            try {
                LocalDate candidate = LocalDate.of(year, month, day);
                if (!candidate.isBefore(start)) {
                    return Optional.of(candidate);
                }
            } catch (DateTimeException e) {
                // not a day of that year
            }
        }
        return Optional.empty();
    }

    private static List<Mention> mentions(String quote) {
        List<Mention> found = new ArrayList<>();
        if (quote == null) {
            return found;
        }
        String text = quote.toLowerCase(java.util.Locale.ROOT);
        for (Matcher m = ISO.matcher(text); m.find(); ) {
            found.add(new Mention(Integer.valueOf(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3))));
        }
        for (Matcher m = NUMERIC.matcher(text); m.find(); ) {
            Integer year = m.group(3) == null ? null : Integer.valueOf(m.group(3));
            found.add(new Mention(year != null && year < 100 ? Integer.valueOf(2000 + year) : year,
                    Integer.parseInt(m.group(2)), Integer.parseInt(m.group(1))));
        }
        for (Matcher m = DAY_MONTH.matcher(text); m.find(); ) {
            found.add(new Mention(m.group(3) == null ? null : Integer.valueOf(m.group(3)), month(m.group(2)), Integer.parseInt(m.group(1))));
        }
        for (Matcher m = MONTH_DAY.matcher(text); m.find(); ) {
            found.add(new Mention(m.group(3) == null ? null : Integer.valueOf(m.group(3)), month(m.group(1)), Integer.parseInt(m.group(2))));
        }
        return found;
    }

    private static int month(String name) {
        return switch (name) {
            case "jan" -> 1;
            case "feb" -> 2;
            case "mär", "maer", "mar" -> 3;
            case "apr" -> 4;
            case "mai", "may" -> 5;
            case "jun" -> 6;
            case "jul" -> 7;
            case "aug" -> 8;
            case "sep" -> 9;
            case "okt", "oct" -> 10;
            case "nov" -> 11;
            default -> 12;
        };
    }
}
