package dev.rabauer.quanta.backend.counterpart;

import dev.rabauer.quanta.backend.counterpart.CounterpartAnalyst.Actor;
import dev.rabauer.quanta.backend.counterpart.CounterpartAnalyst.Author;
import dev.rabauer.quanta.backend.counterpart.CounterpartAnalyst.Decision;
import dev.rabauer.quanta.backend.counterpart.CounterpartAnalyst.Obligations;
import dev.rabauer.quanta.backend.counterpart.CounterpartAnalyst.FoundObligation;
import dev.rabauer.quanta.backend.counterpart.CounterpartAnalyst.Sorting;
import dev.rabauer.quanta.backend.counterpart.CounterpartRepository.Analysed;
import dev.rabauer.quanta.backend.counterpart.CounterpartRepository.Candidate;
import dev.rabauer.quanta.backend.counterpart.CounterpartRepository.Known;
import dev.rabauer.quanta.backend.counterpart.CounterpartRepository.Source;
import dev.rabauer.quanta.backend.counterpart.CounterpartRepository.Target;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Planning of a run and the checks on what the model proposes (no model, no database). */
class CounterpartServiceTest {

    private static final int V = CounterpartService.ANALYSIS_VERSION;
    private static final List<String> ME = List.of("Mara Vogt", "mara@vogt.example");
    private static final List<Candidate> CASES = List.of(new Candidate(7, "Helix", "Rechnung", Set.of("2026-031"), "offen", Set.of("logo entwurf")));

    private static final String FROM_THEM = "From: Helix <renner@helix.example>\nDate: 2026-09-24T09:00:00Z\n\n";
    private static final String FROM_ME = "From: Mara Vogt <mara@vogt.example>\nDate: 2026-09-24T09:00:00Z\n\n";
    private static final String ASK = "Bitte schick das Angebot bis zum 28.09.2026.";

    private record Finding(Sorting sorting, Obligations obligations) {
    }

    private static Finding finding(Decision decision, String caseId, Author author, FoundObligation... obligations) {
        return new Finding(new Sorting("Angebot", decision, caseId, "Helix", "Website", List.of("2026-031", "erfunden"), ""),
                new Obligations(author, List.of(obligations)));
    }

    private static Analysed check(String text, Finding f) {
        return CounterpartService.check("/a", "hash", text, f == null ? null : f.sorting(),
                f == null ? null : f.obligations(), CASES, ME, null);
    }

    private static Source source(String path, String hash, String head) {
        return new Source(path, hash, 0L, head);
    }

    @Test
    void theSenderOfAMailDecidesTheSideEvenIfTheModelGotTheAuthorWrong() {
        FoundObligation ask = new FoundObligation(ASK, "Angebot schicken", Actor.READER, "2026-09-28");
        assertEquals(Side.ME, check(FROM_THEM + ASK, finding(Decision.NEW, "", Author.ME, ask)).obligations().getFirst().side());
        assertEquals(Side.THEM, check(FROM_ME + ASK, finding(Decision.NEW, "", Author.OTHER, ask)).obligations().getFirst().side());
    }

    @Test
    void sideFollowsFromActorAndAuthor() {
        assertEquals(Side.ME, CounterpartService.side(Actor.WRITER, true));
        assertEquals(Side.THEM, CounterpartService.side(Actor.WRITER, false));
        assertEquals(Side.THEM, CounterpartService.side(Actor.SOMEBODY_ELSE, true)); // "she will call me back"
        assertEquals(Actor.WRITER, CounterpartService.actor(Actor.READER, "Sie erhalten 900 Euro bis zum 30.11.2026."));
        assertEquals("die volle Kaution von 1.200 Euro", CounterpartService.received("Sie erhalten die volle Kaution von 1.200 Euro bis zum 15.10.2026 zurück."));
        assertEquals("die Abrechnung", CounterpartService.received("Bis zum 3. Mai erhalten Sie die Abrechnung."));
        assertEquals("Sie erhalten bis 3. Mai Post", CounterpartService.received("Sie erhalten bis 3. Mai Post"));
        assertEquals(Actor.WRITER, CounterpartService.actor(Actor.READER, "You'll receive the refund by 3 May."));
        assertEquals(Actor.READER, CounterpartService.actor(Actor.READER, "Bitte zahlen Sie die erhaltene Ware bis zum 3. Mai."));
    }

    @Test
    void obligationsWithoutProofAreDropped() {
        Analysed a = check(FROM_THEM + ASK, finding(Decision.NEW, "", Author.OTHER,
                new FoundObligation("Zahle bis zum 28.09.2026.", "zahlen", Actor.READER, "2026-09-28"),   // not in the text
                new FoundObligation("Bitte schick das Angebot", "schicken", Actor.READER, "2026-09-24"),  // no date in the quote
                new FoundObligation(ASK, "schicken", null, "2026-09-28"),
                new FoundObligation(ASK, "", Actor.READER, "2026-09-28"),
                new FoundObligation(ASK, "doppelt", Actor.READER, "2026-09-28")));
        assertEquals(1, a.obligations().size());
        assertEquals("Bitte schick das Angebot bis zum 28.09.2026", a.obligations().getFirst().action());
    }

    @Test
    void referencesMustBeInTheText() {
        assertEquals(List.of("2026-031"), check(FROM_THEM + "Rechnung 2026-031", finding(Decision.NEW, "", Author.OTHER)).references());
    }

    @Test
    void targetIsAKnownCaseANewOneOrNone() {
        assertEquals(new Target(7L, null, null), check("x", finding(Decision.EXISTING, " C7 ", Author.OTHER)).target());
        assertEquals(new Target(null, "Helix", "Website"), check("x", finding(Decision.EXISTING, "C99", Author.OTHER)).target());
        assertEquals(Target.NONE, check("x", finding(Decision.NONE, "C7", Author.OTHER)).target());
    }

    @Test
    void aKnownFileNumberBeatsTheModel() {
        Target helix = new Target(7L, null, null);
        assertEquals(helix, check("Zahlung zu 2026-031.", finding(Decision.NEW, "", Author.OTHER)).target());
        assertEquals(helix, check("Zahlung zu 2026-031.", finding(Decision.NONE, "", Author.OTHER)).target());
        assertEquals(Target.NONE, check("Zahlung zu 2026-0311", finding(Decision.NONE, "", Author.OTHER)).target());
    }

    @Test
    void aDocumentWithAProvenDeadlineAlwaysGetsACase() {
        FoundObligation ask = new FoundObligation(ASK, "schicken", Actor.READER, "2026-09-28");
        assertEquals("Website", check(FROM_THEM + ASK, finding(Decision.NONE, "", Author.OTHER, ask)).target().title());
    }

    @Test
    void onlyRealFileNumbersCountAsReferences() {
        assertEquals(List.of("2026-031"), FileNumbers.in("Rechnung 2026-031, 1.480,00 EUR"));
        assertEquals(List.of("K7QPLM"), FileNumbers.in("Booking reference: K7QPLM"));
        assertEquals(List.of("BK-2025-0417", "4711234"), FileNumbers.in("(BK-2025-0417) 4711234"));
        assertEquals(List.of(), FileNumbers.in("Anfrage vom 2026-09-10, 25.06.2026, ca. 40 Seiten, 04277 Leipzig, NW 482"));
        assertEquals(List.of(), FileNumbers.in(null));
    }

    @Test
    void theModelMustFillInEveryField() {
        for (Class<?> answer : List.of(Sorting.class, Obligations.class, FoundObligation.class)) {
            var schema = (dev.langchain4j.model.chat.request.json.JsonObjectSchema)
                    dev.langchain4j.service.output.JsonSchemas.jsonSchemaFrom(answer).orElseThrow().rootElement();
            assertEquals(List.copyOf(schema.properties().keySet()), schema.required(), answer.getSimpleName());
        }
    }

    @Test
    void anEmptyDocumentIsStoredWithoutCase() {
        Analysed a = check("", null);
        assertEquals(Target.NONE, a.target());
        assertNull(a.date());
    }

    @Test
    void letterDateMustBeWrittenInTheLetter() {
        Finding right = new Finding(new Sorting("m", Decision.NEW, "", "L", "t", null, "2026-07-21"),
                new Obligations(Author.OTHER, null));
        assertEquals(LocalDate.of(2026, 7, 21), check("Leipzig, 21.07.2026", right).date());
        assertNull(check("Leipzig", right).date());
    }

    @Test
    void planTakesNewAndChangedDocumentsInDateOrderAndKeepsMovedOnes() {
        var plan = CounterpartService.plan(
                List.of(source("/late.eml", "1", "From: a\nDate: 2026-05-02T00:00:00Z\n\n"),
                        source("/early.eml", "2", "From: a\nDate: 2026-05-01T12:00:00Z\n\n"),
                        source("/same.txt", "3", ""), source("/changed.txt", "4b", ""), source("/old.txt", "5", ""),
                        source("/new/moved.txt", "6", ""), source("/other/x.txt", "7", "")),
                List.of(new Known("/same.txt", 1L, "3", V, false), new Known("/changed.txt", 1L, "4a", V, false),
                        new Known("/old.txt", 1L, "5", V - 1, false), new Known("/moved.txt", 1L, "6", V, true),
                        new Known("/gone.txt", 1L, "8", V, false)),
                path -> !path.startsWith("/other"));

        assertEquals(List.of("/changed.txt", "/old.txt", "/early.eml", "/late.eml"),
                plan.toAnalyse().stream().map(Source::path).toList());
        assertEquals(List.of(new CounterpartService.Rename("/moved.txt", "/new/moved.txt")), plan.renames());
        assertEquals(List.of("/gone.txt"), plan.vanished());
    }

    @Test
    void caseListShowsWhatTheModelNeeds() {
        assertEquals("C7: Helix | Rechnung | references: 2026-031 | last: offen", CounterpartService.describe(CASES));
        assertTrue(CounterpartService.describe(List.of()).contains("no cases"));
    }

    @Test
    void aReplyJoinsTheOnlyCaseWithThisSubject() {
        String head = "From: Helix <renner@helix.example>\nDate: 2026-09-24T09:00:00Z\nSubject: ";
        assertEquals(java.util.Optional.of(7L), CounterpartService.proven(head + "AW: Re: Logo Entwurf\n\nHallo", CASES));
        assertEquals(java.util.Optional.empty(), CounterpartService.proven(head + "Logo Entwurf\n\nHallo", CASES));
        assertEquals(java.util.Optional.empty(), CounterpartService.proven(head + "Re: Anderes Thema\n\nHallo", CASES));
    }

    @Test
    void periodsAreCalculatedAndAmountsAreTakenFromTheQuote() {
        String text = "Bitte überweisen Sie 1.417,80 EUR innerhalb von 14 Tagen.";
        var o = check(FROM_THEM + text, finding(Decision.NEW, "", Author.OTHER,
                new FoundObligation(text, "zahlen", Actor.READER, ""))).obligations().getFirst();
        assertEquals(LocalDate.of(2026, 10, 8), o.due());
        assertEquals(true, o.calculated());
        assertEquals(new Money(new java.math.BigDecimal("1417.80"), "EUR"), o.money());
    }

    @Test
    void whoWroteItCanBeCorrectedByTheUser() {
        var f = finding(Decision.NEW, "", Author.OTHER, new FoundObligation(ASK, "schicken", Actor.READER, "2026-09-28"));
        var a = CounterpartService.check("/a", "hash", ASK, f.sorting(), f.obligations(), CASES, ME, true);
        assertEquals(true, a.writtenByMe());
        assertEquals(Side.THEM, a.obligations().getFirst().side());
    }
}
