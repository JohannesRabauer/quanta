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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class IndexingServiceTest {

    private ExtractionRepository extractionRepository;
    private FileMetadataRepository fileMetadataRepository;
    private EmbeddingService embeddingService;
    private SummarizerService summarizer;
    private TagAndRelationService tagService;
    private IndexingService service;

    @BeforeEach
    void setUp() {
        extractionRepository = mock(ExtractionRepository.class);
        fileMetadataRepository = mock(FileMetadataRepository.class);
        embeddingService = mock(EmbeddingService.class);
        summarizer = mock(SummarizerService.class);
        tagService = mock(TagAndRelationService.class);
        service = new IndexingService();
        service.extractionRepository = extractionRepository;
        service.fileMetadataRepository = fileMetadataRepository;
        service.embeddingService = embeddingService;
        service.summarizerService = summarizer;
        service.tagAndRelationService = tagService;
    }

    private static ExtractionRef ref(String path, String hash, ExtractionStatus status) {
        return new ExtractionRef(path, hash, status, null, null);
    }

    private static FileMetadata meta(String path, String hash) {
        FileMetadata m = new FileMetadata(path, 1L, "s", "t", "r");
        m.setContentSha256(hash);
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
    void truncate_limitsLength() {
        assertEquals(IndexingService.MAX_TEXT_CHARS, IndexingService.truncate("x".repeat(50_000)).length());
        assertEquals("short", IndexingService.truncate("short"));
    }

    @Test
    void run_indexesFile_removesOldEmbeddingBeforeEmbedding_andTruncatesInput() {
        String path = "/docs/a.txt";
        String longText = "y".repeat(30_000);
        when(extractionRepository.listRefs()).thenReturn(List.of(ref(path, "new", ExtractionStatus.DONE)));
        FileMetadata existing = meta(path, "old");
        when(fileMetadataRepository.listAll()).thenReturn(List.of(existing));
        when(fileMetadataRepository.ensure(path)).thenReturn(existing);
        when(extractionRepository.findById(path)).thenReturn(extraction(path, "new", longText));
        when(summarizer.summarize(anyString())).thenReturn("sum");
        when(tagService.analyze(anyString())).thenReturn("Tags: a, b\nRelations: c");

        var result = service.run();

        assertEquals(1, result.indexed());
        ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
        verify(summarizer).summarize(sent.capture());
        assertEquals(IndexingService.MAX_TEXT_CHARS, sent.getValue().length());
        verify(tagService).analyze(sent.getValue());
        InOrder order = inOrder(embeddingService, fileMetadataRepository);
        order.verify(embeddingService).removeEmbedding(existing.getVectorUUID());
        order.verify(embeddingService).embedFileWithContent(eq(existing.getVectorUUID()), any(), anyString(), eq("sum"));
        order.verify(fileMetadataRepository).markIndexed(path, "new", null, 42L, "sum", "a, b", "c");

        var status = service.status();
        assertEquals(false, status.running());
        assertEquals(1, status.done());
        assertEquals(1, status.total());
        assertEquals(null, status.currentFile());
        assertEquals(result, status.lastResult());
        assertEquals(true, status.finishedAt() != null && !status.finishedAt().isBefore(status.startedAt()));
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
        when(summarizer.summarize(anyString())).thenThrow(new RuntimeException("llm down")).thenReturn("ok");

        var result = service.run();

        assertEquals(1, result.failed());
        assertEquals(1, result.skipped());
        assertEquals(1, result.indexed());
        verify(fileMetadataRepository, never()).markIndexed(eq("/bad"), any(), any(), any(), any(), any(), any());
        verify(fileMetadataRepository).markIndexed(eq("/good"), eq("h3"), any(), any(), eq("ok"), any(), any());
    }

    @Test
    void run_deletesVanishedFiles_withEmbedding() {
        FileMetadata gone = meta("/gone", "h");
        when(extractionRepository.listRefs()).thenReturn(List.of());
        when(fileMetadataRepository.listAll()).thenReturn(List.of(gone));
        when(fileMetadataRepository.findById("/gone")).thenReturn(gone);

        var result = service.run();

        assertEquals(1, result.deleted());
        verify(embeddingService).removeEmbedding(gone.getVectorUUID());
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
        verifyNoInteractions(summarizer, tagService);
        verify(embeddingService).removeEmbedding(moved.getVectorUUID());
        verify(embeddingService).embedFileWithContent(eq(moved.getVectorUUID()), any(), eq("text"), eq("s"));
    }
}
