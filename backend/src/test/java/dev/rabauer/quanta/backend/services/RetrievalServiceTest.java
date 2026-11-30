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
}
