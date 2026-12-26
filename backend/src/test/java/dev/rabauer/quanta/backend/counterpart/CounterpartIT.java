package dev.rabauer.quanta.backend.counterpart;

import dev.rabauer.quanta.backend.PostgresTestResource;
import dev.rabauer.quanta.backend.counterpart.CounterpartRepository.Analysed;
import dev.rabauer.quanta.backend.counterpart.CounterpartRepository.Edit;
import dev.rabauer.quanta.backend.counterpart.CounterpartRepository.NewObligation;
import dev.rabauer.quanta.backend.counterpart.CounterpartRepository.Target;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.CaseView;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.ObligationView;
import dev.rabauer.quanta.backend.extraction.Extraction;
import dev.rabauer.quanta.backend.extraction.ExtractionRepository;
import dev.rabauer.quanta.backend.extraction.ExtractionStatus;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import org.jooq.DSLContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static dev.rabauer.quanta.backend.jooq.Tables.COUNTERPART_CASE;
import static dev.rabauer.quanta.backend.jooq.Tables.COUNTERPART_CONTRACT;
import static dev.rabauer.quanta.backend.jooq.Tables.COUNTERPART_DOCUMENT;
import static dev.rabauer.quanta.backend.jooq.Tables.EXTRACTION;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Storage rules and the REST API against a real Postgres. */
@QuarkusTest
@QuarkusTestResource(PostgresTestResource.class)
class CounterpartIT {

    private static final Instant NOW = Instant.parse("2026-08-01T10:00:00Z");
    private static final LocalDate DUE = LocalDate.of(2026, 7, 31);
    private static final String TEXT = "Mahnung\n\nBitte zahlen Sie bis zum 31.07.2026.\nGruß";
    private static final Target NEW_CASE = new Target(null, "Lindner", "Kaution");

    @Inject
    CounterpartRepository repository;

    @Inject
    ContractRepository contracts;

    @Inject
    ExtractionRepository extractions;

    @Inject
    DSLContext dsl;

    @BeforeEach
    void clean() {
        QuarkusTransaction.requiringNew().run(() -> {
            dsl.deleteFrom(COUNTERPART_CONTRACT).execute();
            dsl.deleteFrom(COUNTERPART_DOCUMENT).execute();
            dsl.deleteFrom(COUNTERPART_CASE).execute();
            dsl.deleteFrom(EXTRACTION).execute();
        });
    }

    private void store(String path, Target target, NewObligation... obligations) {
        repository.store(new Analysed(path, "hash", 1, LocalDate.of(2026, 7, 21), false, "Mahnung",
                List.of("BK-1", "BK-2"), target, List.of(obligations)), NOW);
    }

    private static NewObligation pay(LocalDate due) {
        return new NewObligation(Side.ME, "zahlen", due, "Bitte zahlen Sie bis zum 31.07.2026", false, null);
    }

    private static Edit confirmed(Side side, String action) {
        return new Edit(side, action, DUE, ObligationStatus.CONFIRMED, null, null, null, null);
    }

    private void extract(String path) {
        Extraction e = new Extraction();
        e.sourcePath = path;
        e.relativePath = path.substring(1);
        e.status = ExtractionStatus.DONE;
        e.text = TEXT;
        extractions.save(e);
    }

    private CaseView onlyCase() {
        assertEquals(1, repository.cases().size());
        return repository.cases().getFirst();
    }

    private ObligationView onlyObligation(String path) {
        List<ObligationView> all = repository.obligationsOfDocument(path);
        assertEquals(1, all.size());
        return all.getFirst();
    }

    @Test
    void analysisOpensACaseAndLaterDocumentsJoinAndReopenIt() {
        store("/a", NEW_CASE, pay(DUE));
        CaseView c = onlyCase();
        repository.updateCase(c.id(), "Lindner", "Kaution", true, NOW);
        store("/b", new Target(c.id(), null, null));

        assertEquals(2, onlyCase().documents());
        assertFalse(onlyCase().closed());
        var candidate = repository.candidates(10).getFirst();
        assertEquals(List.of("BK-1", "BK-2"), List.copyOf(candidate.references()));
        assertEquals("Mahnung", candidate.lastMatter());
    }

    @Test
    void analysingAgainReplacesSuggestionsButKeepsDecisionsAndTheCase() {
        store("/a", NEW_CASE, pay(DUE));
        ObligationView o = onlyObligation("/a");
        repository.updateObligation(o.id(), confirmed(Side.THEM, "geprüft"));
        store("/a", new Target(null, "Anders", "Anders"), pay(DUE), pay(DUE.plusDays(1)));
        store("/a", Target.NONE, pay(DUE));

        ObligationView kept = onlyObligation("/a"); // the suggestion for 1 August is gone again
        assertEquals("geprüft", kept.action());
        assertEquals(ObligationStatus.CONFIRMED, kept.status());
        assertEquals("Kaution", onlyCase().title());
    }

    @Test
    void movingTheLastDocumentRemovesTheEmptyCaseAndSticks() {
        store("/a", NEW_CASE);
        assertTrue(repository.sort("/a", new Target(null, "Lindner", "Betriebskosten"), NOW));
        assertEquals("Betriebskosten", onlyCase().title());

        assertTrue(repository.sort("/a", Target.NONE, NOW));
        assertTrue(repository.cases().isEmpty());
        store("/a", NEW_CASE);
        assertTrue(repository.cases().isEmpty(), "a document taken out by hand must not come back");
        assertFalse(repository.sort("/a", new Target(999_999L, null, null), NOW));
    }

    @Test
    void vanishedDocumentsGoUnlessTheUserWorkedWithThemAndRenamesKeepEverything() {
        store("/untouched", NEW_CASE, pay(DUE));
        assertTrue(repository.removeUntouched("/untouched"));
        assertTrue(repository.cases().isEmpty());

        store("/a", NEW_CASE, pay(DUE));
        repository.updateObligation(onlyObligation("/a").id(), confirmed(Side.ME, "zahlen"));
        assertFalse(repository.removeUntouched("/a"));
        repository.rename("/a", "/b");
        assertEquals(ObligationStatus.CONFIRMED, onlyObligation("/b").status());
    }

    @Test
    void overviewCaseAndSource() {
        extract("/a");
        store("/a", NEW_CASE, pay(DUE));
        store("/b", Target.NONE);

        given().get("/counterpart/overview").then().statusCode(200)
                .body("obligations.due", contains("2026-07-31"))
                .body("obligations[0].status", equalTo("SUGGESTED"))
                .body("cases", hasSize(1))
                .body("unsorted.path", contains("/b"));
        given().get("/counterpart/cases/" + onlyCase().id()).then().statusCode(200)
                .body("documents[0].available", equalTo(true))
                .body("documents[0].references", contains("BK-1", "BK-2"));
        given().get("/counterpart/cases/999999").then().statusCode(404);
        int start = TEXT.indexOf("Bitte");
        given().queryParam("path", "/a").get("/counterpart/source").then().statusCode(200)
                .body("highlights[0].start", equalTo(start))
                .body("highlights[0].end", equalTo(TEXT.indexOf(".\nGruß")));
        given().queryParam("path", "/b").get("/counterpart/source").then().statusCode(404);
    }

    @Test
    void decisionsThroughTheApi() {
        store("/a", NEW_CASE, pay(DUE));
        long id = onlyObligation("/a").id();
        given().contentType(ContentType.JSON)
                .body(Map.of("side", "THEM", "action", "zurückzahlen", "due", "2026-08-05", "status", "CONFIRMED"))
                .put("/counterpart/obligations/" + id).then().statusCode(200)
                .body("side", equalTo("THEM")).body("due", equalTo("2026-08-05"));
        given().contentType(ContentType.JSON).body(Map.of("side", "ME")).put("/counterpart/obligations/" + id)
                .then().statusCode(400);

        given().contentType(ContentType.JSON).queryParam("path", "/a").body(Map.of("organisation", "Lindner", "title", "Neu"))
                .put("/counterpart/documents/case").then().statusCode(200).body("caseId", equalTo((int) onlyCase().id()));
        assertEquals("Neu", onlyCase().title());
        given().contentType(ContentType.JSON).body(Map.of("organisation", "Lindner", "title", " ", "closed", true))
                .put("/counterpart/cases/" + onlyCase().id()).then().statusCode(400);
        given().contentType(ContentType.JSON).body(Map.of("organisation", "Lindner", "title", "Neu", "closed", true))
                .put("/counterpart/cases/" + onlyCase().id()).then().statusCode(200).body("closed", equalTo(true));
    }

    @Test
    void switchedOffByDefault() {
        given().get("/counterpart/status").then().statusCode(200)
                .body("enabled", equalTo(false)).body("missing", nullValue());
        given().post("/counterpart/run").then().statusCode(409);
    }

    @Test
    void notesAndOwnObligationsKeepACaseAliveAndMoveWithAMerge() {
        store("/a", NEW_CASE, pay(DUE));
        long id = onlyCase().id();
        given().contentType(ContentType.JSON).body(Map.of("kind", "CALL", "date", "2026-07-22", "text", "Frau Seidel ruft zurück"))
                .post("/counterpart/cases/" + id + "/notes").then().statusCode(204);
        given().contentType(ContentType.JSON).body(Map.of("side", "THEM", "action", "zurückrufen", "due", "2026-07-24",
                        "status", "CONFIRMED", "amount", 12.5, "currency", "EUR"))
                .post("/counterpart/cases/" + id + "/obligations").then().statusCode(200)
                .body("path", nullValue()).body("caseId", equalTo((int) id)).body("organisation", equalTo("Lindner"));
        given().contentType(ContentType.JSON).body(Map.of("kind", "NOTE", "date", "2026-07-22", "text", " "))
                .post("/counterpart/cases/" + id + "/notes").then().statusCode(400);

        store("/b", new Target(null, "Lindner", "Betriebskosten"));
        repository.sort("/a", Target.NONE, NOW); // the case is empty now, but holds the user's own entries
        long other = repository.cases().stream().map(CaseView::id).filter(c -> c != id).findFirst().orElseThrow();
        given().contentType(ContentType.JSON).body(Map.of("into", other)).post("/counterpart/cases/" + id + "/merge")
                .then().statusCode(204);
        given().contentType(ContentType.JSON).body(Map.of("into", other)).post("/counterpart/cases/" + other + "/merge")
                .then().statusCode(400);

        assertEquals("Betriebskosten", onlyCase().title());
        var detail = given().get("/counterpart/cases/" + other).then().statusCode(200)
                .body("notes.text", contains("Frau Seidel ruft zurück")).body("obligations.action", contains("zurückrufen"))
                .extract().jsonPath();
        given().delete("/counterpart/notes/" + detail.getLong("notes[0].id")).then().statusCode(204);
        given().delete("/counterpart/obligations/" + detail.getLong("obligations[0].id")).then().statusCode(204);
        given().delete("/counterpart/obligations/" + onlyObligation("/a").id()).then().statusCode(404);
    }

    @Test
    void correctingTheAuthorTurnsSuggestionsAroundAndSticks() {
        store("/a", NEW_CASE, pay(DUE));
        given().contentType(ContentType.JSON).queryParam("path", "/a").body(Map.of("writtenByMe", true))
                .put("/counterpart/documents/author").then().statusCode(204);
        assertEquals(Side.THEM, onlyObligation("/a").side());
        assertEquals(true, repository.authorSetByUser("/a").orElseThrow());
        repository.setAuthor("/a", true);
        assertEquals(Side.THEM, onlyObligation("/a").side());
    }

    @Test
    void doneDatesAreKeptAndClosedCasesLeaveListsAndCalendar() {
        store("/a", NEW_CASE, pay(DUE));
        long id = onlyObligation("/a").id();
        Map<String, Object> update = new java.util.HashMap<>(Map.of("side", "ME", "action", "zahlen", "due", "2026-07-31",
                "status", "DONE", "doneOn", "2026-08-02"));
        given().contentType(ContentType.JSON).body(update).put("/counterpart/obligations/" + id).then().body("doneOn", equalTo("2026-08-02"));
        update.putAll(Map.of("status", "CONFIRMED", "firstDue", "2026-07-20"));
        given().contentType(ContentType.JSON).body(update).put("/counterpart/obligations/" + id).then()
                .body("doneOn", nullValue()).body("firstDue", equalTo("2026-07-20"));
        update.put("amount", 5);
        given().contentType(ContentType.JSON).body(update).put("/counterpart/obligations/" + id).then().statusCode(400);

        assertTrue(given().get("/counterpart/calendar.ics").then().statusCode(200).extract().asString().contains("20260731"));
        repository.updateCase(onlyCase().id(), "Lindner", "Kaution", true, NOW);
        assertFalse(given().get("/counterpart/calendar.ics").asString().contains("VEVENT"));
        given().get("/counterpart/overview").then().body("obligations", hasSize(0));
    }

    @Test
    void historyRemembersWhenADocumentTurnedUpAndCountsSentLetters() {
        store("/a", NEW_CASE, pay(DUE));
        long id = onlyCase().id();
        repository.store(new Analysed("/a", "hash2", 2, LocalDate.of(2026, 7, 21), false, "Mahnung", List.of(), NEW_CASE, List.of()), NOW.plusSeconds(3600));
        repository.addNote(id, NoteKind.LETTER, LocalDate.of(2026, 7, 30), "Brief", NOW);
        repository.addNote(id, NoteKind.CALL, LocalDate.of(2026, 7, 31), "Anruf", NOW);

        var letters = repository.letters();
        assertEquals(2, letters.size());
        assertEquals(NOW, letters.getFirst().seenAt());
        assertTrue(letters.getLast().mine());
        given().get("/counterpart/history").then().statusCode(200)
                .body("events", hasSize(2)).body("cases", hasSize(1)).body("obligations", hasSize(0));
    }

    @Test
    void bundleHoldsTheOriginalsAndAnIndex() throws Exception {
        java.nio.file.Path file = java.nio.file.Files.createTempFile("quanta-bundle", ".txt");
        try {
            java.nio.file.Files.writeString(file, TEXT);
            extract(file.toString());
            store(file.toString(), NEW_CASE, pay(DUE));
            store("/gone", new Target(onlyCase().id(), null, null));
            repository.updateObligation(onlyObligation(file.toString()).id(), confirmed(Side.ME, "zahlen"));
            byte[] zip = given().get("/counterpart/cases/" + onlyCase().id() + "/bundle.zip").then().statusCode(200)
                    .contentType("application/zip").extract().asByteArray();
            Map<String, String> entries = new java.util.HashMap<>();
            try (var in = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(zip))) {
                for (var e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
                    entries.put(e.getName(), new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                }
            }
            assertEquals(2, entries.size());
            String index = entries.remove("00 index.txt");
            assertTrue(index.contains("SHA-256") && index.contains("no longer there") && index.contains("zahlen"), index);
            assertEquals(TEXT, entries.values().iterator().next());
        } finally {
            java.nio.file.Files.delete(file);
        }
        given().get("/counterpart/cases/999999/bundle.zip").then().statusCode(404);
    }

    @Test
    void askingNeedsAQuestionAndACase() {
        given().contentType(ContentType.JSON).body("{\"question\":\" \"}").post("/counterpart/cases/1/ask").then().statusCode(400);
        given().contentType(ContentType.JSON).body("{\"question\":\"Was ist offen?\"}").post("/counterpart/cases/999999/ask").then().statusCode(404);
        given().post("/counterpart/cases/999999/check").then().statusCode(404);
    }

    private static java.util.Optional<ContractFinder.Found> contract(String name) {
        var terms = new ContractTerms(LocalDate.of(2025, 4, 1), null, java.time.Period.ofMonths(24), java.time.Period.ofMonths(3),
                java.time.Period.ofMonths(12), ContractTerms.Continuation.RENEWS, ContractTerms.CancelTo.ANY_DAY);
        return java.util.Optional.of(new ContractFinder.Found("Strom AG", name, terms, new Money(new java.math.BigDecimal("30.00"), "EUR"),
                ContractFinder.Every.MONTH, List.of("Bitte zahlen Sie bis zum 31.07.2026.")));
    }

    private static final String UPDATE = """
            {"organisation": "Strom AG", "name": "Strom", "startsOn": "2025-04-01", "term": "P24M", "notice": "%s", "renewal": "%s",
             "continuation": "RENEWS", "cancelTo": "ANY_DAY", "amount": 30, "currency": "EUR", "every": "MONTH", "status": "%s"}""";

    @Test
    void aFoundContractIsASuggestionUntilConfirmedAndThenSurvivesANewAnalysis() {
        extract("/a");
        store("/a", NEW_CASE);
        contracts.store("/a", contract("Alt"), NOW);
        contracts.store("/a", contract("Strom"), NOW);
        String today = "/counterpart/contracts?today=2026-10-01";
        int id = given().get(today).then().statusCode(200).body("name", contains("Strom")).body("[0].status", equalTo("SUGGESTED"))
                .body("[0].outlook.cancelBy", equalTo("2026-12-31")).body("[0].outlook.endsOn", equalTo("2027-03-31"))
                .body("[0].caseId", equalTo((int) onlyCase().id())).extract().path("[0].id");
        given().get("/counterpart/source?path=/a").then().statusCode(200).body("highlights.obligationId", contains(-id));
        assertFalse(given().get("/counterpart/calendar.ics").asString().contains("Last day to cancel"), "suggestions are no dates");

        given().contentType(ContentType.JSON).body(UPDATE.formatted("P1M", "P12M", "CONFIRMED")).put("/counterpart/contracts/" + id + "?today=2026-10-01")
                .then().statusCode(200).body("outlook.cancelBy", equalTo("2027-02-28"));
        contracts.store("/a", contract("Neu"), NOW);
        given().get(today).then().body("name", contains("Strom")).body("[0].notice", equalTo("P1M"));
        assertTrue(given().get("/counterpart/calendar.ics").asString().contains("Last day to cancel"));

        store("/b", new Target(onlyCase().id(), null, null));
        contracts.store("/b", java.util.Optional.of(new ContractFinder.Found("Strom AG", "Kopie", contracts.find(id).orElseThrow().terms(), null, null, List.of())), NOW);
        given().get(today).then().body("name", contains("Strom"));

        assertFalse(repository.removeUntouched("/a"), "the file is gone, the decision stays");
        given().get(today).then().body("name", contains("Strom"));
        given().delete("/counterpart/contracts/" + id).then().statusCode(404); // only own entries can be deleted
    }

    @Test
    void contractsCanBeAddedCancelledAndDeletedByHand() {
        int id = given().contentType(ContentType.JSON).body(UPDATE.formatted("P3M", "P12M", "CONFIRMED")).post("/counterpart/contracts?today=2026-10-01")
                .then().statusCode(200).body("path", nullValue()).extract().path("id");
        given().contentType(ContentType.JSON).body(UPDATE.formatted("P3M", "P12M", "CANCELLED")).put("/counterpart/contracts/" + id)
                .then().statusCode(200).body("cancelledOn", equalTo(LocalDate.now().toString()));
        for (String bad : List.of(UPDATE.formatted("3 months", "P12M", "CONFIRMED"), UPDATE.formatted("P3M", "", "CONFIRMED"), UPDATE.formatted("P-3M", "P12M", "CONFIRMED"), "{}")) {
            given().contentType(ContentType.JSON).body(bad).post("/counterpart/contracts").then().statusCode(400);
        }
        given().get("/counterpart/contracts?today=tomorrow").then().statusCode(400);
        given().delete("/counterpart/contracts/" + id).then().statusCode(204);
        given().get("/counterpart/contracts").then().body("", hasSize(0));
    }
}
