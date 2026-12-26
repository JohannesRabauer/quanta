package dev.rabauer.quanta.backend.counterpart;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/** The sentences and table lines of a document, to find the one that proves a value. */
final class Clauses {

    /** "Kündigungsfrist:  4 Wochen", "| Laufzeit | 24 Monate |": a line that stands for itself. */
    private static final Pattern TABLE_LINE = Pattern.compile("^\\s*\\|?\\s*\\p{L}[^:|]{2,60}?(?::\\s+\\S.{0,45}|\\s*\\.{3,}.*|\\s*\\|.*|\\s{3,}\\S.*)$");
    /** The first column is empty: this belongs to the line above. */
    private static final Pattern TABLE_CONTINUED = Pattern.compile("^(?:\\s{2,}\\|| *\\|\\s*\\|)\\s*\\S.*$");
    private static final Pattern NEW_BLOCK = Pattern.compile("^\\s*(?:$|[-=_*#]{3,}\\s*$|[-*•] |§|\\(?\\d{1,2}(?:\\.\\d{1,2})*[.)]?\\s+\\p{Lu})");
    private static final Pattern SENTENCE_END = Pattern.compile("(?<=[^\\d\\s][.!?]|\\d{4}[.!?])\\s+(?=[\\p{Lu}\"„“])");
    private static final int MAX_CHARS = 700;

    private final List<String> clauses = new ArrayList<>();

    Clauses(String text) {
        StringBuilder prose = new StringBuilder();
        for (String line : text.split("\\R", -1)) {
            boolean continued = !clauses.isEmpty() && prose.isEmpty() && TABLE_CONTINUED.matcher(line).matches();
            if (continued) {
                clauses.add(clauses.removeLast() + "\n" + line);
            } else if (TABLE_LINE.matcher(line).matches()) {
                endOf(prose);
                clauses.add(line.strip());
            } else {
                if (NEW_BLOCK.matcher(line).find()) {
                    endOf(prose);
                }
                prose.append(line).append('\n');
            }
        }
        endOf(prose);
    }

    private void endOf(StringBuilder prose) {
        for (String sentence : SENTENCE_END.split(prose)) {
            if (!sentence.isBlank()) {
                clauses.add(sentence.strip());
            }
        }
        prose.setLength(0);
    }

    /**
     * The first clause that is about the subject and passes the test; one that also speaks of an exception only if
     * there is no other. If no clause does, two in a row may do so together ("Der Austritt ist zu erklären. Er ist nur
     * mit einer Frist von drei Monaten zulässig.").
     */
    Optional<String> find(Pattern subject, Pattern never, Pattern exception, Predicate<String> holds) {
        List<String> pairs = IntStream.range(1, clauses.size()).mapToObj(i -> clauses.get(i - 1) + "\n" + clauses.get(i)).toList();
        return first(clauses, subject, never, exception, holds).or(() -> first(pairs, subject, never, exception, holds));
    }

    /** What follows a clause, or an empty text. */
    String after(String clause) {
        for (int i = 0; i < clauses.size() - 1; i++) {
            if (clause.endsWith(clauses.get(i))) {
                return clauses.get(i + 1);
            }
        }
        return "";
    }

    private static Optional<String> first(List<String> texts, Pattern subject, Pattern never, Pattern exception, Predicate<String> holds) {
        List<String> fitting = texts.stream().filter(c -> c.length() <= MAX_CHARS)
                .filter(c -> subject.matcher(flat(c)).find() && !never.matcher(flat(c)).find() && holds.test(flat(c))).toList();
        return fitting.stream().filter(c -> !exception.matcher(flat(c)).find()).findFirst().or(() -> fitting.stream().findFirst());
    }

    private static String flat(String clause) {
        return clause.replaceAll("\\s+", " ");
    }
}
