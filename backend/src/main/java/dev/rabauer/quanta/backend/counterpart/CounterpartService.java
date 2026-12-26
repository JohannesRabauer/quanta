package dev.rabauer.quanta.backend.counterpart;

import dev.rabauer.quanta.backend.counterpart.CounterpartAnalyst.Actor;
import dev.rabauer.quanta.backend.counterpart.CounterpartAnalyst.Answer;
import dev.rabauer.quanta.backend.counterpart.CounterpartAnalyst.Comparison;
import dev.rabauer.quanta.backend.counterpart.CounterpartAnalyst.Decision;
import dev.rabauer.quanta.backend.counterpart.CounterpartAnalyst.Judgement;
import dev.rabauer.quanta.backend.counterpart.CounterpartAnalyst.Obligations;
import dev.rabauer.quanta.backend.counterpart.CounterpartAnalyst.FoundObligation;
import dev.rabauer.quanta.backend.counterpart.CounterpartAnalyst.Sorting;
import dev.rabauer.quanta.backend.counterpart.CounterpartRepository.Analysed;
import dev.rabauer.quanta.backend.counterpart.CounterpartRepository.Candidate;
import dev.rabauer.quanta.backend.counterpart.CounterpartRepository.Known;
import dev.rabauer.quanta.backend.counterpart.CounterpartRepository.NewObligation;
import dev.rabauer.quanta.backend.counterpart.CounterpartRepository.Source;
import dev.rabauer.quanta.backend.counterpart.CounterpartRepository.Target;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.RunResult;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.StatusView;
import dev.rabauer.quanta.backend.extraction.Extraction;
import dev.rabauer.quanta.backend.extraction.ExtractionRepository;
import dev.rabauer.quanta.backend.extraction.ExtractionRunFinished;
import dev.rabauer.quanta.backend.inbox.Inbox;
import dev.rabauer.quanta.backend.services.Chunker;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Third stage after extraction and indexing: sorts every extracted document into a case and collects dated
 * obligations as suggestions. Documents are taken in date order, because each one is compared with the cases that
 * exist by then.
 */
@ApplicationScoped
public class CounterpartService {

    private static final Logger LOG = Logger.getLogger(CounterpartService.class);

    /** Bump when prompt or checks change: every document is analysed again (the user's decisions are kept). */
    static final int ANALYSIS_VERSION = 4;

    /** After this many failures in a row the model is probably down; the rest waits for the next run. */
    static final int MAX_FAILURES_IN_A_ROW = 3;

    private static final int MAX_REFERENCES = 5;

    private static final Pattern READER_RECEIVES = Pattern.compile(
            "\\b(?:Sie|du) (?:erhalten|erhältst|bekommen|bekommst)\\b|\\b(?:erhalten|erhältst|bekommen|bekommst) (?:Sie|du)\\b"
                    + "|\\byou(?:['’]ll| will| are going to)? (?:receive|get)\\b", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS);

    private static final int MAX_JUDGED_SENTENCES = 4;

    /** Observers without a priority (the indexing stage) run at 2500; Counterpart comes after them. */
    private static final int AFTER_INDEXING = 3000;

    @Inject
    CounterpartRepository repository;

    @Inject
    ExtractionRepository extractionRepository;

    @Inject
    CounterpartAnalyst analyst;

    @Inject
    ContractFinder contractFinder;

    @Inject
    ContractRepository contracts;

    @Inject
    Inbox inbox;

    /** Self reference (client proxy) so that background runs go through @ActivateRequestContext. */
    @Inject
    CounterpartService self;

    @ConfigProperty(name = "quanta.counterpart.enabled", defaultValue = "false")
    boolean enabled;

    /** The user's own names and mail addresses; the first one is the name used in the prompt. */
    @ConfigProperty(name = "quanta.counterpart.me")
    Optional<List<String>> me;

    /** Only documents below this subfolder of the watched folder, and the inbox; all documents if not set. */
    @ConfigProperty(name = "quanta.counterpart.folder")
    Optional<String> folder;

    @ConfigProperty(name = "quanta.filesystem.path")
    String root;

    /** Characters of a document handed to the model; together with the case list it must fit the model's num-ctx. */
    @ConfigProperty(name = "quanta.counterpart.max-chars", defaultValue = "9000")
    int maxChars;

    /** Number of recently used cases the model can choose from. */
    @ConfigProperty(name = "quanta.counterpart.max-cases", defaultValue = "40")
    int maxCases;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger done = new AtomicInteger();
    private final AtomicInteger total = new AtomicInteger();
    private volatile String currentFile;
    private volatile Instant startedAt;
    private volatile Instant finishedAt;
    private volatile RunResult lastResult;

    record Rename(String oldPath, String newPath) {
    }

    record Plan(List<Source> toAnalyse, List<Rename> renames, List<String> vanished) {
    }

    public StatusView status() {
        return new StatusView(enabled, enabled && names().isEmpty() ? "quanta.counterpart.me" : null,
                names().stream().findFirst().orElse(null), running.get(),
                currentFile, done.get(), total.get(), startedAt, finishedAt, lastResult);
    }

    /** The user's own names and mail addresses. */
    List<String> names() {
        return me.orElse(List.of()).stream().map(String::strip).filter(s -> !s.isEmpty()).toList();
    }

    private boolean ready() {
        return enabled && !names().isEmpty();
    }

    void onExtractionFinished(@Observes @Priority(AFTER_INDEXING) ExtractionRunFinished event) {
        if (!ready() || !running.compareAndSet(false, true)) {
            return;
        }
        try {
            self.runClaimed();
        } catch (RuntimeException e) {
            LOG.error("Counterpart run failed", e);
        }
    }

    /** Starts a run in the background; false if one is in progress or Counterpart is not switched on or set up. */
    public boolean startAsync() {
        if (!ready() || !running.compareAndSet(false, true)) {
            return false;
        }
        Thread.ofPlatform().name("quanta-counterpart").daemon().start(() -> {
            try {
                self.runClaimed();
            } catch (RuntimeException e) {
                LOG.error("Counterpart run failed", e);
            }
        });
        return true;
    }

    /** Public so that the interceptor applies when called through {@link #self}; the caller holds {@code running}. */
    @ActivateRequestContext
    public RunResult runClaimed() {
        startedAt = Instant.now();
        done.set(0);
        total.set(0);
        RunResult result = null;
        try {
            result = doRun();
            return result;
        } finally {
            currentFile = null;
            finishedAt = Instant.now();
            lastResult = result;
            running.set(false);
        }
    }

    private RunResult doRun() {
        Plan plan = plan(repository.sources(), repository.known(), this::inScope);
        for (Rename rename : plan.renames()) {
            repository.rename(rename.oldPath(), rename.newPath());
        }
        int removed = 0;
        for (String path : plan.vanished()) {
            if (repository.removeUntouched(path)) {
                removed++;
            }
        }

        total.set(plan.toAnalyse().size());
        int analysed = 0, failed = 0, inARow = 0;
        for (Source source : plan.toAnalyse()) {
            currentFile = source.path();
            try {
                analyse(source);
                analysed++;
                inARow = 0;
            } catch (RuntimeException e) {
                failed++;
                LOG.warnf(e, "Counterpart could not analyse %s; it is tried again in the next run", source.path());
                if (++inARow == MAX_FAILURES_IN_A_ROW) {
                    LOG.warn("Counterpart stops this run: the model fails on every document");
                    break;
                }
            } finally {
                done.incrementAndGet();
            }
        }
        RunResult result = new RunResult(analysed, plan.renames().size(), removed, failed);
        LOG.infof("Counterpart run finished: %s", result);
        return result;
    }

    private boolean inScope(String path) {
        if (inbox.root().filter(r -> Path.of(path).startsWith(r)).isPresent()) {
            return true;
        }
        return folder.map(String::strip).filter(f -> !f.isEmpty())
                .map(f -> Path.of(path).startsWith(Path.of(root).resolve(f).normalize()))
                .orElse(true);
    }

    /** What a run has to do; documents to analyse in date order (header date of a mail, else the file's date). */
    static Plan plan(Collection<Source> sources, Collection<Known> known, java.util.function.Predicate<String> inScope) {
        Map<String, Known> knownByPath = new HashMap<>();
        known.forEach(k -> knownByPath.put(k.path(), k));
        Set<String> present = sources.stream().map(Source::path).collect(Collectors.toSet());

        Map<String, String> vanishedByHash = new HashMap<>();
        List<String> vanished = new ArrayList<>();
        for (Known k : known) {
            if (!present.contains(k.path())) {
                vanished.add(k.path());
                if (k.textSha256() != null) {
                    vanishedByHash.putIfAbsent(k.textSha256(), k.path());
                }
            }
        }

        List<Source> toAnalyse = new ArrayList<>();
        List<Rename> renames = new ArrayList<>();
        Set<String> moved = new HashSet<>();
        for (Source s : sources) {
            if (!inScope.test(s.path())) {
                continue;
            }
            Known k = knownByPath.get(s.path());
            String oldPath = k == null ? vanishedByHash.get(s.textSha256()) : null;
            if (oldPath != null && moved.add(oldPath)) {
                renames.add(new Rename(oldPath, s.path()));
            } else if (k == null || k.analysisVersion() != ANALYSIS_VERSION || !s.textSha256().equals(k.textSha256())) {
                toAnalyse.add(s);
            }
        }
        toAnalyse.sort(Comparator.comparing(CounterpartService::dateOf).thenComparing(Source::path));
        vanished.removeAll(moved);
        return new Plan(toAnalyse, renames, vanished);
    }

    private static LocalDate dateOf(Source s) {
        return MailHeader.parse(s.head()).map(MailHeader::date)
                .orElseGet(() -> LocalDate.ofInstant(Instant.ofEpochMilli(s.lastModified() == null ? 0 : s.lastModified()),
                        ZoneId.systemDefault()));
    }

    private void analyse(Source source) {
        Extraction extraction = extractionRepository.findById(source.path());
        if (extraction == null || extraction.text == null) {
            return; // vanished meanwhile; the next run cleans up
        }
        String text = Chunker.stripPageMarkers(extraction.text).strip();
        List<Candidate> candidates = repository.candidates(maxCases);
        Sorting sorting = null;
        Obligations obligations = null;
        String overlooked = "";
        if (!text.isEmpty()) {
            String name = names().getFirst();
            String input = text.length() > maxChars ? text.substring(0, maxChars) : text;
            sorting = analyst.sort(name, describe(candidates), input);
            String own = MailHeader.ownWords(text);
            obligations = analyst.obligations(name, own.length() > maxChars ? own.substring(0, maxChars) : own);
            overlooked = own;
            if (sorting == null || sorting.decision() == null || obligations == null) {
                throw new IllegalStateException("the model returned an incomplete answer");
            }
        }
        Analysed result = check(source.path(), extraction.textSha256, text, sorting, obligations, candidates, names(),
                repository.authorSetByUser(source.path()).orElse(null));
        result = withOverlooked(result, text, overlooked);
        result = secondLook(result, text, candidates);
        boolean fromMe = MailHeader.parse(text).map(h -> h.isFromAny(names())).orElse(false);
        Optional<ContractFinder.Found> contract = fromMe || overlooked.isEmpty() ? Optional.empty()
                : contractFinder.find(overlooked, result.date(), names().getFirst(), maxChars);
        Instant now = Instant.now();
        repository.store(result, now);
        contracts.store(source.path(), contract, now);
    }

    /** Has the model judge the sentences with a deadline that it did not mention when reading the whole document. */
    private Analysed withOverlooked(Analysed a, String text, String own) {
        if (Target.NONE.equals(a.target())) {
            return a; // adverts and newsletters are full of dates
        }
        List<NewObligation> all = new ArrayList<>(a.obligations());
        int asked = 0;
        for (DeadlineSentences.Found f : DeadlineSentences.in(own, a.date())) {
            if (all.stream().anyMatch(o -> o.due().equals(f.due().date())) || asked == MAX_JUDGED_SENTENCES) {
                continue;
            }
            asked++;
            Judgement j = analyst.judge(own.length() > maxChars ? own.substring(0, maxChars) : own, f.sentence());
            Optional<QuoteFinder.Span> span = QuoteFinder.find(text, f.sentence());
            if (j == null || j.actor() == null || j.actor() == CounterpartAnalyst.Judge.NOBODY || span.isEmpty()) {
                continue;
            }
            String quote = text.substring(span.get().start(), span.get().end());
            String action = clean(j.action());
            Actor actor = actor(Actor.valueOf(j.actor().name()), quote);
            all.add(new NewObligation(side(actor, a.writtenByMe()), actor != Actor.valueOf(j.actor().name()) ? received(quote) : action == null ? quote : action,
                    f.due().date(), quote, f.due().calculated(), Money.in(quote).orElse(null)));
        }
        return a.withObligations(all);
    }

    /**
     * Small models like to put everything from one organisation into one case. A document that brings a file number the
     * chosen case does not know is therefore compared with that case once more, unless a number or thread proves it.
     */
    private Analysed secondLook(Analysed a, String text, List<Candidate> candidates) {
        if (a.target().caseId() == null || a.references().isEmpty() || proven(text, candidates).isPresent()) {
            return a;
        }
        Candidate chosen = candidates.stream().filter(c -> c.id() == a.target().caseId()).findFirst().orElseThrow();
        Comparison comparison = analyst.compare(describe(List.of(chosen)), text.length() > maxChars ? text.substring(0, maxChars) : text);
        if (comparison == null || comparison.answer() != Answer.DIFFERENT) {
            return a;
        }
        String topic = clean(comparison.documentTopic());
        return a.withTarget(new Target(null, chosen.organisation(), topic != null ? topic : a.matter() != null ? a.matter() : "Untitled"));
    }

    static String describe(List<Candidate> candidates) {
        if (candidates.isEmpty()) {
            return "(no cases yet)";
        }
        return candidates.stream()
                .map(c -> "C%d: %s | %s | references: %s | last: %s".formatted(c.id(), c.organisation(), c.title(),
                        c.references().isEmpty() ? "-" : String.join(", ", c.references()),
                        c.lastMatter() == null ? "-" : c.lastMatter()))
                .collect(Collectors.joining("\n"));
    }

    /**
     * Turns the model's proposal into something that can be stored. An obligation survives only if its quote is in the
     * document and its date is in the quote. Which side has to act follows from who wrote the document, and for
     * e-mails that is read from the header instead of asking the model.
     */
    static Analysed check(String path, String textSha256, String text, Sorting sorting, Obligations found,
                          List<Candidate> candidates, Collection<String> myNames, Boolean authorSetByUser) {
        Optional<MailHeader> header = MailHeader.parse(text);
        if (sorting == null || found == null) {
            return new Analysed(path, textSha256, ANALYSIS_VERSION, header.map(MailHeader::date).orElse(null),
                    Boolean.TRUE.equals(authorSetByUser),
                    null, List.of(), Target.NONE, List.of());
        }
        boolean byMe = authorSetByUser != null ? authorSetByUser : header.map(h -> h.isFromAny(myNames)).orElse(found.writtenBy() == CounterpartAnalyst.Author.ME);
        LocalDate date = header.map(MailHeader::date)
                .or(() -> DueDates.verify(sorting.documentDate(), text, null)).orElse(null);

        List<NewObligation> obligations = new ArrayList<>();
        for (FoundObligation o : nullToEmpty(found.obligations())) {
            if (o == null || o.actor() == null) {
                continue;
            }
            Optional<QuoteFinder.Span> span = QuoteFinder.find(text, o.quote());
            // the date is read from the document's own words, not from the model's copy of them
            Optional<DueDates.Due> due = span.flatMap(s -> DueDates.resolve(o.due(), text.substring(s.start(), s.end()), date));
            if (due.isEmpty()
                    || obligations.stream().anyMatch(other -> other.due().equals(due.get().date()))) {
                LOG.debugf("Dropped an obligation without proof in %s", path);
                continue;
            }
            String quote = text.substring(span.get().start(), span.get().end());
            String action = clean(o.action());
            Actor actor = actor(o.actor(), quote);
            obligations.add(new NewObligation(side(actor, byMe), actor != o.actor() ? received(quote) : action == null ? quote : action, due.get().date(), quote,
                    due.get().calculated(), Money.in(quote).orElse(null)));
        }
        List<String> references = Stream.concat(
                        nullToEmpty(sorting.references()).stream().flatMap(r -> FileNumbers.in(r).stream()),
                        FileNumbers.labelled(MailHeader.ownWords(text)).stream())
                .filter(r -> FileNumbers.namesAMatter(text, r)).distinct().limit(MAX_REFERENCES).toList();
        return new Analysed(path, textSha256, ANALYSIS_VERSION, date, byMe, clean(sorting.matter()), references,
                target(sorting, text, !obligations.isEmpty(), candidates), obligations);
    }

    /**
     * "You will receive 900 euros by 30 November" is a promise of the writer, but models take the reader for the one who
     * has to act. Their short description is written from the wrong side then; {@link #received} replaces it.
     */
    static Actor actor(Actor proposed, String quote) {
        return proposed == Actor.READER && READER_RECEIVES.matcher(quote).find() ? Actor.WRITER : proposed;
    }

    /** What the reader is promised: "die volle Kaution" from "Sie erhalten die volle Kaution bis zum 15. Oktober". */
    static String received(String quote) {
        Matcher m = READER_RECEIVES.matcher(quote);
        String thing = m.find() ? clean(quote.substring(m.end()).replaceFirst("(?iU)[\\s,]*\\b(?:bis|spätestens|innerhalb|binnen|am|by|until|within|on)\\b(?s:.*)$", "")
                .replaceFirst("[.!\\s]+$", "")) : null;
        return thing == null || thing.length() < 4 ? quote : thing;
    }

    static Side side(Actor actor, boolean writtenByMe) {
        return switch (actor) {
            case WRITER -> writtenByMe ? Side.ME : Side.THEM;
            case READER -> writtenByMe ? Side.THEM : Side.ME;
            case SOMEBODY_ELSE -> Side.THEM;
        };
    }

    /**
     * File numbers and mail threads are better evidence than a model's opinion: if the document contains a number that
     * exactly one case is known by, or answers a mail with a subject only one case has, it belongs there.
     */
    static Optional<Long> proven(String text, List<Candidate> candidates) {
        List<Candidate> byNumber = candidates.stream()
                .filter(c -> c.references().stream().anyMatch(r -> containsWord(text, r))).toList();
        if (byNumber.size() == 1) {
            return Optional.of(byNumber.getFirst().id());
        }
        Optional<String> thread = MailHeader.parse(text).filter(MailHeader::isReply).map(MailHeader::thread);
        List<Candidate> byThread = thread.map(t -> candidates.stream().filter(c -> c.threads().contains(t)).toList())
                .orElse(List.of());
        return byThread.size() == 1 ? Optional.of(byThread.getFirst().id()) : Optional.empty();
    }

    /**
     * The proven case, else the model's decision, except that a document with a
     * proven deadline always gets a case, even if the model takes it for general information.
     */
    private static Target target(Sorting f, String text, boolean hasDeadline, List<Candidate> candidates) {
        Optional<Long> proven = proven(text, candidates);
        if (proven.isPresent()) {
            return new Target(proven.get(), null, null);
        }
        if (f.decision() == Decision.NONE && !hasDeadline) {
            return Target.NONE;
        }
        if (f.decision() == Decision.EXISTING && f.caseId() != null) {
            String id = f.caseId().strip();
            for (Candidate c : candidates) {
                if (id.equalsIgnoreCase("C" + c.id()) || id.equals(String.valueOf(c.id()))) {
                    return new Target(c.id(), null, null);
                }
            }
        }
        String title = clean(f.caseTitle());
        String organisation = clean(f.organisation());
        return new Target(null, organisation == null ? "Unknown" : organisation,
                title != null ? title : f.matter() == null ? "Untitled" : f.matter());
    }

    private static boolean containsWord(String text, String word) {
        return Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(word) + "(?![\\p{L}\\p{N}])").matcher(text).find();
    }

    private static <T> List<T> nullToEmpty(List<T> list) {
        return list == null ? List.of() : list;
    }

    private static String clean(String value) {
        String s = value == null ? "" : value.replaceAll("[*_`#]+", "").replaceAll("\\s+", " ").strip();
        return s.isEmpty() ? null : s;
    }
}
