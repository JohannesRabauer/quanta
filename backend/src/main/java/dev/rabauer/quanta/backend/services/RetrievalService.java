package dev.rabauer.quanta.backend.services;

import dev.rabauer.quanta.backend.extraction.ExtractionRepository;
import dev.rabauer.quanta.backend.extraction.FullTextHit;
import dev.rabauer.quanta.backend.resources.FileMetadataDto;
import dev.rabauer.quanta.backend.storage.FileMetadata;
import dev.rabauer.quanta.backend.storage.FileMetadataRepository;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@ApplicationScoped
public class RetrievalService {
    private static final Logger LOG = Logger.getLogger(RetrievalService.class);
    @Inject
    FileMetadataRepository fileMetadataRepository;
    @Inject
    ExtractionRepository extractionRepository;
    @Inject
    EmbeddingService embeddingService;

    static final int FULL_TEXT_LIMIT = 20;

    /** Hybrid search: full-text hits first, then semantic hits, de-duplicated by path. */
    public List<FileMetadataDto> findFiles(String prompt) {
        return mergeDistinct(findFilesFullText(prompt), findFilesSemantic(prompt));
    }

    /** Ranked Postgres full-text search; extracted but not yet indexed files are returned without summary/tags. */
    public List<FileMetadataDto> findFilesFullText(String query) {
        List<FullTextHit> hits;
        try {
            hits = extractionRepository.searchFullText(query, FULL_TEXT_LIMIT);
        } catch (RuntimeException e) {
            LOG.warn("Full-text search failed, continuing without it", e);
            return List.of();
        }
        return hits.stream()
                .map(hit -> {
                    FileMetadata metadata = fileMetadataRepository.findById(hit.sourcePath());
                    return metadata != null
                            ? entityToDto(metadata)
                            : new FileMetadataDto(extractFileName(hit.sourcePath()), hit.sourcePath(),
                            hit.lastModified(), null, null, null);
                })
                .toList();
    }

    List<FileMetadataDto> findFilesSemantic(String prompt) {
        return embeddingService
                .getSimilarFiles(prompt)
                .stream()
                .map(fileMetadataRepository::findByIdOptional)
                .filter(Optional::isPresent)
                .map(Optional::get)
                .map(this::entityToDto)
                .toList();
    }

    /** Concatenates the lists, dropping later entries whose path was already seen. */
    static List<FileMetadataDto> mergeDistinct(List<FileMetadataDto> first, List<FileMetadataDto> second) {
        Map<String, FileMetadataDto> byPath = new LinkedHashMap<>();
        first.forEach(dto -> byPath.putIfAbsent(dto.path(), dto));
        second.forEach(dto -> byPath.putIfAbsent(dto.path(), dto));
        return new ArrayList<>(byPath.values());
    }

    /** Metadata of one file; files that are only extracted (not indexed) come back without summary/tags. */
    public Optional<FileMetadataDto> findFile(String path) {
        FileMetadata metadata = fileMetadataRepository.findById(path);
        if (metadata != null) {
            return Optional.of(entityToDto(metadata));
        }
        return Optional.ofNullable(extractionRepository.findById(path))
                .map(e -> new FileMetadataDto(extractFileName(e.sourcePath), e.sourcePath, e.sourceLastModified,
                        null, null, null));
    }

    public List<FileMetadataDto> findFilesByTag(String tag) {
        return fileMetadataRepository.findByTag(tag).stream()
                .map(this::entityToDto)
                .toList();
    }

    private FileMetadataDto entityToDto(FileMetadata fileMetadata) {
        String path = fileMetadata.getPath();
        return new FileMetadataDto(
                extractFileName(path),
                path,
                fileMetadata.getLastModified(),
                fileMetadata.getSummary(),
                fileMetadata.getTags(),
                fileMetadata.getRelations()
        );
    }

    private String extractFileName(String path) {
        if (path == null || path.isBlank()) {
            return "";
        }

        try {
            Path filePath = Path.of(path);
            Path fileName = filePath.getFileName();
            return fileName != null ? fileName.toString() : path;
        } catch (InvalidPathException ignored) {
            return path;
        }
    }
}
