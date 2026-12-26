package dev.rabauer.quanta.backend.counterpart;

import dev.rabauer.quanta.backend.PostgresTestResource;
import dev.rabauer.quanta.backend.counterpart.CounterpartRepository.Analysed;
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
    ExtractionRepository extractions;

    @Inject
    DSLContext dsl;

    @BeforeEach
    void clean() {
        QuarkusTransaction.requiringNew().run(() -> {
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
        return new NewObligation(Side.ME, "zahlen", due, "Bitte zahlen Sie bis zum 31.07.2026");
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
        repository.updateObligation(o.id(), Side.THEM, "geprüft", DUE, ObligationStatus.CONFIRMED);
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
        repository.updateObligation(onlyObligation("/a").id(), Side.ME, "zahlen", DUE, ObligationStatus.CONFIRMED);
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
                .put("/counterpart/documents/case").then().statusCode(204);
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
}
