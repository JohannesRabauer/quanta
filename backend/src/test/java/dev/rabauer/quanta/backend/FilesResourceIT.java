package dev.rabauer.quanta.backend;

import dev.rabauer.quanta.backend.services.ChunkHit;
import dev.rabauer.quanta.backend.services.EmbeddingService;
import dev.rabauer.quanta.backend.storage.FileMetadata;
import dev.rabauer.quanta.backend.storage.FileMetadataRepository;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.InjectMock;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@QuarkusTest
@QuarkusTestResource(PostgresTestResource.class)
class FilesResourceIT {

    @InjectMock
    EmbeddingService embeddingService;

    @Inject
    FileMetadataRepository fileMetadataRepository;

    @BeforeEach
    void setUp() {
        QuarkusTransaction.requiringNew().run(() -> fileMetadataRepository.deleteAll());
    }

    /** Vector search stub that, like the store, honours the path restriction pushed down by the filters. */
    private void stubVector(String query, String... paths) {
        List<ChunkHit> hits = new java.util.ArrayList<>();
        for (int i = 0; i < paths.length; i++) {
            hits.add(new ChunkHit(paths[i], null, i, "chunk of " + paths[i], 0.9 - i * 0.05));
        }
        when(embeddingService.searchChunks(eq(query), anyInt(), anyDouble(), any())).thenAnswer(inv -> {
            java.util.Collection<String> only = inv.getArgument(3);
            return hits.stream().filter(h -> only == null || only.contains(h.path())).toList();
        });
    }

    private void persist(FileMetadata... entities) {
        QuarkusTransaction.requiringNew().run(() -> {
            for (FileMetadata e : entities) {
                fileMetadataRepository.persist(e);
            }
        });
    }

    @Test
    void searchFiles_returnsMatchingFiles() {
        persist(
                new FileMetadata("/docs/report.pdf", 1234L, "Annual report", "finance", ""),
                new FileMetadata("/docs/notes.txt", 0L, "Meeting notes", "work", "")
        );
        stubVector("report", "/docs/report.pdf");

        given()
                .queryParam("prompt", "report")
                .when().get("/searchFiles")
                .then()
                .statusCode(200)
                .body("$.size()", is(1))
                .body("[0].name", is("report.pdf"))
                .body("[0].path", is("/docs/report.pdf"))
                .body("[0].lastModified", is(1234))
                .body("[0].summary", is("Annual report"));
    }

    @Test
    void searchFiles_returnsEmpty_whenNoEmbeddingMatches() {
        persist(new FileMetadata("/docs/report.pdf", 0L, "Annual report", "finance", ""));
        stubVector("unrelated");

        given()
                .queryParam("prompt", "unrelated")
                .when().get("/searchFiles")
                .then()
                .statusCode(200)
                .body("$.size()", is(0));
    }

    @Test
    void searchFiles_returnsMultipleResults_inEmbeddingOrder() {
        persist(
                new FileMetadata("/a.txt", 0L, "Summary A", "tag-a", ""),
                new FileMetadata("/b.txt", 0L, "Summary B", "tag-b", "")
        );
        stubVector("query", "/b.txt", "/a.txt");

        given()
                .queryParam("prompt", "query")
                .when().get("/searchFiles")
                .then()
                .statusCode(200)
                .body("$.size()", is(2))
                .body("[0].path", is("/b.txt"))
                .body("[1].path", is("/a.txt"));
    }

    @Test
    void searchByTag_returnsFilesMatchingTag() {
        persist(
                new FileMetadata("/docs/invoice.pdf", 0L, "Invoice Q1", "finance,billing", ""),
                new FileMetadata("/docs/notes.txt", 0L, "Meeting notes", "work", "")
        );

        given()
                .queryParam("tag", "finance")
                .when().get("/searchByTag")
                .then()
                .statusCode(200)
                .body("$.size()", is(1))
                .body("[0].path", is("/docs/invoice.pdf"))
                .body("[0].summary", is("Invoice Q1"));
    }

    @Test
    void searchFiles_returnsBadRequest_whenPromptIsBlank() {
        given()
                .queryParam("prompt", "   ")
                .when().get("/searchFiles")
                .then()
                .statusCode(400);
    }

    @Test
    void searchFiles_appliesExtensionFilter() {
        persist(
                new FileMetadata("/docs/report.pdf", 0L, "Quarterly report", "finance", ""),
                new FileMetadata("/docs/report.txt", 0L, "Quarterly report", "finance", "")
        );
        stubVector("report", "/docs/report.pdf", "/docs/report.txt");

        given()
                .queryParam("prompt", "report")
                .queryParam("extension", "pdf")
                .when().get("/searchFiles")
                .then()
                .statusCode(200)
                .body("$.size()", is(1))
                .body("[0].path", is("/docs/report.pdf"));
    }

    @Test
    void searchFiles_appliesModifiedAfterFilter() {
        persist(
                new FileMetadata("/docs/old.txt", 1000L, "Old notes", "work", ""),
                new FileMetadata("/docs/new.txt", 9000L, "New notes", "work", "")
        );
        stubVector("notes", "/docs/old.txt", "/docs/new.txt");

        given()
                .queryParam("prompt", "notes")
                .queryParam("modifiedAfter", 5000L)
                .when().get("/searchFiles")
                .then()
                .statusCode(200)
                .body("$.size()", is(1))
                .body("[0].path", is("/docs/new.txt"));
    }

    @Test
    void searchByTag_matchesExactTags_caseInsensitively() {
        persist(
                new FileMetadata("/docs/invoice.pdf", 0L, "Invoice Q1", "Finance, Billing", ""),
                new FileMetadata("/docs/cartography.txt", 0L, "Maps", "cartography", "")
        );

        given()
                .queryParam("tag", "finance")
                .when().get("/searchByTag")
                .then()
                .statusCode(200)
                .body("$.size()", is(1))
                .body("[0].path", is("/docs/invoice.pdf"));
    }

    @Test
    void searchByTag_returnsEmpty_whenNoFilesMatchTag() {
        persist(new FileMetadata("/docs/report.pdf", 0L, "Annual report", "finance", ""));

        given()
                .queryParam("tag", "nonexistent")
                .when().get("/searchByTag")
                .then()
                .statusCode(200)
                .body("$.size()", is(0));
    }

    @Test
    void updateTags_persistsNewTagsToDatabase() {
        persist(new FileMetadata("/docs/report.pdf", 0L, "Annual report", "finance", ""));

        given()
                .queryParam("path", "/docs/report.pdf")
                .body("finance,updated")
                .when().post("/updateTags")
                .then()
                .statusCode(204);

        QuarkusTransaction.requiringNew().run(() -> {
            FileMetadata updated = fileMetadataRepository.findById("/docs/report.pdf");
            assert updated != null;
            assert updated.getTags().equals("finance, updated");
        });
    }

    @Test
    void tags_countsTagsCaseInsensitively_mostUsedFirst() {
        persist(
                new FileMetadata("/a.txt", 0L, "A", "Finance, tax", ""),
                new FileMetadata("/b.txt", 0L, "B", "finance", ""),
                new FileMetadata("/c.txt", 0L, "C", null, "")
        );

        given()
                .when().get("/tags")
                .then()
                .statusCode(200)
                .body("$.size()", is(2))
                .body("[0].tag", is("Finance"))
                .body("[0].count", is(2))
                .body("[1].tag", is("tax"))
                .body("[1].count", is(1));
    }

    @Test
    void metadata_returnsFile_or404() {
        persist(new FileMetadata("/docs/report.pdf", 1234L, "Annual report", "finance", "budget"));

        given()
                .queryParam("path", "/docs/report.pdf")
                .when().get("/files/metadata")
                .then()
                .statusCode(200)
                .body("name", is("report.pdf"))
                .body("relations", is("budget"));

        given()
                .queryParam("path", "/docs/missing.pdf")
                .when().get("/files/metadata")
                .then()
                .statusCode(404);
    }

    @Test
    void original_refusesPathsQuantaDoesNotKnow() {
        given()
                .queryParam("path", System.getProperty("java.io.tmpdir"))
                .when().get("/files/original")
                .then()
                .statusCode(404);
    }

    @Test
    void extractionFiles_rejectsUnknownStatus() {
        given()
                .queryParam("status", "BOGUS")
                .when().get("/extraction/files")
                .then()
                .statusCode(400);
    }

    @Test
    void updateTags_returnsNotFound_whenFileDoesNotExist() {
        given()
                .queryParam("path", "/docs/missing.pdf")
                .body("finance")
                .when().post("/updateTags")
                .then()
                .statusCode(404);
    }
}
