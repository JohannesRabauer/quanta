package dev.rabauer.quanta.backend.counterpart;

import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/** Picks invoice, booking and file numbers out of what a model calls a reference ("Rechnung 2026-031, 1.480 EUR"). */
final class FileNumbers {

    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}|\\d{1,2}[./]\\d{1,2}[./]\\d{2,4}");
    private static final Pattern AMOUNT_OR_SMALL_NUMBER = Pattern.compile("\\d{1,5}|\\d+[.,][\\d.,]*");
    private static final Pattern EDGES = Pattern.compile("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{N}]+$");

    private FileNumbers() {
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
