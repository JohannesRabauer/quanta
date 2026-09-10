package dev.rabauer.quanta.backend.services;

import dev.rabauer.quanta.backend.resources.FileMetadataDto;
import dev.rabauer.quanta.backend.storage.FileMetadata;
import dev.rabauer.quanta.backend.storage.FileMetadataRepository;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@ApplicationScoped
public class RetrievalService {

    /**
     * Constant used by Reciprocal Rank Fusion when combining the vector and keyword rankings.
     * Higher values flatten the influence of top ranks; 60 is the commonly used default.
     */
    private static final int RRF_RANK_CONSTANT = 60;

    @Inject
    FileMetadataRepository fileMetadataRepository;
    @Inject
    EmbeddingService embeddingService;

    @ConfigProperty(name = "quanta.search.default-top-k", defaultValue = "10")
    int defaultTopK;

    public List<FileMetadataDto> findFiles(String prompt) {
        return findFiles(prompt, SearchFilters.none(), null);
    }

    /**
     * Hybrid search: fuses vector similarity matches with keyword/full-text matches using
     * Reciprocal Rank Fusion, then applies the requested filters before mapping to DTOs.
     *
     * @param prompt  the search query
     * @param filters optional filters (extension, modified date range, tag)
     * @param topK    optional override for the number of results to consider; falls back to the
     *                configured default when {@code null} or non-positive
     */
    public List<FileMetadataDto> findFiles(String prompt, SearchFilters filters, Integer topK) {
        int effectiveTopK = (topK != null && topK > 0) ? topK : defaultTopK;

        List<String> vectorRanked = embeddingService.getSimilarFiles(prompt);
        List<String> keywordRanked = fileMetadataRepository.searchByKeyword(prompt, effectiveTopK);

        List<String> fusedPaths = fuseRankings(vectorRanked, keywordRanked, effectiveTopK);

        return fusedPaths.stream()
                .map(fileMetadataRepository::findByIdOptional)
                .filter(Optional::isPresent)
                .map(Optional::get)
                .filter(metadata -> matchesFilters(metadata, filters))
                .map(this::entityToDto)
                .toList();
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

    private boolean matchesFilters(FileMetadata metadata, SearchFilters filters) {
        if (filters == null || filters.isEmpty()) {
            return true;
        }

        if (filters.extension() != null) {
            if (!filters.extension().equalsIgnoreCase(extractExtension(metadata.getPath()))) {
                return false;
            }
        }

        Long lastModified = metadata.getLastModified();
        if (filters.modifiedAfter() != null && (lastModified == null || lastModified < filters.modifiedAfter())) {
            return false;
        }
        if (filters.modifiedBefore() != null && (lastModified == null || lastModified > filters.modifiedBefore())) {
            return false;
        }

        if (filters.tag() != null) {
            List<String> tags = splitTags(metadata.getTags());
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
