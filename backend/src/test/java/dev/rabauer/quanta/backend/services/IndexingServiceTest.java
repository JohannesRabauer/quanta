package dev.rabauer.quanta.backend.services;

import dev.rabauer.quanta.backend.extraction.Extraction;
import dev.rabauer.quanta.backend.extraction.ExtractionRef;
import dev.rabauer.quanta.backend.extraction.ExtractionRepository;
import dev.rabauer.quanta.backend.extraction.ExtractionStatus;
import dev.rabauer.quanta.backend.storage.FileMetadata;
import dev.rabauer.quanta.backend.storage.FileMetadataRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class IndexingServiceTest {

    private ExtractionRepository extractionRepository;
    private FileMetadataRepository fileMetadataRepository;
    private EmbeddingService embeddingService;
    private DocumentAnalysisService analysisService;
    private IndexingService service;

    @BeforeEach
    void setUp() {
        extractionRepository = mock(ExtractionRepository.class);
        fileMetadataRepository = mock(FileMetadataRepository.class);
        embeddingService = mock(EmbeddingService.class);
        analysisService = mock(DocumentAnalysisService.class);
        service = new IndexingService();
        service.extractionRepository = extractionRepository;
        service.fileMetadataRepository = fileMetadataRepository;
        service.embeddingService = embeddingService;
        service.documentAnalysisService = analysisService;
        service.analysisMaxChars = 10_000;
    }

    private static ExtractionRef ref(String path, String hash, ExtractionStatus status) {
        return new ExtractionRef(path, hash, status, null, null);
    }

    private static FileMetadata meta(String path, String hash) {
        FileMetadata m = new FileMetadata(path, 1L, "s", "t", "r");
        m.setContentSha256(hash);
        m.setIndexVersion(IndexingService.INDEX_VERSION);
        return m;
    }

    private static Extraction extraction(String path, String hash, String text) {
        Extraction e = new Extraction();
        e.sourcePath = path;
        e.contentSha256 = hash;
        e.text = text;
        e.status = ExtractionStatus.DONE;
        e.sourceLastModified = 42L;
        return e;
    }

    @Test
    void plan_selectsNewAndChangedDoneAndConflictRows_only() {
        var plan = IndexingService.plan(
                List.of(ref("/new", "h1", ExtractionStatus.DONE),
                        ref("/same", "h2", ExtractionStatus.DONE),
                        ref("/changed", "h4", ExtractionStatus.CONFLICT),
                        ref("/failed", "h5", ExtractionStatus.FAILED),
                        ref("/nohash", null, ExtractionStatus.DONE)),
                List.of(meta("/same", "h2"), meta("/changed", "old"), meta("/failed", "h0")));

        assertEquals(List.of("/new", "/changed"), plan.toIndex().stream().map(ExtractionRef::sourcePath).toList());
        assertTrue(plan.toDelete().isEmpty(), "FAILED rows keep their metadata");
        assertTrue(plan.renames().isEmpty());
    }

    @Test
    void plan_sameSourceHashButDifferentTextHash_isReindexed() {
        FileMetadata m = meta("/a", "h");
        m.setIndexedTextSha256("t1");
        var changed = IndexingService.plan(
                List.of(new ExtractionRef("/a", "h", ExtractionStatus.DONE, null, "t2")), List.of(m));
        assertEquals(1, changed.toIndex().size());
        var same = IndexingService.plan(
                List.of(new ExtractionRef("/a", "h", ExtractionStatus.DONE, null, "t1")), List.of(m));
        assertTrue(same.toIndex().isEmpty());
    }

    @Test
    void plan_unknownTextHash_fallsBackToSourceHash() {
        FileMetadata m = meta("/a", "h");
        var noExtractionHash = IndexingService.plan(
                List.of(new ExtractionRef("/a", "h", ExtractionStatus.DONE, null, null)), List.of(m));
        assertTrue(noExtractionHash.toIndex().isEmpty());
        var noIndexedHash = IndexingService.plan(
                List.of(new ExtractionRef("/a", "h", ExtractionStatus.DONE, null, "t")), List.of(m));
        assertTrue(noIndexedHash.toIndex().isEmpty());
    }

    @Test
    void plan_legacyMetadataWithoutHash_isReindexed() {
        var plan = IndexingService.plan(List.of(ref("/a", "h", ExtractionStatus.DONE)), List.of(meta("/a", null)));
        assertEquals(1, plan.toIndex().size());
    }

    @Test
    void plan_deletesMetadataWithoutExtractionOrWithUnsupportedRow() {
        var plan = IndexingService.plan(
                List.of(ref("/unsupported", null, ExtractionStatus.UNSUPPORTED)),
                List.of(meta("/gone", "x"), meta("/unsupported", "y")));

        assertEquals(List.of("/gone", "/unsupported"), plan.toDelete());
    }

    @Test
    void plan_detectsRename_bySameHash_andDoesNotDeleteOrReindex() {
        var plan = IndexingService.plan(
                List.of(ref("/new/name.pdf", "h", ExtractionStatus.DONE)),
                List.of(meta("/old/name.pdf", "h")));

        assertEquals(1, plan.renames().size());
        assertEquals("/old/name.pdf", plan.renames().get(0).oldPath());
        assertEquals("/new/name.pdf", plan.renames().get(0).target().sourcePath());
        assertTrue(plan.toIndex().isEmpty());
        assertTrue(plan.toDelete().isEmpty());
    }

    @Test
    void plan_oneOrphanServesOnlyOneRename() {
        var plan = IndexingService.plan(
                List.of(ref("/c1", "h", ExtractionStatus.DONE), ref("/c2", "h", ExtractionStatus.DONE)),
                List.of(meta("/old", "h")));

        assertEquals(1, plan.renames().size());
        assertEquals(1, plan.toIndex().size());
    }

    @Test
    void plan_outdatedIndexVersion_isReindexed_evenWithSameHashes() {
        FileMetadata current = meta("/current", "h");
        FileMetadata old = meta("/old", "h");
        old.setIndexVersion(IndexingService.INDEX_VERSION - 1);
        FileMetadata unversioned = meta("/unversioned", "h");
        unversioned.setIndexVersion(null);

        var plan = IndexingService.plan(
                List.of(ref("/current", "h", ExtractionStatus.DONE), ref("/old", "h", ExtractionStatus.DONE),
                        ref("/unversioned", "h", ExtractionStatus.DONE)),
                List.of(current, old, unversioned));

        assertEquals(List.of("/old", "/unversioned"), plan.toIndex().stream().map(ExtractionRef::sourcePath).toList());
    }

    @Test
    void plan_force_reindexesEverythingIndexable_butStillDeletesOrphans() {
        var plan = IndexingService.plan(
                List.of(ref("/same", "h", ExtractionStatus.DONE), ref("/failed", "h", ExtractionStatus.FAILED)),
                List.of(meta("/same", "h"), meta("/gone", "x")), true);

        assertEquals(List.of("/same"), plan.toIndex().stream().map(ExtractionRef::sourcePath).toList());
        assertEquals(List.of("/gone"), plan.toDelete());
    }

    @Test
    void cleanSummary_stripsFormatting_andLimitsTo300CharsAtAWordBoundary() {
        assertEquals("A heading and bold text", IndexingService.cleanSummary("## A heading\nand **bold** text"));
        String cut = IndexingService.cleanSummary("word ".repeat(200));
        assertTrue(cut.length() <= IndexingService.MAX_SUMMARY_CHARS);
        assertTrue(cut.endsWith("word"));
        assertEquals(null, IndexingService.cleanSummary("  "));
        assertEquals(null, IndexingService.cleanSummary(null));
    }

    @Test
    void run_indexesFile_withNormalisedAnalysis_andChunkedEmbedding() {
        String path = "/docs/a.txt";
        String longText = "<!-- page 1 -->\n" + "y".repeat(30_000);
        when(extractionRepository.listRefs()).thenReturn(List.of(ref(path, "new", ExtractionStatus.DONE)));
        FileMetadata existing = meta(path, "old");
        when(fileMetadataRepository.listAll()).thenReturn(List.of(existing));
        when(fileMetadataRepository.ensure(path)).thenReturn(existing);
        when(extractionRepository.findById(path)).thenReturn(extraction(path, "new", longText));
        when(analysisService.analyze(anyString())).thenReturn(new DocumentAnalysisService.DocumentAnalysis(
                "A summary", List.of("Alpha", "alpha", "#Beta", " "), List.of("Space Law", "Ship Design")));
        when(embeddingService.indexFile(eq(path), anyString())).thenReturn(12);

        var result = service.run();

        assertEquals(1, result.indexed());
        ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
        verify(analysisService).analyze(sent.capture());
        assertEquals(10_000, sent.getValue().length(), "analysis input is cut to the configured size");
        assertTrue(!sent.getValue().contains("<!--"), "page markers are not sent to the LLM");
        InOrder order = inOrder(embeddingService, fileMetadataRepository);
        order.verify(embeddingService).indexFile(path, longText);
        order.verify(fileMetadataRepository).markIndexed(path, "new", null, 42L, "A summary", "alpha, beta",
                "Space Law, Ship Design", IndexingService.INDEX_VERSION);

        var status = service.status();
        assertEquals(false, status.running());
        assertEquals(1, status.done());
        assertEquals(1, status.total());
        assertEquals(null, status.currentFile());
        assertEquals(result, status.lastResult());
        assertEquals(true, status.finishedAt() != null && !status.finishedAt().isBefore(status.startedAt()));
    }

    @Test
    void run_force_indexesUnchangedFiles() {
        when(extractionRepository.listRefs()).thenReturn(List.of(ref("/a", "h", ExtractionStatus.DONE)));
        when(fileMetadataRepository.listAll()).thenReturn(List.of(meta("/a", "h")));
        when(extractionRepository.findById("/a")).thenReturn(extraction("/a", "h", "text"));
        when(analysisService.analyze(anyString()))
                .thenReturn(new DocumentAnalysisService.DocumentAnalysis("s", List.of("t"), List.of("r")));

        assertEquals(0, service.run().indexed());
        assertEquals(1, service.run(true).indexed());
    }

    @Test
    void analyze_retriesOnce_thenFallsBackToNoAnalysis() {
        when(analysisService.analyze(anyString())).thenThrow(new RuntimeException("bad json"));

        var analysis = service.analyze("/a", "text");

        assertEquals(new IndexingService.Analysis(null, null, null), analysis);
        verify(analysisService, times(2)).analyze("text");
    }

    @Test
    void analyze_secondAttemptCanSucceed() {
        when(analysisService.analyze(anyString())).thenThrow(new RuntimeException("bad json"))
                .thenReturn(new DocumentAnalysisService.DocumentAnalysis("ok", List.of("T"), null));

        var analysis = service.analyze("/a", "text");

        assertEquals(new IndexingService.Analysis("ok", "t", null), analysis);
    }

    @Test
    void run_failureOfOneFile_doesNotStopTheRun_andBlankTextIsSkipped() {
        when(extractionRepository.listRefs()).thenReturn(List.of(
                ref("/bad", "h1", ExtractionStatus.DONE),
                ref("/blank", "h2", ExtractionStatus.DONE),
                ref("/good", "h3", ExtractionStatus.DONE)));
        when(fileMetadataRepository.listAll()).thenReturn(List.of());
        when(extractionRepository.findById("/bad")).thenReturn(extraction("/bad", "h1", "text"));
        when(extractionRepository.findById("/blank")).thenReturn(extraction("/blank", "h2", "   "));
        when(extractionRepository.findById("/good")).thenReturn(extraction("/good", "h3", "text"));
        when(fileMetadataRepository.ensure(anyString()))
                .thenAnswer(i -> new FileMetadata(i.getArgument(0), null, null, null, null));
        when(embeddingService.indexFile(eq("/bad"), anyString())).thenThrow(new RuntimeException("db down"));
        when(analysisService.analyze(anyString()))
                .thenReturn(new DocumentAnalysisService.DocumentAnalysis("ok", List.of(), List.of()));

        var result = service.run();

        assertEquals(1, result.failed());
        assertEquals(1, result.skipped());
        assertEquals(1, result.indexed());
        verify(fileMetadataRepository, never()).markIndexed(eq("/bad"), any(), any(), any(), any(), any(), any(), anyInt());
        verify(fileMetadataRepository).markIndexed(eq("/good"), eq("h3"), any(), any(), eq("ok"), any(), any(), anyInt());
    }

    @Test
    void run_deletesVanishedFiles_withEmbedding() {
        FileMetadata gone = meta("/gone", "h");
        when(extractionRepository.listRefs()).thenReturn(List.of());
        when(fileMetadataRepository.listAll()).thenReturn(List.of(gone));
        when(fileMetadataRepository.findById("/gone")).thenReturn(gone);

        var result = service.run();

        assertEquals(1, result.deleted());
        verify(embeddingService).removeFile("/gone");
        verify(fileMetadataRepository).deleteByPath("/gone");
    }

    @Test
    void run_rename_movesMetadataWithoutCallingLlm_andReembedsUnderNewPath() {
        FileMetadata old = meta("/old.pdf", "h");
        FileMetadata moved = meta("/new.pdf", "h");
        when(extractionRepository.listRefs()).thenReturn(List.of(ref("/new.pdf", "h", ExtractionStatus.DONE)));
        when(fileMetadataRepository.listAll()).thenReturn(List.of(old));
        when(extractionRepository.findById("/new.pdf")).thenReturn(extraction("/new.pdf", "h", "text"));
        when(fileMetadataRepository.move("/old.pdf", "/new.pdf", "h", null, 42L)).thenReturn(moved);

        var result = service.run();

        assertEquals(1, result.renamed());
        verifyNoInteractions(analysisService);
        verify(embeddingService).removeFile("/old.pdf");
        verify(embeddingService).indexFile("/new.pdf", "text");
    }
}
