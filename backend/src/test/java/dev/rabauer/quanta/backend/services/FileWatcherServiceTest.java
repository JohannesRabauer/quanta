package dev.rabauer.quanta.backend.services;

import dev.rabauer.quanta.backend.storage.FileMetadata;
import dev.rabauer.quanta.backend.storage.FileMetadataRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class FileWatcherServiceTest {

    private FileMetadataRepository fileMetadataRepository;
    private EmbeddingService embeddingService;
    private FileWatcherService fileWatcherService;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        fileMetadataRepository = mock(FileMetadataRepository.class);
        embeddingService = mock(EmbeddingService.class);

        fileWatcherService = new FileWatcherService();
        setField(fileWatcherService, "fileMetadataRepository", fileMetadataRepository);
        setField(fileWatcherService, "embeddingService", embeddingService);
    }

    @AfterEach
    void tearDown() {
        // no-op, TempDir handles cleanup
    }

    private void setField(Object target, String fieldName, Object value) throws Exception {
        var field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }

    @Test
    void purgeDeletedFiles_removesMetadataAndEmbedding_forFileNoLongerOnDisk() throws IOException {
        Path existingFile = tempDir.resolve("still-here.txt");
        Files.writeString(existingFile, "content");
        Path deletedFile = tempDir.resolve("gone.txt");
        assertNotNull(deletedFile);

        FileMetadata existingMetadata = new FileMetadata(
                existingFile.toAbsolutePath().toString(), 123L, null, null, null);
        FileMetadata deletedMetadata = new FileMetadata(
                deletedFile.toAbsolutePath().toString(), 456L, null, null, null);
        String deletedVectorUUID = deletedMetadata.getVectorUUID();

        when(fileMetadataRepository.listAll()).thenReturn(List.of(existingMetadata, deletedMetadata));

        Set<String> existingPaths = Set.of(existingFile.toAbsolutePath().toString());
        fileWatcherService.purgeDeletedFiles(existingPaths);

        verify(embeddingService, times(1)).removeEmbeddings(eq(List.of(deletedVectorUUID)));
        verify(fileMetadataRepository, times(1)).deleteById(deletedMetadata.getPath());

        // untouched file must not trigger any deletion
        verify(fileMetadataRepository, never()).deleteById(existingMetadata.getPath());
        verify(embeddingService, never()).removeEmbeddings(eq(List.of(existingMetadata.getVectorUUID())));
    }

    @Test
    void purgeDeletedFiles_doesNothing_whenAllFilesStillExist() throws IOException {
        Path existingFile = tempDir.resolve("present.txt");
        Files.writeString(existingFile, "content");

        FileMetadata existingMetadata = new FileMetadata(
                existingFile.toAbsolutePath().toString(), 123L, null, null, null);

        when(fileMetadataRepository.listAll()).thenReturn(List.of(existingMetadata));

        Set<String> existingPaths = Set.of(existingFile.toAbsolutePath().toString());
        fileWatcherService.purgeDeletedFiles(existingPaths);

        verifyNoInteractions(embeddingService);
        verify(fileMetadataRepository, never()).deleteById(anyString());
    }
}
