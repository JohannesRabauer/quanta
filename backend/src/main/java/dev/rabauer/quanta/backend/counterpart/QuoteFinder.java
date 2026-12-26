package dev.rabauer.quanta.backend.counterpart;

import java.util.Optional;

/**
 * Finds a quote in the text it was taken from. White space, letter case and Markdown marks may differ, because models
 * tidy those up when copying; every other character must match, so an invented or altered quote is not found.
 */
public final class QuoteFinder {

    /** Shorter quotes ("bis zum") prove nothing. */
    static final int MIN_QUOTE_CHARS = 8;

    /** Position in the original text, end exclusive. */
    public record Span(int start, int end) {
    }

    /** Comparable characters of a text, and where each of them stood in the original. */
    private record Folded(String chars, int[] positions) {
    }

    private QuoteFinder() {
    }

    public static Optional<Span> find(String text, String quote) {
        if (text == null || quote == null) {
            return Optional.empty();
        }
        String wanted = trim(fold(quote).chars());
        if (wanted.length() < MIN_QUOTE_CHARS) {
            return Optional.empty();
        }
        Folded source = fold(text);
        int at = source.chars().indexOf(wanted);
        if (at < 0) {
            return Optional.empty();
        }
        int[] positions = source.positions();
        return Optional.of(new Span(positions[at], positions[at + wanted.length() - 1] + 1));
    }

    private static Folded fold(String text) {
        StringBuilder chars = new StringBuilder(text.length());
        int[] positions = new int[text.length()];
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '*' || c == '_' || c == '#' || c == '|') {
                continue;
            }
            boolean space = Character.isWhitespace(c) || c == '\u00a0';
            if (space && (chars.isEmpty() || chars.charAt(chars.length() - 1) == ' ')) {
                continue;
            }
            positions[chars.length()] = i;
            chars.append(space ? ' ' : Character.toLowerCase(c));
        }
        return new Folded(chars.toString(), positions);
    }

    /** Models often add or drop a final full stop or quotation marks. */
    private static String trim(String folded) {
        String drop = " .\"'„“”»«…";
        int from = 0;
        int to = folded.length();
        while (from < to && drop.indexOf(folded.charAt(from)) >= 0) {
            from++;
        }
        while (to > from && drop.indexOf(folded.charAt(to - 1)) >= 0) {
            to--;
        }
        return folded.substring(from, to);
    }
}
