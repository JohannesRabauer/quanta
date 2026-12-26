package dev.rabauer.quanta.backend.counterpart;

import dev.rabauer.quanta.backend.counterpart.CounterpartViews.AnswerPoint;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.AnswerView;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.CaseCheckView;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.ChangedStory;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.DocumentView;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.NoteView;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.Passage;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.QuestionView;
import dev.rabauer.quanta.backend.extraction.Extraction;
import dev.rabauer.quanta.backend.extraction.ExtractionRepository;
import dev.rabauer.quanta.backend.services.Chunker;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Answers questions about one case and checks what the other side left open. Every result carries a proven passage. */
@ApplicationScoped
public class CaseInsightService {

    private static final int MAX_QUESTIONS = 8;
    private static final int MAX_POINTS = 4;
    private static final int MIN_QUESTION_CHARS = 12;
    /** Below this an excerpt says too little to be worth its place. */
    private static final int MIN_EXCERPT_CHARS = 300;
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\d]{4,}");
    private static final Pattern SENTENCE_END = Pattern.compile("(?<=[.!?:])\\s+|\\R\\s*\\R|\\R(?=\\s*(?:[-*•]|\\d+[.)]) )");
    /** Questions nobody expects an answer to. */
    private static final Pattern POLITE = Pattern.compile("wie geht es|how are you|noch fragen|any (?:further )?questions", Pattern.CASE_INSENSITIVE);

    @Inject
    CounterpartRepository repository;

    @Inject
    ExtractionRepository extractions;

    @Inject
    CaseAssistant assistant;

    @Inject
    CounterpartService counterpart;

    @ConfigProperty(name = "quanta.counterpart.max-chars", defaultValue = "9000")
    int maxChars;

    /** One letter or note of the record; {@code path} is null for a note. */
    record Item(String path, LocalDate date, boolean mine, String text) {
    }

    /** Empty if there is no such case. */
    public Optional<AnswerView> ask(long caseId, String question) {
        return record(caseId).map(items -> {
            List<Item> chosen = choose(items, question, budget());
            CaseAssistant.Reply reply = assistant.answer(counterpart.names().stream().findFirst().orElse("the user"),
                    render(chosen, budget()), question);
            List<AnswerPoint> points = new ArrayList<>();
            for (CaseAssistant.Point p : nullToEmpty(reply == null ? null : reply.points())) {
                if (p != null && p.statement() != null && points.size() < MAX_POINTS) {
                    find(items, p.quote()).filter(q -> points.stream().noneMatch(o -> q.quote().contains(o.source().quote()) || o.source().quote().contains(q.quote())))
                            .ifPresent(q -> points.add(new AnswerPoint(p.statement().strip(), q)));
                }
            }
            return new AnswerView(question, points, items.size() - chosen.size());
        });
    }

    /** Which of the user's questions are still open, and where the other side changed its story. */
    public Optional<CaseCheckView> check(long caseId) {
        return record(caseId).map(items -> new CaseCheckView(questions(items), changes(items)));
    }

    private List<QuestionView> questions(List<Item> items) {
        List<QuestionView> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Item letter : items.reversed()) { // the latest questions matter most
            if (!letter.mine() || letter.path() == null) {
                continue;
            }
            for (String question : questionsIn(letter.text())) {
                Optional<Passage> asked = find(List.of(letter), question);
                if (asked.isEmpty() || result.size() == MAX_QUESTIONS || !seen.add(question.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                List<Item> later = items.stream().filter(i -> !i.mine() && i.path() != null && isAfter(i, letter)).toList();
                result.add(judge(asked.get(), question, later));
            }
        }
        return result;
    }

    private QuestionView judge(Passage asked, String question, List<Item> later) {
        if (later.isEmpty()) {
            return new QuestionView(asked, null, false);
        }
        CaseAssistant.QuestionCheck check = assistant.answered(question, render(choose(later, question, budget()), budget()));
        if (check == null || check.verdict() != CaseAssistant.Verdict.ANSWERED) {
            return new QuestionView(asked, null, false);
        }
        Optional<Passage> answer = find(later, check.quote());
        if (answer.isEmpty()) {
            return new QuestionView(asked, null, true);
        }
        CaseAssistant.AnswerCheck second = assistant.answers(question, answer.get().quote());
        boolean given = second != null && second.verdict() == CaseAssistant.Verdict.ANSWERED;
        return new QuestionView(asked, given ? answer.get() : null, false);
    }

    private List<ChangedStory> changes(List<Item> items) {
        List<Item> theirs = items.stream().filter(i -> !i.mine() && i.path() != null).toList();
        if (theirs.size() < 2) {
            return List.of();
        }
        CaseAssistant.Changes found = assistant.changes(render(choose(theirs, "", budget()), budget()));
        List<ChangedStory> result = new ArrayList<>();
        for (CaseAssistant.Change c : nullToEmpty(found == null ? null : found.changes())) {
            Optional<Passage> earlier = c == null ? Optional.empty() : find(theirs, c.earlierQuote());
            Optional<Passage> later = c == null ? Optional.empty() : find(theirs.reversed(), c.laterQuote());
            if (earlier.isEmpty() || later.isEmpty() || earlier.get().path().equals(later.get().path())) {
                continue;
            }
            Passage a = earlier.get(), b = later.get();
            if (a.date() != null && b.date() != null && a.date().isAfter(b.date())) {
                Passage swap = a;
                a = b;
                b = swap;
            }
            CaseAssistant.FitCheck fit = assistant.fits(a.quote(), b.quote());
            if (fit != null && fit.answer() == CaseAssistant.Fit.CONTRADICTION) {
                result.add(new ChangedStory(c.topic() == null ? "" : c.topic().strip(), a, b));
            }
        }
        return result;
    }

    /** Sentences of a letter that end in a question mark, without the mail it answers. */
    static List<String> questionsIn(String text) {
        List<String> result = new ArrayList<>();
        for (String part : SENTENCE_END.split(body(text))) {
            String sentence = part.replaceFirst("^\\s*(?:[-*•]|\\d+[.)])\\s+", "").strip();
            if (sentence.endsWith("?") && sentence.length() >= MIN_QUESTION_CHARS && !POLITE.matcher(sentence).find()) {
                result.add(sentence);
            }
        }
        return result;
    }

    private static String body(String text) {
        return MailHeader.parse(text).isPresent() ? text.replaceFirst("(?s)^.*?\\R\\s*\\R", "") : text;
    }

    private static boolean isAfter(Item item, Item letter) {
        return item.date() != null && letter.date() != null && !item.date().isBefore(letter.date());
    }

    // ---------------------------------------------------------------- the record as text

    /** The model's context has to hold this, the instructions and the answer. */
    private int budget() {
        return maxChars * 3 / 2;
    }

    private Optional<List<Item>> record(long caseId) {
        if (repository.findCase(caseId) == null) {
            return Optional.empty();
        }
        List<Item> items = new ArrayList<>();
        for (DocumentView d : repository.documentsOf(caseId)) {
            Extraction extraction = extractions.findById(d.path());
            if (extraction != null && extraction.text != null) {
                String text = MailHeader.ownWords(Chunker.stripPageMarkers(extraction.text).strip());
                items.add(new Item(d.path(), d.date(), d.writtenByMe(), text));
            }
        }
        for (NoteView n : repository.notesOf(caseId)) {
            items.add(new Item(null, n.date(), true, n.text()));
        }
        items.sort(Comparator.comparing(Item::date, Comparator.nullsLast(Comparator.naturalOrder())));
        return Optional.of(items);
    }

    /** What fits, in the order of the record: first what shares words with the question, then the newest. */
    static List<Item> choose(List<Item> items, String question, int budget) {
        Set<String> wanted = words(question);
        List<Item> newestFirst = new ArrayList<>(items.reversed());
        newestFirst.sort(Comparator.comparingInt((Item i) -> {
            Set<String> common = words(i.text());
            common.retainAll(wanted);
            return -common.size();
        }));
        Set<Item> chosen = new HashSet<>();
        int left = budget;
        for (Item i : newestFirst) {
            if (chosen.isEmpty() || left >= Math.min(i.text().length(), MIN_EXCERPT_CHARS)) {
                chosen.add(i);
                left -= Math.min(i.text().length(), Math.max(left / 2, MIN_EXCERPT_CHARS));
            }
        }
        return items.stream().filter(chosen::contains).toList();
    }

    private static Set<String> words(String text) {
        return WORD.matcher(text.toLowerCase(Locale.ROOT)).results().map(r -> r.group()).collect(Collectors.toCollection(HashSet::new));
    }

    /** Every item gets the same room; what short ones do not need goes to the long ones. */
    static String render(List<Item> items, int budget) {
        int room = budget, waiting = items.size(), limit = budget;
        for (int length : items.stream().mapToInt(i -> i.text().length()).sorted().toArray()) {
            limit = room / waiting--;
            if (length > limit) {
                break;
            }
            room -= length;
            limit = budget;
        }
        int cut = limit;
        return items.stream().map(i -> "--- %s, %s%s:\n%s".formatted(i.date() == null ? "no date" : i.date(),
                        i.mine() ? "written by me" : "written by them", i.path() == null ? " (my note)" : "",
                        i.text().length() > cut ? i.text().substring(0, cut) + " […]" : i.text()))
                .collect(Collectors.joining("\n\n"));
    }

    private static Optional<Passage> find(Collection<Item> items, String quote) {
        for (Item i : items) {
            Optional<QuoteFinder.Span> span = QuoteFinder.find(i.text(), quote);
            if (span.isPresent()) {
                return Optional.of(new Passage(i.path(), i.date(), i.mine(), i.text().substring(span.get().start(), span.get().end())));
            }
        }
        return Optional.empty();
    }

    private static <T> List<T> nullToEmpty(List<T> list) {
        return list == null ? List.of() : list;
    }
}
