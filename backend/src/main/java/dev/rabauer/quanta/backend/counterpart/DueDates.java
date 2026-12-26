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

    private static final Pattern MONTH_WORD = Pattern.compile("(jan|feb|mär|maer|mar|apr|mai|may|jun|jul|aug|sep|okt|oct|nov|dez|dec)"
            + "(?:uar|uary|ruar|ruary|z|ch|il|i|e|y|ust|tember|ober|ember)?");

    /** A due date; {@code calculated} if the quote names a period and the date was worked out from it. */
    public record Due(LocalDate date, boolean calculated) {
    }

    /** A date as written; the year is often left out. */
    private record Mention(Integer year, int month, int day, int start) {
    }

    private static final int MAX_DAYS_WITHOUT_YEAR = 300;

    /** What stands before a date that is a deadline. */
    private static final Pattern UNTIL = Pattern.compile("(?<!\\p{L})(?:bis|spätestens|by|until|no later than|before|due|fällig)"
            + "(?:\\s+(?:zum|spätestens|am|on|the|the end of|\\p{L}+(?:tag|day)|mittwoch|mo|di|mi|do|fr|sa|so)\\b[.,]?)*[\\s,]*$");

    private DueDates() {
    }

    /** The deadline a sentence states ("bis zum 15.09.", "within 14 days"), if it is not before the document's date. */
    static Optional<Due> deadline(String sentence, LocalDate documentDate) {
        if (documentDate == null) {
            return Optional.empty();
        }
        String text = sentence.toLowerCase(java.util.Locale.ROOT);
        for (Mention m : mentions(sentence)) {
            if (!UNTIL.matcher(text.substring(0, m.start())).find()) {
                continue;
            }
            try {
                Optional<LocalDate> date = m.year() == null ? firstOnOrAfter(documentDate, m.month(), m.day())
                        : Optional.of(LocalDate.of(m.year(), m.month(), m.day()));
                // "it fell due on 17 June", written on 1 July, does not mean next year
                boolean plausible = date.isPresent() && !date.get().isBefore(documentDate)
                        && (m.year() != null || date.get().isBefore(documentDate.plusDays(MAX_DAYS_WITHOUT_YEAR)));
                if (plausible) {
                    return date.map(d -> new Due(d, false));
                }
            } catch (DateTimeException e) {
                // no such day
            }
        }
        return mentions(sentence).isEmpty() ? Periods.resolve(sentence, documentDate).map(d -> new Due(d, true)) : Optional.empty();
    }

    /** The written date if there is one that matches, otherwise the end of a period the quote names. */
    public static Optional<Due> resolve(String reported, String quote, LocalDate documentDate) {
        Optional<LocalDate> written = verify(reported, quote, documentDate);
        if (written.isPresent()) {
            return written.map(d -> new Due(d, false));
        }
        return mentions(quote).isEmpty()
                ? Periods.resolve(quote, documentDate).map(d -> new Due(d, true)) : Optional.empty();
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

    /** The first complete date in a text. */
    static Optional<LocalDate> first(String text) {
        for (Mention m : mentions(text)) {
            try {
                if (m.year() != null) {
                    return Optional.of(LocalDate.of(m.year(), m.month(), m.day()));
                }
            } catch (DateTimeException e) {
                // no such day
            }
        }
        return Optional.empty();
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
            found.add(new Mention(Integer.valueOf(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)), m.start()));
        }
        for (Matcher m = NUMERIC.matcher(text); m.find(); ) {
            Integer year = m.group(3) == null ? null : Integer.valueOf(m.group(3));
            found.add(new Mention(year != null && year < 100 ? Integer.valueOf(2000 + year) : year,
                    Integer.parseInt(m.group(2)), Integer.parseInt(m.group(1)), m.start()));
        }
        for (Matcher m = DAY_MONTH.matcher(text); m.find(); ) {
            found.add(new Mention(m.group(3) == null ? null : Integer.valueOf(m.group(3)), month(m.group(2)), Integer.parseInt(m.group(1)), m.start()));
        }
        for (Matcher m = MONTH_DAY.matcher(text); m.find(); ) {
            found.add(new Mention(m.group(3) == null ? null : Integer.valueOf(m.group(3)), month(m.group(1)), Integer.parseInt(m.group(2)), m.start()));
        }
        return found;
    }

    /** 1 to 12, or 0 if the word is not a German or English month. */
    static int monthNumber(String word) {
        Matcher m = MONTH_WORD.matcher(word);
        return m.matches() ? month(m.group(1)) : 0;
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
