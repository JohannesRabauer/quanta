package dev.rabauer.quanta.backend.counterpart;

import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/** Picks invoice, booking and file numbers out of what a model calls a reference ("Rechnung 2026-031, 1.480 EUR"). */
final class FileNumbers {

    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}|\\d{1,2}[./]\\d{1,2}[./]\\d{2,4}");
    private static final Pattern AMOUNT_OR_SMALL_NUMBER = Pattern.compile("\\d{1,5}|\\d+[.,][\\d.,]*");
    private static final Pattern EDGES = Pattern.compile("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{N}]+$");

    /** Numbers that stay the same for every matter with an organisation, or have nothing to do with it. */
    private static final Pattern GENERAL = Pattern.compile("(?<!\\p{L})(?:kunden|mitglied|versicherten|customer|client|member|konto|account"
            + "|iban|telefon|phone|tel\\.|fax|mobil|hrb|ust|vat|steuer-?id|steuernummer)[^\\n]{0,25}$");

    /** What a number of the matter itself is introduced with, up to the end of the line. */
    private static final Pattern LABEL = Pattern.compile("(?<!\\p{L})(?:vertrag|rechnung|ticket|buchung|vorgang|akte|schaden|auftrag"
            + "|bestell|antrag|angebot|zeichen|unser zeichen|contract|invoice|booking|claim|order|case|file|reference|ref\\.)([^\\n]{0,60})",
            Pattern.CASE_INSENSITIVE);

    private FileNumbers() {
    }

    /** Numbers the text itself introduces as an invoice, contract, claim and so on. */
    static List<String> labelled(String text) {
        return LABEL.matcher(text).results().flatMap(m -> in(m.group(1)).stream().limit(1))
                .filter(number -> namesAMatter(text, number)).distinct().toList();
    }

    /** Whether the number is in the text, and at least once without being called a customer number or the like. */
    static boolean namesAMatter(String text, String number) {
        String lower = text.toLowerCase(java.util.Locale.ROOT);
        String wanted = number.toLowerCase(java.util.Locale.ROOT);
        for (int at = lower.indexOf(wanted); at >= 0; at = lower.indexOf(wanted, at + 1)) {
            if (!GENERAL.matcher(lower.substring(Math.max(0, at - 60), at)).find()) {
                return true;
            }
        }
        return false;
    }

    /** Words of at least five characters with a digit that are no date, amount, post code or year. */
    static List<String> in(String reference) {
        if (reference == null) {
            return List.of();
        }
        return Arrays.stream(reference.split("\\s+"))
                .map(word -> EDGES.matcher(word).replaceAll(""))
                .filter(word -> word.length() >= 5 && word.chars().anyMatch(Character::isDigit))
                .filter(word -> !DATE.matcher(word).matches() && !AMOUNT_OR_SMALL_NUMBER.matcher(word).matches())
                .toList();
    }
}
