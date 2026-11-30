package dev.rabauer.quanta.backend.services;

import dev.rabauer.quanta.backend.extraction.ExtractionRepository;
import dev.rabauer.quanta.backend.extraction.FullTextHit;
import dev.rabauer.quanta.backend.resources.FileMetadataDto;
import dev.rabauer.quanta.backend.storage.FileMetadata;
import dev.rabauer.quanta.backend.storage.FileMetadataRepository;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@ApplicationScoped
public class RetrievalService {
    private static final Logger LOG = Logger.getLogger(RetrievalService.class);

    /**
     * Constant used by Reciprocal Rank Fusion when combining the vector and keyword rankings.
     * Higher values flatten the influence of top ranks; 60 is the commonly used default.
     */
    private static final int RRF_RANK_CONSTANT = 60;

    /** Maximum number of exact full-text hits (extracted document text) per search. */
    static final int FULL_TEXT_LIMIT = 20;

    @Inject
    FileMetadataRepository fileMetadataRepository;
    @Inject
    ExtractionRepository extractionRepository;
    @Inject
    EmbeddingService embeddingService;

    @ConfigProperty(name = "quanta.search.default-top-k", defaultValue = "10")
    int defaultTopK;

    public List<FileMetadataDto> findFiles(String prompt) {
        return findFiles(prompt, SearchFilters.none(), null);
    }

    /**
     * Hybrid search in two tiers, de-duplicated by path, with the filters applied to every hit:
     * <ol>
     *   <li>exact hits: Postgres full-text search over the extracted text of the whole document
     *       (German + English), so exact terms such as invoice numbers or names always come first;</li>
     *   <li>fused hits: vector similarity and keyword matches on summary, tags and path, combined with
     *       Reciprocal Rank Fusion and limited to {@code topK}.</li>
     * </ol>
     *
     * @param prompt  the search query
     * @param filters optional filters (extension, modified date range, tag)
     * @param topK    optional override for the number of fused results; falls back to the configured default
     *                when {@code null} or non-positive
     */
    public List<FileMetadataDto> findFiles(String prompt, SearchFilters filters, Integer topK) {
        int effectiveTopK = (topK != null && topK > 0) ? topK : defaultTopK;

        List<FileMetadataDto> exact = findFilesFullText(prompt, Math.max(FULL_TEXT_LIMIT, effectiveTopK));

        List<String> vectorRanked = embeddingService.getSimilarFiles(prompt);
        List<String> keywordRanked = fileMetadataRepository.searchByKeyword(prompt, effectiveTopK);
        List<FileMetadataDto> fused = fuseRankings(vectorRanked, keywordRanked, effectiveTopK).stream()
                .map(fileMetadataRepository::findByIdOptional)
                .filter(Optional::isPresent)
                .map(Optional::get)
                .map(this::entityToDto)
                .toList();

        return mergeDistinct(exact, fused).stream()
                .filter(dto -> matchesFilters(dto, filters))
                .toList();
    }

    /** Ranked Postgres full-text search; extracted but not yet indexed files are returned without summary/tags. */
    public List<FileMetadataDto> findFilesFullText(String query) {
        return findFilesFullText(query, SearchFilters.none());
    }

    /** {@link #findFilesFullText(String)} with the given filters applied. */
    public List<FileMetadataDto> findFilesFullText(String query, SearchFilters filters) {
        return findFilesFullText(query, FULL_TEXT_LIMIT).stream()
                .filter(dto -> matchesFilters(dto, filters))
                .toList();
    }

    private List<FileMetadataDto> findFilesFullText(String query, int limit) {
        List<FullTextHit> hits;
        try {
            hits = extractionRepository.searchFullText(query, limit);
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

    /** Concatenates the lists, dropping later entries whose path was already seen. */
    static List<FileMetadataDto> mergeDistinct(List<FileMetadataDto> first, List<FileMetadataDto> second) {
        Map<String, FileMetadataDto> byPath = new LinkedHashMap<>();
        first.forEach(dto -> byPath.putIfAbsent(dto.path(), dto));
        second.forEach(dto -> byPath.putIfAbsent(dto.path(), dto));
        return new ArrayList<>(byPath.values());
    }

    /**
     * Combines two ranked lists using Reciprocal Rank Fusion: each path's score is the sum of
     * 1 / (RRF_RANK_CONSTANT + rank) across every list it appears in (rank is 0-based position).
     * Paths present in only one list still receive a score, so a strong vector-only or
     * keyword-only match isn't discarded just because the other signal missed it.
     */
    private List<String> fuseRankings(List<String> vectorRanked, List<String> keywordRanked, int topK) {
        Map<String, Double> fusedScores = new LinkedHashMap<>();
        addRankScores(fusedScores, vectorRanked);
        addRankScores(fusedScores, keywordRanked);

        return fusedScores.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .map(Map.Entry::getKey)
                .limit(topK)
                .toList();
    }

    private void addRankScores(Map<String, Double> fusedScores, List<String> rankedPaths) {
        for (int rank = 0; rank < rankedPaths.size(); rank++) {
            double rankScore = 1.0 / (RRF_RANK_CONSTANT + rank + 1);
            fusedScores.merge(rankedPaths.get(rank), rankScore, Double::sum);
        }
    }

    private boolean matchesFilters(FileMetadataDto file, SearchFilters filters) {
        if (filters == null || filters.isEmpty()) {
            return true;
        }

        if (filters.extension() != null) {
            if (!filters.extension().equalsIgnoreCase(extractExtension(file.path()))) {
                return false;
            }
        }

        Long lastModified = file.lastModified();
        if (filters.modifiedAfter() != null && (lastModified == null || lastModified < filters.modifiedAfter())) {
            return false;
        }
        if (filters.modifiedBefore() != null && (lastModified == null || lastModified > filters.modifiedBefore())) {
            return false;
        }

        if (filters.tag() != null) {
            List<String> tags = splitTags(file.tags());
            if (tags.stream().noneMatch(existingTag -> existingTag.equalsIgnoreCase(filters.tag()))) {
                return false;
            }
        }

        return true;
    }

    private String extractExtension(String path) {
        String fileName = extractFileName(path);
        int dotIndex = fileName.lastIndexOf('.');
        return (dotIndex >= 0 && dotIndex < fileName.length() - 1) ? fileName.substring(dotIndex + 1) : "";
    }

    private List<String> splitTags(String tags) {
        if (tags == null || tags.isBlank()) {
            return List.of();
        }

        return Arrays.stream(tags.split(","))
                .map(String::trim)
                .filter(tag -> !tag.isEmpty())
                .toList();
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
