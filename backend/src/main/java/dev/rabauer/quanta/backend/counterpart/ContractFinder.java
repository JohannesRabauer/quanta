package dev.rabauer.quanta.backend.counterpart;

import dev.rabauer.quanta.backend.counterpart.ContractAnalyst.After;
import dev.rabauer.quanta.backend.counterpart.ContractAnalyst.Holder;
import dev.rabauer.quanta.backend.counterpart.ContractAnalyst.Interval;
import dev.rabauer.quanta.backend.counterpart.ContractAnalyst.Kind;
import dev.rabauer.quanta.backend.counterpart.ContractAnalyst.Reading;
import dev.rabauer.quanta.backend.counterpart.ContractAnalyst.Standing;
import dev.rabauer.quanta.backend.counterpart.ContractTerms.CancelTo;
import dev.rabauer.quanta.backend.counterpart.ContractTerms.Continuation;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.time.LocalDate;
import java.time.Period;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Finds running contracts. Like with obligations, the model proposes and only what is in the document's words counts. */
@ApplicationScoped
public class ContractFinder {

    /** How often the price is due. */
    public enum Every {
        MONTH, QUARTER, HALF_YEAR, YEAR
    }

    /** What was found in a document; always a suggestion. */
    public record Found(String organisation, String name, ContractTerms terms, Money price, Every every, List<String> quotes) {
    }

    private static final Pattern CUE = words("kündig|kündbar|laufzeit|verlängert sich|verlängerung um|vertragsdauer|vertragsende|versicherungsdauer|austritt|vertragszeit|beendigung|\\bdauer\\b|abmeld|fortgesetzt|setzt sich"
            + "|cancel|notice period|\\bnotice\\b|minimum term|initial term|contract term|\\brenew|terminat|resign|\\bduration|leaving|ending|extended");
    private static final Pattern START = words("beginn|\\bstart|\\bab\\b|\\bseit\\b|aufnahme|aufgenommen|wirkung|\\bfrom\\b|\\bsince\\b|\\bbegin|commenc|effective|\\baktiv|\\bactive|läuft");
    private static final Pattern END = words("ende|\\bbis\\b|ablauf|läuft|rückgabe|\\bends?\\b|until|expir|\\bto\\b");
    private static final Pattern TERM = words("laufzeit|dauer|mindest|erst|fest|geschlossen|läuft|gebunden|\\bfür\\b|\\bterm|period|minimum|initial|first|commit|\\bfor\\b|\\bruns\\b");
    private static final Pattern NOTICE = words("kündig|kündbar|austritt|austret|abmeld|notice|cancel|terminat|\\bend (?:the|this|your)|resign|\\bleave\\b|(?:tell|write to|inform) us|let us know|mitteil|bescheid|before (?:it|the|that)|vor (?:ablauf|ende)|frist");
    private static final Pattern RENEWAL = words("verläng|weiter|jahr zu jahr|erneuer|renew|extend|\\broll|another|further|continu");
    private static final Pattern OPEN = words("unbestimmte|unbefristet|(?:monatlich|täglich) kündbar|jederzeit|indefinite|until (?:it is |you |either (?:of us |party )?)?(?:cancel|end)"
            + "|month[- ]to[- ]month|month by month|any ?time|whenever you|rolling|no minimum|no fixed term|keine mindest|ohne mindest");
    private static final Pattern ENDS = words("von selbst|endet automatisch|endet (?:dann )?ohne|ohne dass es einer kündigung|keine (?:automatische |stillschweigende )?verlängerung"
            + "|verlängerung findet nicht|nicht automatisch|verlängert sich nicht|ends automatically|ends by itself|expires? automatically|not renew|no automatic|no renewal|simply (?:stops|ends)|without notice being");
    /** Other periods that contracts are full of. */
    private static final Pattern NEVER = words("widerruf|widerrufen|withdraw|cooling.off|garantie|gewährleist|warrant|guarantee|preisbindung");
    /** Lengths that belong to something else, unless the clause names its subject. */
    private static final Pattern OTHER_MATTERS = words(NEVER.pattern() + "|erstatt|refund|zahlbar|fällig|begleich|rechnung|payable|\\bpayment|invoice|deposit|kaution|lieferung|deliver");
    private static final Pattern LETTERHEAD = words(OTHER_MATTERS.pattern() + "|datum|\\bdated?\\b|erstellt|ausgefertigt|unterschr|signed|gez\\.|, (?:den )?\\d{1,2}\\.");
    private static final Pattern ANYTHING = Pattern.compile("");
    /** Special rights to cancel come second to the ordinary one. */
    private static final Pattern SPECIAL = words("fristlos|außerordentlich|erhöh|increase|schadenfall|schadensfall|sonderkündigung|umzug|innerhalb|within|\\brelocat|damage");
    private static final Map<Every, Pattern> EVERY = Map.of(
            Every.HALF_YEAR, words("halbjähr|half[- ]year|(?:every|per) six months|every 6 months|alle sechs monate|alle 6 monate"),
            Every.QUARTER, words("quartal|vierteljähr|quarter|(?:every|per) three months|alle drei monate"),
            Every.MONTH, words("monatlich|monats|(?:im|pro|je|jeden|/) ?monat|mtl|(?<!six )(?<!three )(?<!\\d )\\bmonth|p\\. ?m\\."),
            Every.YEAR, words("(?<!halb)(?<!viertel)jähr|(?<!halb)(?<!viertel)jahr|(?<!half )(?<!half-)year|annual|annum|p\\. ?a\\."));

    /** Of a long document the beginning says what it is about. */
    private static final int HEAD_CHARS = 3000;
    private static final int BEFORE_CUE_CHARS = 200;
    private static final int AFTER_CUE_CHARS = 700;

    @Inject
    ContractAnalyst analyst;

    /** Asks the model only if the document names a length of time, or says that something runs on or ends. */
    public Optional<Found> find(String text, LocalDate documentDate, String me, int maxChars) {
        if (Durations.in(text).isEmpty() && !CUE.matcher(text).find() && !OPEN.matcher(text).find() && !ENDS.matcher(text).find()) {
            return Optional.empty();
        }
        // terms and conditions need more room than a letter; the model's context allows it
        String document = excerpt(text, maxChars * 3 / 2);
        return check(analyst.read(me, document), text, documentDate).filter(f -> {
            Holder holder = analyst.holder(me, f.organisation(), document);
            return holder != null && holder.standing() == Standing.HAS_IT;
        });
    }

    /** General terms are long: the beginning, and what stands around the words that matter. */
    static String excerpt(String text, int maxChars) {
        if (text.length() <= maxChars) {
            return text;
        }
        StringBuilder out = new StringBuilder(text.substring(0, HEAD_CHARS));
        int at = HEAD_CHARS;
        for (Matcher m = CUE.matcher(text); m.find(); ) {
            int from = Math.max(at, m.start() - BEFORE_CUE_CHARS);
            int to = Math.min(text.length(), m.end() + AFTER_CUE_CHARS);
            if (to <= at) {
                continue;
            }
            if (out.length() + to - from > maxChars) {
                break;
            }
            out.append(from > at ? "\n[…]\n" : "").append(text, from, to);
            at = to;
        }
        return out.toString();
    }

    static Optional<Found> check(Reading r, String text, LocalDate documentDate) {
        if (r == null || r.kind() != Kind.RUNNING_CONTRACT || !isNamed(r.provider(), text)) {
            return Optional.empty();
        }
        Clauses clauses = new Clauses(text);
        Set<String> quotes = new LinkedHashSet<>();
        LocalDate start = date(clauses, START, r.startDate(), documentDate, quotes);
        LocalDate end = date(clauses, END, r.endDate(), documentDate, quotes);
        if (end != null && (end.equals(start) || start != null && end.isBefore(start))) {
            end = null;
        }
        Optional<Proven> first = proven(clauses, TERM, Durations.in(r.term()), quotes);

        Optional<Proven> renewal = r.after() == After.RENEWS ? proven(clauses, RENEWAL, Durations.in(r.renewal()), quotes) : Optional.empty();
        if (renewal.equals(first) && renewal.filter(n -> !RENEWAL.matcher(n.quote()).find()).isPresent()) {
            renewal = Optional.empty(); // the first term reported twice
        }
        // "verlängert sich jeweils am 1. Januar um ein Jahr" says nothing about a first term
        boolean onlyRenewal = renewal.equals(first);
        Period term = first.filter(t -> !(onlyRenewal && !TERM.matcher(t.quote()).find())).map(Proven::value).orElse(null);
        Optional<String> stops = renewal.isPresent() ? Optional.empty() : clauses.find(ENDS, NEVER, SPECIAL, c -> true);
        boolean ends = stops.isPresent() || renewal.isEmpty() && (r.after() == After.ENDS || r.after() == After.NOT_SAID) && end != null;
        Optional<String> open = renewal.isPresent() || ends ? Optional.empty() : clauses.find(OPEN, NEVER, SPECIAL, c -> true);
        stops.or(() -> open).ifPresent(quotes::add);
        Continuation continuation = renewal.isPresent() ? Continuation.RENEWS : ends ? Continuation.ENDS : Continuation.OPEN;

        Optional<Proven> notice = ends ? Optional.empty() : proven(clauses, NOTICE, Durations.noticeIn(r.notice()), quotes);
        Period noticePeriod = notice.map(Proven::value).orElse(null);
        if (noticePeriod == null && term == null && open.isPresent()) {
            Optional<String> anyTime = clauses.find(NOTICE, NEVER, SPECIAL, c -> Durations.noticeIn(c).contains(Period.ZERO));
            anyTime.ifPresent(quotes::add);
            noticePeriod = anyTime.isPresent() ? Period.ZERO : null;
        }
        // with a fixed term the contract ends with the term, whatever day of the month that is
        boolean fixedDays = continuation == Continuation.OPEN || continuation == Continuation.RENEWS && term == null && end == null;
        CancelTo cancelTo = fixedDays ? notice.map(n -> cancelTo(clauses, n.quote())).orElse(CancelTo.ANY_DAY) : CancelTo.ANY_DAY;

        Money price = Money.in(r.price()).orElse(null);
        Every every = null;
        if (price != null) {
            Money wanted = price;
            Every reported = r.every() == null || r.every() == Interval.OTHER ? null : Every.valueOf(r.every().name());
            Optional<String> priced = clauses.find(ANYTHING, NEVER, NEVER, c -> Money.all(c).contains(wanted) && every(c, reported) != null);
            priced.ifPresent(quotes::add);
            every = priced.map(c -> every(c, reported)).orElse(null); // a price without "per month" may be anything
        }
        boolean runsOn = r.after() == After.RUNS_ON && (open.isPresent() || start != null && every != null);
        if (term == null && noticePeriod == null && renewal.isEmpty() && end == null && !runsOn) {
            return Optional.empty();
        }
        String name = isBlank(r.name()) ? r.provider() : r.name();
        return Optional.of(new Found(tidy(r.provider()), tidy(name),
                new ContractTerms(start, end, term, noticePeriod, renewal.map(Proven::value).orElse(null), continuation, cancelTo),
                every == null ? null : price, every, List.copyOf(quotes)));
    }

    /** The reported interval if the clause names it, or the only one it names. */
    private static Every every(String clause, Every reported) {
        List<Every> named = EVERY.entrySet().stream().filter(e -> e.getValue().matcher(clause).find()).map(Map.Entry::getKey).toList();
        return named.contains(reported) ? reported : named.size() == 1 ? named.getFirst() : null;
    }

    /** At least one word of the name must be in the document. */
    private static boolean isNamed(String provider, String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        return provider != null && Stream.of(provider.toLowerCase(Locale.ROOT).split("[^\\p{L}\\d]+")).anyMatch(w -> w.length() > 3 && lower.contains(w));
    }

    private static CancelTo cancelTo(Clauses clauses, String notice) {
        CancelTo to = Durations.cancelTo(notice);
        String next = clauses.after(notice);
        return to == CancelTo.ANY_DAY && NOTICE.matcher(next).find() ? Durations.cancelTo(next) : to;
    }

    private record Proven(Period value, String quote) {
    }

    /** Looks for the clause on the subject that names the reported length. */
    private static Optional<Proven> proven(Clauses clauses, Pattern subject, List<Period> reported, Set<String> quotes) {
        for (Period p : reported) {
            Optional<String> clause = clauses.find(subject, NEVER, SPECIAL, c -> Durations.noticeIn(c).contains(p))
                    .or(() -> clauses.find(ANYTHING, OTHER_MATTERS, SPECIAL, c -> Durations.in(c).contains(p)));
            if (clause.isPresent()) {
                quotes.add(clause.get());
                return Optional.of(new Proven(p, clause.get()));
            }
        }
        return Optional.empty();
    }

    private static LocalDate date(Clauses clauses, Pattern subject, String reported, LocalDate documentDate, Set<String> quotes) {
        LocalDate date = DueDates.first(reported).orElse(null);
        if (date == null) {
            return null;
        }
        Predicate<String> named = c -> DueDates.verify(date.toString(), c, documentDate).filter(date::equals).isPresent();
        Optional<String> clause = clauses.find(subject, NEVER, NEVER, named)
                .or(() -> date.equals(documentDate) ? Optional.empty() : clauses.find(ANYTHING, LETTERHEAD, NEVER, named));
        clause.ifPresent(quotes::add);
        return clause.isPresent() ? date : null;
    }

    private static Pattern words(String regex) {
        return Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String tidy(String value) {
        return value.replaceAll("[*_`#]+", "").replaceAll("\\s+", " ").strip();
    }
}
