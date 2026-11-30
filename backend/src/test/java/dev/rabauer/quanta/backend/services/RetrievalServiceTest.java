package dev.rabauer.quanta.backend.services;

import dev.rabauer.quanta.backend.extraction.ExtractionRepository;
import dev.rabauer.quanta.backend.resources.FileMetadataDto;
import dev.rabauer.quanta.backend.storage.FileMetadata;
import dev.rabauer.quanta.backend.storage.FileMetadataRepository;
import dev.rabauer.quanta.backend.storage.FullTextSearchRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class RetrievalServiceTest {

    private FileMetadataRepository fileMetadataRepository;
    private EmbeddingService embeddingService;
    private ExtractionRepository extractionRepository;
    private FullTextSearchRepository fullText;
    private RetrievalService retrievalService;

    @BeforeEach
    void setUp() throws Exception {
        fileMetadataRepository = mock(FileMetadataRepository.class);
        embeddingService = mock(EmbeddingService.class);
        extractionRepository = mock(ExtractionRepository.class);
        fullText = mock(FullTextSearchRepository.class);

        retrievalService = new RetrievalService();
        setField(retrievalService, "fileMetadataRepository", fileMetadataRepository);
        setField(retrievalService, "embeddingService", embeddingService);
        setField(retrievalService, "extractionRepository", extractionRepository);
        setField(retrievalService, "fullTextSearchRepository", fullText);
        setField(retrievalService, "defaultTopK", 10);
        setField(retrievalService, "minScore", 0.0);

        // Unless a test stubs it explicitly, keyword search finds nothing so vector ranking wins.
        when(fileMetadataRepository.searchByKeyword(anyString(), anyInt())).thenReturn(List.of());
    }

    private void setField(Object target, String fieldName, Object value) throws Exception {
        var field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }


    /** Vector search stub: like the store, honours the path restriction (filters pushed into the query). */
    private void stubVector(String query, String... paths) {
        List<ChunkHit> hits = new java.util.ArrayList<>();
        for (int i = 0; i < paths.length; i++) {
            hits.add(new ChunkHit(paths[i], 2, i, "chunk text of " + paths[i], 0.9 - i * 0.05));
        }
        when(embeddingService.searchChunks(eq(query), anyInt(), anyDouble(), any())).thenAnswer(inv -> {
            java.util.Collection<String> only = inv.getArgument(3);
            return hits.stream().filter(h -> only == null || only.contains(h.path())).toList();
        });
    }

    private FileMetadata fileMetadata(String path, String summary, String tags, String relations) {
        return new FileMetadata(path, 1234L, summary, tags, relations);
    }

    @Test
    void findFiles_returnsMappedDtos_forMatchingPaths() {
        FileMetadata meta = fileMetadata("/docs/report.pdf", "A report", "finance", "none");
        stubVector("report", "/docs/report.pdf");
        when(fileMetadataRepository.findByIdOptional("/docs/report.pdf")).thenReturn(Optional.of(meta));

        List<FileMetadataDto> result = retrievalService.findFiles("report", SearchFilters.none(), null);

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
        stubVector("missing", "/docs/ghost.pdf");
        when(fileMetadataRepository.findByIdOptional("/docs/ghost.pdf")).thenReturn(Optional.empty());

        List<FileMetadataDto> result = retrievalService.findFiles("missing", SearchFilters.none(), null);

        assertTrue(result.isEmpty());
    }

    @Test
    void findFiles_returnsMultipleDtos_inEmbeddingOrder() {
        FileMetadata metaA = fileMetadata("/a.txt", "Summary A", "tag-a", "");
        FileMetadata metaB = fileMetadata("/b.txt", "Summary B", "tag-b", "");
        stubVector("query", "/a.txt", "/b.txt");
        when(fileMetadataRepository.findByIdOptional("/a.txt")).thenReturn(Optional.of(metaA));
        when(fileMetadataRepository.findByIdOptional("/b.txt")).thenReturn(Optional.of(metaB));

        List<FileMetadataDto> result = retrievalService.findFiles("query", SearchFilters.none(), null);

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
        when(fullText.search(eq("rechnung"), anyInt())).thenReturn(List.of(
                new FullTextSearchRepository.Match("/docs/a.pdf", 5L, 1.0, "<mark>x</mark> hit"), new FullTextSearchRepository.Match("/docs/new.pdf", 7L, 1.0, "<mark>x</mark> hit")));
        when(fileMetadataRepository.findById("/docs/a.pdf")).thenReturn(fileMetadata("/docs/a.pdf", "Sum", "t", "r"));
        when(fileMetadataRepository.findById("/docs/new.pdf")).thenReturn(null);

        List<FileMetadataDto> result = retrievalService.findFilesFullText("rechnung", SearchFilters.none());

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
        when(fullText.search(eq("q"), anyInt())).thenReturn(List.of(
                new FullTextSearchRepository.Match("/b.txt", 1L, 1.0, "<mark>x</mark> hit"), new FullTextSearchRepository.Match("/a.txt", 1L, 1.0, "<mark>x</mark> hit")));
        when(fileMetadataRepository.findById("/b.txt")).thenReturn(fileMetadata("/b.txt", "B", null, null));
        when(fileMetadataRepository.findById("/a.txt")).thenReturn(fileMetadata("/a.txt", "A", null, null));
        stubVector("q", "/a.txt", "/c.txt");
        when(fileMetadataRepository.findByIdOptional("/a.txt"))
                .thenReturn(Optional.of(fileMetadata("/a.txt", "A", null, null)));
        when(fileMetadataRepository.findByIdOptional("/c.txt"))
                .thenReturn(Optional.of(fileMetadata("/c.txt", "C", null, null)));

        List<String> paths = retrievalService.findFiles("q", SearchFilters.none(), null).stream().map(FileMetadataDto::path).toList();

        assertEquals(List.of("/b.txt", "/a.txt", "/c.txt"), paths);
    }

    @Test
    void findFiles_stillReturnsSemanticHits_whenFullTextFails() {
        when(fullText.search(eq("q"), anyInt())).thenThrow(new RuntimeException("db down"));
        stubVector("q", "/a.txt");
        when(fileMetadataRepository.findByIdOptional("/a.txt"))
                .thenReturn(Optional.of(fileMetadata("/a.txt", "A", null, null)));

        assertEquals(1, retrievalService.findFiles("q", SearchFilters.none(), null).size());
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
        stubVector("hybrid", "/docs/vector-only.txt");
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
        stubVector("hybrid", "/docs/vector-only.txt", "/docs/both.txt");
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
        stubVector("docs", "/docs/report.pdf", "/docs/notes.txt");
        when(fileMetadataRepository.findByIdOptional("/docs/report.pdf")).thenReturn(Optional.of(pdf));
        when(fileMetadataRepository.findByIdOptional("/docs/notes.txt")).thenReturn(Optional.of(txt));
        when(fileMetadataRepository.listAll()).thenReturn(List.of(pdf, txt));

        List<FileMetadataDto> result = retrievalService.findFiles(
                "docs", new SearchFilters("pdf", null, null, null), null);

        assertEquals(1, result.size());
        assertEquals("/docs/report.pdf", result.get(0).path());
    }

    @Test
    void findFiles_appliesModifiedDateRangeFilter() {
        FileMetadata old = new FileMetadata("/docs/old.txt", 1000L, "Old", "misc", "");
        FileMetadata recent = new FileMetadata("/docs/recent.txt", 5000L, "Recent", "misc", "");
        stubVector("docs", "/docs/old.txt", "/docs/recent.txt");
        when(fileMetadataRepository.findByIdOptional("/docs/old.txt")).thenReturn(Optional.of(old));
        when(fileMetadataRepository.findByIdOptional("/docs/recent.txt")).thenReturn(Optional.of(recent));
        when(fileMetadataRepository.listAll()).thenReturn(List.of(old, recent));

        List<FileMetadataDto> result = retrievalService.findFiles(
                "docs", new SearchFilters(null, 3000L, null, null), null);

        assertEquals(1, result.size());
        assertEquals("/docs/recent.txt", result.get(0).path());
    }

    @Test
    void findFiles_exactTextHitsComeBeforeFusedHits_andFiltersApplyToBoth() {
        when(fullText.search(eq("RE-4711"), anyInt())).thenReturn(List.of(
                new FullTextSearchRepository.Match("/docs/invoice.pdf", 9000L, 1.0, "<mark>x</mark> hit"), new FullTextSearchRepository.Match("/docs/old-invoice.pdf", 10L, 1.0, "<mark>x</mark> hit")));
        when(fileMetadataRepository.findById("/docs/invoice.pdf"))
                .thenReturn(new FileMetadata("/docs/invoice.pdf", 9000L, "Invoice", "finance", ""));
        when(fileMetadataRepository.findById("/docs/old-invoice.pdf")).thenReturn(null);
        stubVector("RE-4711", "/docs/similar.pdf", "/docs/notes.txt");
        when(fileMetadataRepository.findByIdOptional("/docs/similar.pdf"))
                .thenReturn(Optional.of(new FileMetadata("/docs/similar.pdf", 8000L, "Similar", "finance", "")));
        when(fileMetadataRepository.findByIdOptional("/docs/notes.txt"))
                .thenReturn(Optional.of(new FileMetadata("/docs/notes.txt", 8000L, "Notes", "finance", "")));
        when(fileMetadataRepository.listAll()).thenReturn(List.of(
                new FileMetadata("/docs/invoice.pdf", 9000L, "Invoice", "finance", ""),
                new FileMetadata("/docs/similar.pdf", 8000L, "Similar", "finance", ""),
                new FileMetadata("/docs/notes.txt", 8000L, "Notes", "finance", "")));

        List<String> paths = retrievalService.findFiles("RE-4711", new SearchFilters("pdf", 1000L, null, null), null)
                .stream().map(FileMetadataDto::path).toList();

        // old-invoice.pdf is too old, notes.txt has the wrong extension
        assertEquals(List.of("/docs/invoice.pdf", "/docs/similar.pdf"), paths);
    }

    @Test
    void findFilesFullText_appliesFilters_andTagFilterExcludesNotYetIndexedFiles() {
        when(fullText.search(eq("rechnung"), anyInt())).thenReturn(List.of(
                new FullTextSearchRepository.Match("/docs/a.pdf", 5L, 1.0, "<mark>x</mark> hit"), new FullTextSearchRepository.Match("/docs/new.pdf", 7L, 1.0, "<mark>x</mark> hit")));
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
        stubVector("docs", "/docs/report.pdf", "/docs/diary.txt");
        when(fileMetadataRepository.findByIdOptional("/docs/report.pdf")).thenReturn(Optional.of(finance));
        when(fileMetadataRepository.findByIdOptional("/docs/diary.txt")).thenReturn(Optional.of(personal));
        when(fileMetadataRepository.listAll()).thenReturn(List.of(finance, personal));

        List<FileMetadataDto> result = retrievalService.findFiles(
                "docs", new SearchFilters(null, null, null, "finance"), null);

        assertEquals(1, result.size());
        assertEquals("/docs/report.pdf", result.get(0).path());
    }

    @Test
    void findFiles_vectorHitsCarrySnippetPageAndBestChunkScore() {
        when(embeddingService.searchChunks(eq("q"), anyInt(), anyDouble(), any())).thenReturn(List.of(
                new ChunkHit("/a.txt", 3, 4, "best chunk", 0.8),
                new ChunkHit("/a.txt", 1, 0, "weaker chunk", 0.6),
                new ChunkHit("/b.txt", null, 0, "other", 0.7)));
        when(fileMetadataRepository.findByIdOptional("/a.txt")).thenReturn(Optional.of(fileMetadata("/a.txt", "A", null, null)));
        when(fileMetadataRepository.findByIdOptional("/b.txt")).thenReturn(Optional.of(fileMetadata("/b.txt", "B", null, null)));

        List<FileMetadataDto> result = retrievalService.findFiles("q", SearchFilters.none(), null);

        assertEquals(List.of("/a.txt", "/b.txt"), result.stream().map(FileMetadataDto::path).toList());
        assertEquals("best chunk", result.get(0).snippet());
        assertEquals(3, result.get(0).page());
        assertEquals(0.8, result.get(0).score());
        assertNull(result.get(1).page());
    }

    @Test
    void findFiles_honoursTopK_forVectorSide() {
        stubVector("q", "/1", "/2", "/3", "/4");
        for (String p : List.of("/1", "/2", "/3", "/4")) {
            when(fileMetadataRepository.findByIdOptional(p)).thenReturn(Optional.of(fileMetadata(p, "s", null, null)));
        }

        List<String> paths = retrievalService.findFiles("q", SearchFilters.none(), 2).stream()
                .map(FileMetadataDto::path).toList();

        assertEquals(List.of("/1", "/2"), paths);
    }

    @Test
    void findFiles_filtersArePushedIntoTheVectorQuery_asPathRestriction() {
        FileMetadata pdf = fileMetadata("/docs/a.pdf", "A", "x", "");
        FileMetadata txt = fileMetadata("/docs/b.txt", "B", "x", "");
        when(fileMetadataRepository.listAll()).thenReturn(List.of(pdf, txt));
        stubVector("q", "/docs/a.pdf", "/docs/b.txt");
        when(fileMetadataRepository.findByIdOptional("/docs/a.pdf")).thenReturn(Optional.of(pdf));

        retrievalService.findFiles("q", new SearchFilters("pdf", null, null, null), null);

        org.mockito.ArgumentCaptor<java.util.Collection<String>> only = org.mockito.ArgumentCaptor.forClass(java.util.Collection.class);
        verify(embeddingService).searchChunks(eq("q"), anyInt(), anyDouble(), only.capture());
        assertEquals(java.util.Set.of("/docs/a.pdf"), new java.util.HashSet<>(only.getValue()));
    }

    @Test
    void findFiles_withoutFilters_doesNotRestrictVectorQuery() {
        retrievalService.findFiles("q", SearchFilters.none(), null);

        verify(embeddingService).searchChunks(eq("q"), anyInt(), anyDouble(), org.mockito.ArgumentMatchers.isNull());
    }

    @Test
    void findFiles_exactHitKeepsHighlightedSnippet_andGetsVectorScore() {
        when(fullText.search(eq("q"), anyInt())).thenReturn(List.of(
                new FullTextSearchRepository.Match("/a.txt", 1L, 1.0, "the <mark>q</mark> word")));
        when(fileMetadataRepository.findById("/a.txt")).thenReturn(fileMetadata("/a.txt", "A", null, null));
        stubVector("q", "/a.txt");

        FileMetadataDto dto = retrievalService.findFiles("q", SearchFilters.none(), null).get(0);

        assertEquals("the <mark>q</mark> word", dto.snippet());
        assertEquals(0.9, dto.score());
        assertEquals(2, dto.page());
    }

    @Test
    void findFiles_noVectorMatchesAndNoKeywordHits_returnsNothing() {
        assertTrue(retrievalService.findFiles("banana smoothie recipe", SearchFilters.none(), null).isEmpty());
    }

    @Test
    void findChunks_addsBestChunkOfFullTextFilesMissingFromVectorHits() {
        when(embeddingService.searchChunks(eq("q"), anyInt(), anyDouble(), org.mockito.ArgumentMatchers.isNull()))
                .thenReturn(List.of(new ChunkHit("/v.txt", null, 0, "vector chunk", 0.9)));
        when(fullText.search(eq("q"), anyInt())).thenReturn(List.of(
                new FullTextSearchRepository.Match("/ft.txt", 1L, 1.0, "h"),
                new FullTextSearchRepository.Match("/v.txt", 1L, 1.0, "h")));
        when(fileMetadataRepository.findById(anyString())).thenReturn(fileMetadata("/x", "s", null, null));
        when(embeddingService.searchChunks(eq("q"), anyInt(), eq(0.0), eq(List.of("/ft.txt"))))
                .thenReturn(List.of(new ChunkHit("/ft.txt", 5, 2, "keyword chunk", 0.4)));

        List<ChunkHit> chunks = retrievalService.findChunks("q", 8);

        assertEquals(List.of("/v.txt", "/ft.txt"), chunks.stream().map(ChunkHit::path).toList());
    }

    @Test
    void snippetOf_collapsesWhitespaceAndCutsLongText() {
        assertEquals("a b c", RetrievalService.snippetOf("a\n  b\tc"));
        String cut = RetrievalService.snippetOf("word ".repeat(200));
        assertTrue(cut.length() <= RetrievalService.SNIPPET_CHARS + 2 && cut.endsWith("…"));
    }

    @Test
    void fuseRankings_limitsToTopK() {
        assertEquals(List.of("/a", "/b"), RetrievalService.fuseRankings(List.of("/a", "/b", "/c"), List.of(), 2));
    }
}
