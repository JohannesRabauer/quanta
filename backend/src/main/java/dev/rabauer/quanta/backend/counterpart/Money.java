package dev.rabauer.quanta.backend.counterpart;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The amount a quote is about: the largest one, because totals come with their parts ("plus 5,00 EUR, in total ..."). */
public record Money(BigDecimal amount, String currency) {

    private static final Map<String, String> SYMBOLS = Map.of("€", "EUR", "EURO", "EUR", "$", "USD", "£", "GBP");
    private static final String CURRENCY = "(EUR|EURO|Euro|CHF|USD|GBP|€|\\$|£)";
    private static final String NUMBER = "(\\d{1,3}(?:[.,' ]\\d{3})+(?:[.,]\\d{2})?|\\d+(?:[.,]\\d{2})?)(?![\\d])";
    private static final Pattern AFTER = Pattern.compile("(?<![\\d.,])" + NUMBER + "(?:,-+)?\\s?" + CURRENCY + "(?!\\p{L})");
    private static final Pattern BEFORE = Pattern.compile("(?<!\\p{L})" + CURRENCY + "\\s?" + NUMBER);

    public static Optional<Money> in(String quote) {
        Money best = null;
        if (quote != null) {
            for (Matcher m = AFTER.matcher(quote); m.find(); ) {
                best = larger(best, m.group(1), m.group(2));
            }
            for (Matcher m = BEFORE.matcher(quote); best == null && m.find(); ) {
                best = larger(null, m.group(2), m.group(1));
            }
        }
        return Optional.ofNullable(best);
    }

    private static Money larger(Money best, String number, String currency) {
        String digits = number.replaceAll("\\D", "");
        boolean cents = number.matches(".*[.,]\\d{2}");
        BigDecimal amount = new BigDecimal(digits).movePointLeft(cents ? 2 : 0).setScale(2);
        String code = SYMBOLS.getOrDefault(currency.toUpperCase(java.util.Locale.ROOT), currency);
        return best == null || amount.compareTo(best.amount()) > 0 ? new Money(amount, code) : best;
    }
}
