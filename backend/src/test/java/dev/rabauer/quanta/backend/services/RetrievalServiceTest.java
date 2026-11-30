package dev.rabauer.quanta.backend.services;

import dev.rabauer.quanta.backend.extraction.ExtractionRepository;
import dev.rabauer.quanta.backend.extraction.FullTextHit;
import dev.rabauer.quanta.backend.resources.FileMetadataDto;
import dev.rabauer.quanta.backend.storage.FileMetadata;
import dev.rabauer.quanta.backend.storage.FileMetadataRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class RetrievalServiceTest {

    private FileMetadataRepository fileMetadataRepository;
    private EmbeddingService embeddingService;
    private ExtractionRepository extractionRepository;
    private RetrievalService retrievalService;

    @BeforeEach
    void setUp() throws Exception {
        fileMetadataRepository = mock(FileMetadataRepository.class);
        embeddingService = mock(EmbeddingService.class);
        extractionRepository = mock(ExtractionRepository.class);

        retrievalService = new RetrievalService();
        setField(retrievalService, "fileMetadataRepository", fileMetadataRepository);
        setField(retrievalService, "embeddingService", embeddingService);
        setField(retrievalService, "extractionRepository", extractionRepository);
        setField(retrievalService, "defaultTopK", 10);

        // Unless a test stubs it explicitly, keyword search finds nothing so vector ranking wins.
        when(fileMetadataRepository.searchByKeyword(anyString(), anyInt())).thenReturn(List.of());
    }

    private void setField(Object target, String fieldName, Object value) throws Exception {
        var field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }

    private FileMetadata fileMetadata(String path, String summary, String tags, String relations) {
        return new FileMetadata(path, 1234L, summary, tags, relations);
    }

    @Test
    void findFiles_returnsMappedDtos_forMatchingPaths() {
        FileMetadata meta = fileMetadata("/docs/report.pdf", "A report", "finance", "none");
        when(embeddingService.getSimilarFiles("report")).thenReturn(List.of("/docs/report.pdf"));
        when(fileMetadataRepository.findByIdOptional("/docs/report.pdf")).thenReturn(Optional.of(meta));

        List<FileMetadataDto> result = retrievalService.findFiles("report");

        assertEquals(1, result.size());
        FileMetadataDto dto = result.get(0);
        assertEquals("report.pdf", dto.name());
        assertEquals("/docs/report.pdf", dto.path());
        assertEquals(1234L, dto.lastModified());
        assertEquals("A report", dto.summary());
        assertEquals("finance", dto.tags());
    }

    @Test
    void findFiles_skipsPathsNotFoundInRepository() {
        when(embeddingService.getSimilarFiles("missing")).thenReturn(List.of("/docs/ghost.pdf"));
        when(fileMetadataRepository.findByIdOptional("/docs/ghost.pdf")).thenReturn(Optional.empty());

        List<FileMetadataDto> result = retrievalService.findFiles("missing");

        assertTrue(result.isEmpty());
    }

    @Test
    void findFiles_returnsMultipleDtos_inEmbeddingOrder() {
        FileMetadata metaA = fileMetadata("/a.txt", "Summary A", "tag-a", "");
        FileMetadata metaB = fileMetadata("/b.txt", "Summary B", "tag-b", "");
        when(embeddingService.getSimilarFiles("query")).thenReturn(List.of("/a.txt", "/b.txt"));
        when(fileMetadataRepository.findByIdOptional("/a.txt")).thenReturn(Optional.of(metaA));
        when(fileMetadataRepository.findByIdOptional("/b.txt")).thenReturn(Optional.of(metaB));

        List<FileMetadataDto> result = retrievalService.findFiles("query");

        assertEquals(2, result.size());
        assertEquals("/a.txt", result.get(0).path());
        assertEquals("/b.txt", result.get(1).path());
    }

    @Test
    void findFilesByTag_returnsDtosMatchingTag() {
        FileMetadata meta = fileMetadata("/notes/todo.txt", "Todo list", "personal", "");
        when(fileMetadataRepository.findByTag("personal")).thenReturn(List.of(meta));

        List<FileMetadataDto> result = retrievalService.findFilesByTag("personal");

        assertEquals(1, result.size());
        assertEquals("/notes/todo.txt", result.get(0).path());
        assertEquals("personal", result.get(0).tags());
    }

    @Test
    void findFilesFullText_mapsIndexedAndNotYetIndexedFiles() {
        when(extractionRepository.searchFullText("rechnung", 20)).thenReturn(List.of(
                new FullTextHit("/docs/a.pdf", 5L), new FullTextHit("/docs/new.pdf", 7L)));
        when(fileMetadataRepository.findById("/docs/a.pdf")).thenReturn(fileMetadata("/docs/a.pdf", "Sum", "t", "r"));
        when(fileMetadataRepository.findById("/docs/new.pdf")).thenReturn(null);

        List<FileMetadataDto> result = retrievalService.findFilesFullText("rechnung");

        assertEquals(2, result.size());
        assertEquals("Sum", result.get(0).summary());
        assertEquals("new.pdf", result.get(1).name());
        assertEquals("/docs/new.pdf", result.get(1).path());
        assertEquals(7L, result.get(1).lastModified());
        assertNull(result.get(1).summary());
        assertNull(result.get(1).tags());
    }

    @Test
    void findFiles_isHybrid_fullTextFirst_thenSemantic_deduplicatedByPath() {
        when(extractionRepository.searchFullText("q", 20)).thenReturn(List.of(
                new FullTextHit("/b.txt", 1L), new FullTextHit("/a.txt", 1L)));
        when(fileMetadataRepository.findById("/b.txt")).thenReturn(fileMetadata("/b.txt", "B", null, null));
        when(fileMetadataRepository.findById("/a.txt")).thenReturn(fileMetadata("/a.txt", "A", null, null));
        when(embeddingService.getSimilarFiles("q")).thenReturn(List.of("/a.txt", "/c.txt"));
        when(fileMetadataRepository.findByIdOptional("/a.txt"))
                .thenReturn(Optional.of(fileMetadata("/a.txt", "A", null, null)));
        when(fileMetadataRepository.findByIdOptional("/c.txt"))
                .thenReturn(Optional.of(fileMetadata("/c.txt", "C", null, null)));

        List<String> paths = retrievalService.findFiles("q").stream().map(FileMetadataDto::path).toList();

        assertEquals(List.of("/b.txt", "/a.txt", "/c.txt"), paths);
    }

    @Test
    void findFiles_stillReturnsSemanticHits_whenFullTextFails() {
        when(extractionRepository.searchFullText("q", 20)).thenThrow(new RuntimeException("db down"));
        when(embeddingService.getSimilarFiles("q")).thenReturn(List.of("/a.txt"));
        when(fileMetadataRepository.findByIdOptional("/a.txt"))
                .thenReturn(Optional.of(fileMetadata("/a.txt", "A", null, null)));

        assertEquals(1, retrievalService.findFiles("q").size());
    }

    @Test
    void findFilesByTag_returnsEmpty_whenNoFilesMatchTag() {
        when(fileMetadataRepository.findByTag("nonexistent")).thenReturn(List.of());

        List<FileMetadataDto> result = retrievalService.findFilesByTag("nonexistent");

        assertTrue(result.isEmpty());
    }

    @Test
    void findFiles_includesKeywordOnlyMatch_notReturnedByVectorSearch() {
        FileMetadata metaVector = fileMetadata("/docs/vector-only.txt", "Vector summary", "misc", "");
        FileMetadata metaKeyword = fileMetadata("/docs/keyword-only.txt", "Keyword summary", "misc", "");
        when(embeddingService.getSimilarFiles("hybrid")).thenReturn(List.of("/docs/vector-only.txt"));
        when(fileMetadataRepository.searchByKeyword("hybrid", 10)).thenReturn(List.of("/docs/keyword-only.txt"));
        when(fileMetadataRepository.findByIdOptional("/docs/vector-only.txt")).thenReturn(Optional.of(metaVector));
        when(fileMetadataRepository.findByIdOptional("/docs/keyword-only.txt")).thenReturn(Optional.of(metaKeyword));

        List<FileMetadataDto> result = retrievalService.findFiles("hybrid", SearchFilters.none(), null);

        assertEquals(2, result.size());
        assertTrue(result.stream().anyMatch(dto -> dto.path().equals("/docs/vector-only.txt")));
        assertTrue(result.stream().anyMatch(dto -> dto.path().equals("/docs/keyword-only.txt")));
    }

    @Test
    void findFiles_ranksMatchAppearingInBothSignals_aboveSingleSignalMatches() {
        FileMetadata metaBoth = fileMetadata("/docs/both.txt", "Both summary", "misc", "");
        FileMetadata metaVectorOnly = fileMetadata("/docs/vector-only.txt", "Vector summary", "misc", "");
        when(embeddingService.getSimilarFiles("hybrid")).thenReturn(List.of("/docs/vector-only.txt", "/docs/both.txt"));
        when(fileMetadataRepository.searchByKeyword("hybrid", 10)).thenReturn(List.of("/docs/both.txt"));
        when(fileMetadataRepository.findByIdOptional("/docs/both.txt")).thenReturn(Optional.of(metaBoth));
        when(fileMetadataRepository.findByIdOptional("/docs/vector-only.txt")).thenReturn(Optional.of(metaVectorOnly));

        List<FileMetadataDto> result = retrievalService.findFiles("hybrid", SearchFilters.none(), null);

        assertEquals(2, result.size());
        assertEquals("/docs/both.txt", result.get(0).path());
        assertEquals("/docs/vector-only.txt", result.get(1).path());
    }

    @Test
    void findFiles_appliesExtensionFilter() {
        FileMetadata pdf = fileMetadata("/docs/report.pdf", "Report", "finance", "");
        FileMetadata txt = fileMetadata("/docs/notes.txt", "Notes", "work", "");
        when(embeddingService.getSimilarFiles("docs")).thenReturn(List.of("/docs/report.pdf", "/docs/notes.txt"));
        when(fileMetadataRepository.findByIdOptional("/docs/report.pdf")).thenReturn(Optional.of(pdf));
        when(fileMetadataRepository.findByIdOptional("/docs/notes.txt")).thenReturn(Optional.of(txt));

        List<FileMetadataDto> result = retrievalService.findFiles(
                "docs", new SearchFilters("pdf", null, null, null), null);

        assertEquals(1, result.size());
        assertEquals("/docs/report.pdf", result.get(0).path());
    }

    @Test
    void findFiles_appliesModifiedDateRangeFilter() {
        FileMetadata old = new FileMetadata("/docs/old.txt", 1000L, "Old", "misc", "");
        FileMetadata recent = new FileMetadata("/docs/recent.txt", 5000L, "Recent", "misc", "");
        when(embeddingService.getSimilarFiles("docs")).thenReturn(List.of("/docs/old.txt", "/docs/recent.txt"));
        when(fileMetadataRepository.findByIdOptional("/docs/old.txt")).thenReturn(Optional.of(old));
        when(fileMetadataRepository.findByIdOptional("/docs/recent.txt")).thenReturn(Optional.of(recent));

        List<FileMetadataDto> result = retrievalService.findFiles(
                "docs", new SearchFilters(null, 3000L, null, null), null);

        assertEquals(1, result.size());
        assertEquals("/docs/recent.txt", result.get(0).path());
    }

    @Test
    void findFiles_exactTextHitsComeBeforeFusedHits_andFiltersApplyToBoth() {
        when(extractionRepository.searchFullText("RE-4711", 20)).thenReturn(List.of(
                new FullTextHit("/docs/invoice.pdf", 9000L), new FullTextHit("/docs/old-invoice.pdf", 10L)));
        when(fileMetadataRepository.findById("/docs/invoice.pdf"))
                .thenReturn(new FileMetadata("/docs/invoice.pdf", 9000L, "Invoice", "finance", ""));
        when(fileMetadataRepository.findById("/docs/old-invoice.pdf")).thenReturn(null);
        when(embeddingService.getSimilarFiles("RE-4711")).thenReturn(List.of("/docs/similar.pdf", "/docs/notes.txt"));
        when(fileMetadataRepository.findByIdOptional("/docs/similar.pdf"))
                .thenReturn(Optional.of(new FileMetadata("/docs/similar.pdf", 8000L, "Similar", "finance", "")));
        when(fileMetadataRepository.findByIdOptional("/docs/notes.txt"))
                .thenReturn(Optional.of(new FileMetadata("/docs/notes.txt", 8000L, "Notes", "finance", "")));

        List<String> paths = retrievalService.findFiles("RE-4711", new SearchFilters("pdf", 1000L, null, null), null)
                .stream().map(FileMetadataDto::path).toList();

        // old-invoice.pdf is too old, notes.txt has the wrong extension
        assertEquals(List.of("/docs/invoice.pdf", "/docs/similar.pdf"), paths);
    }

    @Test
    void findFilesFullText_appliesFilters_andTagFilterExcludesNotYetIndexedFiles() {
        when(extractionRepository.searchFullText("rechnung", 20)).thenReturn(List.of(
                new FullTextHit("/docs/a.pdf", 5L), new FullTextHit("/docs/new.pdf", 7L)));
        when(fileMetadataRepository.findById("/docs/a.pdf")).thenReturn(fileMetadata("/docs/a.pdf", "Sum", "Finance", "r"));
        when(fileMetadataRepository.findById("/docs/new.pdf")).thenReturn(null);

        List<FileMetadataDto> result = retrievalService.findFilesFullText("rechnung",
                new SearchFilters(null, null, null, "finance"));

        assertEquals(1, result.size());
        assertEquals("/docs/a.pdf", result.get(0).path());
    }

    @Test
    void findFiles_appliesTagFilter() {
        FileMetadata finance = fileMetadata("/docs/report.pdf", "Report", "finance, quarterly", "");
        FileMetadata personal = fileMetadata("/docs/diary.txt", "Diary", "personal", "");
        when(embeddingService.getSimilarFiles("docs")).thenReturn(List.of("/docs/report.pdf", "/docs/diary.txt"));
        when(fileMetadataRepository.findByIdOptional("/docs/report.pdf")).thenReturn(Optional.of(finance));
        when(fileMetadataRepository.findByIdOptional("/docs/diary.txt")).thenReturn(Optional.of(personal));

        List<FileMetadataDto> result = retrievalService.findFiles(
                "docs", new SearchFilters(null, null, null, "finance"), null);

        assertEquals(1, result.size());
        assertEquals("/docs/report.pdf", result.get(0).path());
    }
}
