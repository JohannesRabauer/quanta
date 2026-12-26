package dev.rabauer.quanta.backend.counterpart;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Finds the sentences of a document that name a deadline still to come. Reading a whole letter, a small model overlooks
 * passive promises ("Der Betrag wird bis Ende März überwiesen"); asked about one sentence, it judges them well.
 */
final class DeadlineSentences {

    /** Blank lines and list items separate; so does a full stop, unless it belongs to a number ("31. März"). */
    private static final Pattern BREAK = Pattern.compile("\\R\\s*\\R|\\R(?=\\s*[-*•] )|(?<=[^\\d\\s][.!?])\\s+(?=[\\p{Lu}\"„“])");
    private static final int MAX_CHARS = 500;
    /** Dates that bind nobody: how long an offer or a price holds, rights of withdrawal, and spans ("vom 11. bis 25. Juli"). */
    private static final Pattern NO_DUTY = Pattern.compile("gültig|gelten|gilt |rabatt|widerruf|frühbucher|\\bvalid\\b|discount|early.bird"
            + "|right of withdrawal|withdraw from|\\bvom \\d[^!?]{0,20}? bis |\\bfrom \\d[^.!?]{0,20} (?:to|until) ", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    record Found(String sentence, DueDates.Due due) {
    }

    private DeadlineSentences() {
    }

    static List<Found> in(String text, LocalDate documentDate) {
        List<Found> found = new ArrayList<>();
        String body = MailHeader.parse(text).isPresent() ? text.replaceFirst("(?s)^.*?\\R\\s*\\R", "") : text;
        for (String part : BREAK.split(body)) {
            String sentence = part.strip();
            if (sentence.length() < QuoteFinder.MIN_QUOTE_CHARS || sentence.length() > MAX_CHARS
                    || NO_DUTY.matcher(sentence).find()) {
                continue;
            }
            Optional<DueDates.Due> due = DueDates.deadline(sentence, documentDate);
            due.ifPresent(d -> found.add(new Found(sentence, d)));
        }
        return found;
    }
}
