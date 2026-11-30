package dev.rabauer.quanta.backend.services;

import dev.rabauer.quanta.backend.extraction.ExtractionRepository;
import dev.rabauer.quanta.backend.resources.FileMetadataDto;
import dev.rabauer.quanta.backend.storage.FileMetadata;
import dev.rabauer.quanta.backend.storage.FileMetadataRepository;
import dev.rabauer.quanta.backend.storage.FileNames;
import dev.rabauer.quanta.backend.storage.FullTextSearchRepository;
import dev.rabauer.quanta.backend.storage.MarkdownText;
import dev.rabauer.quanta.backend.storage.TagLists;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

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

    /** Chunks fetched per wanted file: several chunks of one file collapse into one result. */
    static final int CHUNKS_PER_FILE = 4;

    /** Candidates for keyword/full-text search are over-fetched by this factor while filters are active. */
    static final int FILTER_OVERFETCH = 5;

    /** Snippets of vector hits are cut to this many characters. */
    static final int SNIPPET_CHARS = 350;

    @Inject
    FileMetadataRepository fileMetadataRepository;
    @Inject
    ExtractionRepository extractionRepository;
    @Inject
    FullTextSearchRepository fullTextSearchRepository;
    @Inject
    EmbeddingService embeddingService;

    @ConfigProperty(name = "quanta.search.default-top-k", defaultValue = "10")
    int defaultTopK;

    @ConfigProperty(name = "quanta.search.min-score", defaultValue = "0.0")
    double minScore;

    /**
     * Hybrid search in two tiers, de-duplicated by path, limited to {@code topK} files:
     * <ol>
     *   <li>exact hits: Postgres full-text search over the extracted text of the whole document
     *       (German + English), so exact terms such as invoice numbers or names always come first;</li>
     *   <li>fused hits: vector similarity of the document chunks (best chunk per file, above the minimum score)
     *       and keyword matches on summary, tags and path, combined with Reciprocal Rank Fusion.</li>
     * </ol>
     * Filters are pushed into the vector query (as a path restriction); the keyword and full-text candidates are
     * over-fetched and filtered afterwards.
     *
     * @param topK optional override for the number of results; falls back to the configured default when
     *             {@code null} or non-positive
     */
    public List<FileMetadataDto> findFiles(String prompt, SearchFilters filters, Integer topK) {
        int k = (topK != null && topK > 0) ? topK : defaultTopK;
        SearchFilters f = filters == null ? SearchFilters.none() : filters;
        int overfetch = f.isEmpty() ? 1 : FILTER_OVERFETCH;

        // Vector side: filters narrow the candidate files before the nearest-neighbour search.
        Set<String> allowed = f.isEmpty() ? null : allowedPaths(f);
        List<ChunkHit> bestChunks = EmbeddingService.bestPerFile(
                embeddingService.searchChunks(prompt, k * CHUNKS_PER_FILE, minScore, allowed));
        Map<String, ChunkHit> chunkByPath = new LinkedHashMap<>();
        bestChunks.forEach(hit -> chunkByPath.put(hit.path(), hit));
        List<String> vectorRanked = bestChunks.stream().map(ChunkHit::path).toList();

        List<String> keywordRanked = fileMetadataRepository.searchByKeyword(prompt, k * overfetch).stream()
                .filter(path -> allowed == null || allowed.contains(path))
                .toList();

        List<FileMetadataDto> exact = findFilesFullText(prompt, f, Math.max(FULL_TEXT_LIMIT, k) * overfetch).stream()
                .map(dto -> addVectorMatch(dto, chunkByPath.get(dto.path())))
                .toList();

        List<FileMetadataDto> fused = fuseRankings(vectorRanked, keywordRanked, k).stream()
                .map(fileMetadataRepository::findByIdOptional)
                .filter(Optional::isPresent)
                .map(Optional::get)
                .map(this::entityToDto)
                .map(dto -> addVectorMatch(dto, chunkByPath.get(dto.path())))
                .toList();

        return mergeDistinct(exact, fused).stream().limit(k).toList();
    }

    /** Fills snippet/page/score from the file's best chunk, keeping an existing (highlighted) snippet. */
    private static FileMetadataDto addVectorMatch(FileMetadataDto dto, ChunkHit chunk) {
        if (chunk == null) {
            return dto;
        }
        String snippet = dto.snippet() != null ? dto.snippet() : snippetOf(chunk.text());
        return dto.withMatch(snippet, chunk.page(), chunk.score());
    }

    static String snippetOf(String chunkText) {
        String text = MarkdownText.toPlainText(chunkText);
        if (text.length() <= SNIPPET_CHARS) {
            return text;
        }
        int cut = text.lastIndexOf(' ', SNIPPET_CHARS);
        return text.substring(0, cut > SNIPPET_CHARS / 2 ? cut : SNIPPET_CHARS) + " …";
    }

    /** Files (by path) of the metadata table that satisfy the filters. */
    private Set<String> allowedPaths(SearchFilters filters) {
        Set<String> paths = new LinkedHashSet<>();
        for (FileMetadata metadata : fileMetadataRepository.listAll()) {
            if (matchesFilters(entityToDto(metadata), filters)) {
                paths.add(metadata.getPath());
            }
        }
        return paths;
    }

    /** Ranked Postgres full-text search; extracted but not yet indexed files are returned without summary/tags. */
    public List<FileMetadataDto> findFilesFullText(String query, SearchFilters filters) {
        SearchFilters f = filters == null ? SearchFilters.none() : filters;
        return findFilesFullText(query, f, FULL_TEXT_LIMIT * (f.isEmpty() ? 1 : FILTER_OVERFETCH)).stream()
                .limit(FULL_TEXT_LIMIT)
                .toList();
    }

    private List<FileMetadataDto> findFilesFullText(String query, SearchFilters filters, int limit) {
        List<FullTextSearchRepository.Match> hits;
        try {
            hits = fullTextSearchRepository.search(query, limit);
        } catch (RuntimeException e) {
            LOG.warn("Full-text search failed, continuing without it", e);
            return List.of();
        }
        return hits.stream()
                .map(hit -> {
                    FileMetadata metadata = fileMetadataRepository.findById(hit.path());
                    FileMetadataDto dto = metadata != null
                            ? entityToDto(metadata)
                            : new FileMetadataDto(FileNames.of(hit.path()), hit.path(), hit.lastModified(), null,
                            null, null);
                    return dto.withMatch(hit.headline(), null, null);
                })
                .filter(dto -> matchesFilters(dto, filters))
                .toList();
    }

    /**
     * Chunks to ground a chat answer: the best vector chunks plus, for files that matched by exact full-text
     * search but are missing from the vector hits, their best chunk. Best first, at most {@code maxChunks}.
     */
    public List<ChunkHit> findChunks(String query, int maxChunks) {
        List<ChunkHit> vector = embeddingService.searchChunks(query, maxChunks, minScore, null);
        Set<String> vectorPaths = new LinkedHashSet<>();
        vector.forEach(hit -> vectorPaths.add(hit.path()));

        List<String> missing = new ArrayList<>();
        try {
            for (FullTextSearchRepository.Match hit : fullTextSearchRepository.search(query, 5)) {
                if (!vectorPaths.contains(hit.path()) && fileMetadataRepository.findById(hit.path()) != null) {
                    missing.add(hit.path());
                }
            }
        } catch (RuntimeException e) {
            LOG.warn("Full-text search failed, continuing without it", e);
        }
        List<ChunkHit> extra = missing.isEmpty() ? List.of() : EmbeddingService.bestPerFile(
                embeddingService.searchChunks(query, missing.size() * CHUNKS_PER_FILE, 0.0, missing));

        List<ChunkHit> all = new ArrayList<>(vector.subList(0, Math.min(vector.size(), maxChunks - extra.size())));
        all.addAll(extra);
        all.sort(java.util.Comparator.comparingDouble(ChunkHit::score).reversed());
        return all;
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
    static List<String> fuseRankings(List<String> vectorRanked, List<String> keywordRanked, int topK) {
        Map<String, Double> fusedScores = new LinkedHashMap<>();
        addRankScores(fusedScores, vectorRanked);
        addRankScores(fusedScores, keywordRanked);

        return fusedScores.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .map(Map.Entry::getKey)
                .limit(topK)
                .toList();
    }

    private static void addRankScores(Map<String, Double> fusedScores, List<String> rankedPaths) {
        for (int rank = 0; rank < rankedPaths.size(); rank++) {
            double rankScore = 1.0 / (RRF_RANK_CONSTANT + rank + 1);
            fusedScores.merge(rankedPaths.get(rank), rankScore, Double::sum);
        }
    }

    static boolean matchesFilters(FileMetadataDto file, SearchFilters filters) {
        if (filters == null || filters.isEmpty()) {
            return true;
        }

        if (filters.extension() != null
                && !filters.extension().equalsIgnoreCase(FileNames.extension(file.path()))) {
            return false;
        }

        Long lastModified = file.lastModified();
        if (filters.modifiedAfter() != null && (lastModified == null || lastModified < filters.modifiedAfter())) {
            return false;
        }
        if (filters.modifiedBefore() != null && (lastModified == null || lastModified > filters.modifiedBefore())) {
            return false;
        }

        if (filters.tag() != null) {
            return TagLists.parse(file.tags()).stream().anyMatch(tag -> tag.equalsIgnoreCase(filters.tag()));
        }
        return true;
    }

    /** Metadata of one file; files that are only extracted (not indexed) come back without summary/tags. */
    public Optional<FileMetadataDto> findFile(String path) {
        FileMetadata metadata = fileMetadataRepository.findById(path);
        if (metadata != null) {
            return Optional.of(entityToDto(metadata));
        }
        return Optional.ofNullable(extractionRepository.findById(path))
                .map(e -> new FileMetadataDto(FileNames.of(e.sourcePath), e.sourcePath, e.sourceLastModified,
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
                FileNames.of(path),
                path,
                fileMetadata.getLastModified(),
                fileMetadata.getSummary(),
                fileMetadata.getTags(),
                fileMetadata.getRelations()
        );
    }
}
