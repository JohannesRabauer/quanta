package dev.rabauer.quanta.backend.storage;

import dev.rabauer.quanta.backend.PostgresTestResource;
import dev.rabauer.quanta.backend.extraction.Extraction;
import dev.rabauer.quanta.backend.extraction.ExtractionListItem;
import dev.rabauer.quanta.backend.extraction.ExtractionRepository;
import dev.rabauer.quanta.backend.extraction.ExtractionStatus;
import dev.rabauer.quanta.backend.extraction.FullTextHit;
import dev.rabauer.quanta.backend.resources.TagCount;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.jooq.DSLContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static dev.rabauer.quanta.backend.jooq.Tables.EXTRACTION;
import static dev.rabauer.quanta.backend.jooq.Tables.FILE_METADATA;
import static org.junit.jupiter.api.Assertions.*;

/** The SQL of the jOOQ repositories, run against a real (Testcontainers) Postgres migrated by Flyway. */
@QuarkusTest
@QuarkusTestResource(PostgresTestResource.class)
class RepositoriesIT {

    @Inject
    ExtractionRepository extractions;

    @Inject
    FileMetadataRepository metadata;

    @Inject
    FullTextSearchRepository fullText;

    @Inject
    DSLContext dsl;

    @BeforeEach
    void clean() {
        QuarkusTransaction.requiringNew().run(() -> {
            dsl.deleteFrom(EXTRACTION).execute();
            dsl.deleteFrom(FILE_METADATA).execute();
        });
    }

    private static Extraction extraction(String path, String text) {
        Extraction e = new Extraction();
        e.sourcePath = path;
        e.relativePath = path.substring(1);
        e.status = ExtractionStatus.DONE;
        e.method = "TIKA";
        e.text = text;
        e.sourceLastModified = 42L;
        e.extractedAt = Instant.parse("2026-01-02T03:04:05.123456Z");
        return e;
    }

    // ------------------------------------------------------------ extraction

    @Test
    void extractionSave_insertsThenUpdatesAndKeepsTextHash() {
        Extraction e = extraction("/a.txt", "hello");
        e.pageCount = 3;
        extractions.save(e);

        Extraction loaded = extractions.findById("/a.txt");
        assertEquals("hello", loaded.text);
        assertEquals(3, loaded.pageCount);
        assertEquals(ExtractionStatus.DONE, loaded.status);
        assertEquals(Instant.parse("2026-01-02T03:04:05.123456Z"), loaded.extractedAt);
        assertNotNull(loaded.textSha256);
        String firstHash = loaded.textSha256;

        loaded.text = "changed";
        loaded.status = ExtractionStatus.FAILED;
        loaded.error = "boom";
        loaded.pageCount = null;
        extractions.save(loaded);

        Extraction updated = extractions.findById("/a.txt");
        assertEquals("changed", updated.text);
        assertEquals(ExtractionStatus.FAILED, updated.status);
        assertEquals("boom", updated.error);
        assertNull(updated.pageCount);
        assertNotNull(updated.textSha256);
        assertNotEquals(firstHash, updated.textSha256);
        assertEquals(1, extractions.listRefs().size());
    }

    @Test
    void extractionRekey_movesRowToNewKeyAtomically() {
        extractions.save(extraction("/old.txt", "same text"));
        extractions.save(extraction("/other.txt", "other"));

        Extraction row = extractions.findById("/old.txt");
        row.sourcePath = "/new.txt";
        row.relativePath = "new.txt";
        extractions.rekey("/old.txt", row);

        assertNull(extractions.findById("/old.txt"));
        assertEquals("same text", extractions.findById("/new.txt").text);
        assertEquals(2, extractions.listRefs().size());
    }

    @Test
    void extractionRekey_rollsBackWholeTransactionOnFailure() {
        extractions.save(extraction("/old.txt", "t"));
        Extraction broken = extraction("/new.txt", "t");
        broken.status = null; // violates NOT NULL on status -> the delete of the old key must roll back too
        assertThrows(RuntimeException.class, () -> extractions.rekey("/old.txt", broken));
        assertNotNull(extractions.findById("/old.txt"));
        assertNull(extractions.findById("/new.txt"));
    }

    @Test
    void extractionListAndCountByStatus() {
        Extraction failed = extraction("/f.txt", null);
        failed.status = ExtractionStatus.FAILED;
        failed.extractedAt = Instant.parse("2026-02-01T00:00:00Z");
        Extraction conflict = extraction("/c.txt", null);
        conflict.status = ExtractionStatus.CONFLICT;
        conflict.extractedAt = null;
        extractions.save(failed);
        extractions.save(conflict);
        extractions.save(extraction("/d.txt", "x"));

        List<ExtractionListItem> items = extractions.listByStatus(
                Set.of(ExtractionStatus.FAILED, ExtractionStatus.CONFLICT), 10);
        assertEquals(List.of("/f.txt", "/c.txt"), items.stream().map(ExtractionListItem::sourcePath).toList());

        Map<ExtractionStatus, Long> counts = extractions.countByStatus();
        assertEquals(1L, counts.get(ExtractionStatus.FAILED));
        assertEquals(1L, counts.get(ExtractionStatus.DONE));
        assertEquals(0L, counts.get(ExtractionStatus.SKIPPED));
    }

    @Test
    void extractionRemove_deletesRow() {
        extractions.save(extraction("/a.txt", "x"));
        extractions.remove("/a.txt");
        assertNull(extractions.findById("/a.txt"));
    }

    // ------------------------------------------------------------ full text

    @Test
    void fullTextSearch_ranksAndMatchesGermanAndEnglishStems() {
        extractions.save(extraction("/bigfoot.txt", "Bigfoot is a cryptid. Bigfoot sightings: Bigfoot again."));
        extractions.save(extraction("/guide.txt", "A guide that mentions bigfoot once among many other words."));
        extractions.save(extraction("/haeuser.txt", "Die Häuser am Fluss sind alt."));
        extractions.save(extraction("/none.txt", "Nothing relevant here."));

        List<FullTextHit> hits = extractions.searchFullText("bigfoot", 10);
        assertEquals(List.of("/bigfoot.txt", "/guide.txt"), hits.stream().map(FullTextHit::sourcePath).toList());
        assertEquals(42L, hits.get(0).lastModified());
        assertEquals(1, extractions.searchFullText("bigfoot", 1).size());

        // German stemming: "Haus" matches "Häuser"
        assertEquals(List.of("/haeuser.txt"),
                extractions.searchFullText("Haus", 10).stream().map(FullTextHit::sourcePath).toList());
        assertTrue(extractions.searchFullText("unmatchable", 10).isEmpty());
    }

    @Test
    void fullTextSearchWithHeadline_returnsMarkedExcerptAndRespectsLimit() {
        extractions.save(extraction("/bigfoot.txt", "# Cryptids\n\nBigfoot is a large ape-like creature."));
        extractions.save(extraction("/guide.txt", "Short guide to bigfoot."));

        List<FullTextSearchRepository.Match> matches = fullText.search("bigfoot", 10);
        assertEquals(2, matches.size());
        assertTrue(matches.get(0).rank() >= matches.get(1).rank());
        assertTrue(matches.get(0).headline().contains("<mark>"), matches.get(0).headline());
        assertEquals(1, fullText.search("bigfoot", 1).size());
        assertTrue(fullText.search("  ", 10).isEmpty());
    }

    @Test
    void fullTextSearch_usesQueryWithSpecialCharactersSafely() {
        extractions.save(extraction("/a.txt", "O'Brien said \"hello\" & goodbye"));
        assertDoesNotThrow(() -> extractions.searchFullText("O'Brien \" & | ! ( ) :*", 10));
        assertDoesNotThrow(() -> fullText.search("O'Brien \" & | ! ( ) :*", 10));
    }

    // ------------------------------------------------------------ file metadata

    @Test
    void keywordSearch_matchesSummaryAndTags() {
        metadata.persist(new FileMetadata("/docs/invoice.pdf", 1L, "Quarterly invoice", "finance", ""));
        metadata.persist(new FileMetadata("/docs/notes.txt", 1L, "Meeting notes", "work", ""));
        metadata.persist(new FileMetadata("/docs/cartography.txt", 1L, "Maps", "geography", ""));

        assertEquals(List.of("/docs/invoice.pdf"), metadata.searchByKeyword("invoice", 10));
        assertEquals(List.of("/docs/notes.txt"), metadata.searchByKeyword("work", 10));
        assertEquals(List.of("/docs/cartography.txt"), metadata.searchByKeyword("geography", 10));
        assertTrue(metadata.searchByKeyword("nomatch", 10).isEmpty());
        assertTrue(metadata.searchByKeyword("  ", 10).isEmpty());
        assertTrue(metadata.searchByKeyword("invoice", 0).isEmpty());
    }

    @Test
    void ensureMarkIndexedAndMove_keepMetadataSemantics() {
        FileMetadata ensured = metadata.ensure("/a.txt");
        assertEquals("/a.txt", ensured.getPath());
        assertNull(ensured.getSummary());
        assertSame(null, metadata.ensure("/a.txt").getSummary()); // ensure is idempotent

        metadata.markIndexed("/a.txt", "hash", "thash", 99L, "  A summary ", "Tag1,tag2", "rel", 3);
        FileMetadata indexed = metadata.findById("/a.txt");
        assertEquals("A summary", indexed.getSummary());
        assertEquals("hash", indexed.getContentSha256());
        assertEquals("thash", indexed.getIndexedTextSha256());
        assertEquals(99L, indexed.getLastModified());
        assertEquals(3, indexed.getIndexVersion());

        // ensure must not wipe an indexed row
        assertEquals("A summary", metadata.ensure("/a.txt").getSummary());

        FileMetadata moved = metadata.move("/a.txt", "/b.txt", "h2", "t2", 100L);
        assertEquals("/b.txt", moved.getPath());
        assertNull(metadata.findById("/a.txt"));
        FileMetadata stored = metadata.findById("/b.txt");
        assertEquals("A summary", stored.getSummary());
        assertEquals(indexed.getTags(), stored.getTags());
        assertEquals(3, stored.getIndexVersion());
        assertEquals("h2", stored.getContentSha256());
        assertEquals("t2", stored.getIndexedTextSha256());
        assertEquals(100L, stored.getLastModified());

        assertNull(metadata.move("/unknown", "/x", "h", "t", 1L));
        assertEquals(1, metadata.listAll().size());
    }

    @Test
    void updateTagsFindByTagDeleteAndTagCounts() {
        metadata.persist(new FileMetadata("/a.txt", 0L, "A", "Finance, tax", ""));
        metadata.persist(new FileMetadata("/b.txt", 0L, "B", "finance", ""));
        metadata.persist(new FileMetadata("/c.txt", 0L, "C", null, ""));
        metadata.persist(new FileMetadata("/d.txt", 0L, "D", "financial", ""));

        assertEquals(List.of(new TagCount("Finance", 2), new TagCount("financial", 1), new TagCount("tax", 1)),
                metadata.tagCounts());

        assertEquals(List.of("/a.txt", "/b.txt"),
                metadata.findByTag("FINANCE").stream().map(FileMetadata::getPath).sorted().toList());
        assertTrue(metadata.findByTag("fin").isEmpty()); // LIKE candidate, but exact tag match required
        assertTrue(metadata.findByTag(" ").isEmpty());

        assertTrue(metadata.updateTags("/c.txt", "new, Tags"));
        assertEquals("new, Tags", metadata.findById("/c.txt").getTags());
        assertFalse(metadata.updateTags("/missing", "x"));

        metadata.deleteByPath("/a.txt");
        assertNull(metadata.findById("/a.txt"));
        assertTrue(metadata.findByIdOptional("/a.txt").isEmpty());
        assertEquals(3, metadata.listAll().size());
    }

    // ------------------------------------------------------------ configuration / plans

    @Test
    void dslContextUsesTheConfiguredSettings() {
        assertEquals(org.jooq.SQLDialect.POSTGRES, dsl.dialect());
        assertFalse(dsl.settings().isRenderSchema());
        assertEquals("select extraction.source_path from extraction",
                dsl.select(EXTRACTION.SOURCE_PATH).from(EXTRACTION).getSQL());
    }

    @Test
    void fullTextQueryCanUseTheGinIndex() {
        extractions.save(extraction("/a.txt", "some text"));
        org.jooq.Field<Object> vector = PgTextSearch.vector(PgTextSearch.orEmpty(EXTRACTION.TEXT));
        String plan = QuarkusTransaction.requiringNew().call(() -> {
            dsl.execute("set local enable_seqscan = off");
            return dsl.explain(dsl.select(EXTRACTION.SOURCE_PATH).from(EXTRACTION)
                    .where(PgTextSearch.matches(vector, PgTextSearch.query("text")))).plan();
        });
        assertTrue(plan.contains("extraction_text_fts"), plan);
    }

    // ------------------------------------------------------------ transactions

    @Test
    void jooqJoinsTheNarayanaTransaction_rollbackDiscardsWrites() {
        assertThrows(IllegalStateException.class, () -> QuarkusTransaction.requiringNew().run(() -> {
            extractions.save(extraction("/tx.txt", "x"));
            metadata.persist(new FileMetadata("/tx.txt", 0L, "s", "t", ""));
            throw new IllegalStateException("rollback");
        }));
        assertNull(extractions.findById("/tx.txt"));
        assertNull(metadata.findById("/tx.txt"));

        QuarkusTransaction.requiringNew().run(() -> {
            extractions.save(extraction("/tx.txt", "x"));
            metadata.persist(new FileMetadata("/tx.txt", 0L, "s", "t", ""));
        });
        assertNotNull(extractions.findById("/tx.txt"));
        assertNotNull(metadata.findById("/tx.txt"));
    }
}
