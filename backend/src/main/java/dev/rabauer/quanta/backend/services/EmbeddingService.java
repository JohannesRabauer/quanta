package dev.rabauer.quanta.backend.services;

import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingSearchResult;
import dev.rabauer.quanta.backend.storage.FileNames;
import io.quarkiverse.langchain4j.pgvector.PgVectorEmbeddingStore;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static dev.langchain4j.store.embedding.filter.MetadataFilterBuilder.metadataKey;

/**
 * Chunk-level vector index: every file is stored as several overlapping chunks, each with the metadata
 * {@code path}, {@code chunk} (index) and, for paged documents, {@code page}.
 */
@ApplicationScoped
public class EmbeddingService {

    static final String META_PATH = "path";
    static final String META_PAGE = "page";
    static final String META_CHUNK = "chunk";
    private static final int EMBED_BATCH = 16;

    @Inject
    EmbeddingModel embeddingModel;

    @Inject
    PgVectorEmbeddingStore embeddingStore;

    @ConfigProperty(name = "quanta.indexing.chunk-chars", defaultValue = "3000")
    int chunkChars;

    @ConfigProperty(name = "quanta.indexing.chunk-overlap-chars", defaultValue = "300")
    int chunkOverlapChars;

    /** Models such as qwen3-embedding expect queries (not documents) to carry an instruction prefix. */
    @ConfigProperty(name = "quanta.embedding.query-instruction-enabled", defaultValue = "false")
    boolean queryInstructionEnabled;

    @ConfigProperty(name = "quanta.embedding.query-instruction",
            defaultValue = "Given a search query, retrieve relevant passages from the documents that answer the query")
    String queryInstruction;

    /**
     * (Re-)indexes the text of one file: removes all existing chunks of the path, splits the text and stores one
     * embedding per chunk. Returns the number of chunks stored.
     */
    public int indexFile(String path, String text) {
        removeFile(path);
        List<Chunker.Chunk> chunks = Chunker.chunk(text, chunkChars, chunkOverlapChars);
        String name = FileNames.of(path);
        for (int from = 0; from < chunks.size(); from += EMBED_BATCH) {
            List<Chunker.Chunk> batch = chunks.subList(from, Math.min(chunks.size(), from + EMBED_BATCH));
            // The file name is part of what is embedded (not of what is stored), so titles are searchable.
            List<TextSegment> toEmbed = batch.stream()
                    .map(c -> TextSegment.from(name + "\n" + c.text()))
                    .toList();
            List<Embedding> embeddings = embeddingModel.embedAll(toEmbed).content();
            List<TextSegment> stored = batch.stream().map(c -> segment(path, c)).toList();
            embeddingStore.addAll(embeddings, stored);
        }
        return chunks.size();
    }

    private static TextSegment segment(String path, Chunker.Chunk chunk) {
        Metadata metadata = new Metadata().put(META_PATH, path).put(META_CHUNK, chunk.index());
        if (chunk.page() != null) {
            metadata.put(META_PAGE, chunk.page());
        }
        return TextSegment.from(chunk.text(), metadata);
    }

    /** Removes every chunk of the file (no-op for null/blank paths). */
    public void removeFile(String path) {
        if (path != null && !path.isBlank()) {
            embeddingStore.removeAll(metadataKey(META_PATH).isEqualTo(path));
        }
    }

    String queryText(String query) {
        return queryInstructionEnabled ? "Instruct: " + queryInstruction + "\nQuery: " + query : query;
    }

    /**
     * Vector search over all chunks, best first.
     *
     * @param onlyPaths restricts the candidates to these files (pushed into the SQL query); null = no restriction,
     *                  an empty collection matches nothing
     */
    public List<ChunkHit> searchChunks(String query, int maxChunks, double minScore, Collection<String> onlyPaths) {
        if (maxChunks <= 0 || (onlyPaths != null && onlyPaths.isEmpty())) {
            return List.of();
        }
        Embedding embedding = embeddingModel.embed(queryText(query)).content();
        EmbeddingSearchRequest.EmbeddingSearchRequestBuilder request = EmbeddingSearchRequest.builder()
                .queryEmbedding(embedding)
                .maxResults(maxChunks);
        if (minScore > 0.0) {
            request.minScore(minScore);
        }
        if (onlyPaths != null) {
            request.filter(metadataKey(META_PATH).isIn(onlyPaths));
        }
        EmbeddingSearchResult<TextSegment> result = embeddingStore.search(request.build());
        return result.matches().stream()
                .map(EmbeddingService::toHit)
                .filter(hit -> hit.path() != null)
                .sorted(Comparator.comparingDouble(ChunkHit::score).reversed())
                .toList();
    }

    private static ChunkHit toHit(EmbeddingMatch<TextSegment> match) {
        TextSegment segment = match.embedded();
        Metadata metadata = segment.metadata();
        return new ChunkHit(metadata.getString(META_PATH), metadata.getInteger(META_PAGE),
                metadata.getInteger(META_CHUNK), segment.text(), match.score());
    }

    /** The best chunk of every file, ordered by descending score. */
    public static List<ChunkHit> bestPerFile(List<ChunkHit> hits) {
        Map<String, ChunkHit> best = new LinkedHashMap<>();
        for (ChunkHit hit : hits) {
            best.merge(hit.path(), hit, (a, b) -> b.score() > a.score() ? b : a);
        }
        List<ChunkHit> out = new ArrayList<>(best.values());
        out.sort(Comparator.comparingDouble(ChunkHit::score).reversed());
        return out;
    }
}
