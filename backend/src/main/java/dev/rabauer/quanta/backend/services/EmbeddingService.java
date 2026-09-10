package dev.rabauer.quanta.backend.services;

import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingSearchResult;
import io.quarkiverse.langchain4j.pgvector.PgVectorEmbeddingStore;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.nio.file.Path;
import java.util.*;

import static dev.rabauer.quanta.backend.storage.FileMetadata.toAbsoluteFileString;

@ApplicationScoped
public class EmbeddingService {

    @Inject
    EmbeddingModel embeddingModel;

    @Inject
    PgVectorEmbeddingStore embeddingStore;

    @ConfigProperty(name = "quanta.search.default-top-k", defaultValue = "10")
    int defaultTopK;

    @ConfigProperty(name = "quanta.search.min-score", defaultValue = "0.0")
    double defaultMinScore;

    public void embedFileWithContent(String uuid, Path file, String content, String summary) {
        if (content == null || content.isBlank()) {
            return;
        }
        String absoluteFilePath = toAbsoluteFileString(file);
        Embedding embedding = embeddingModel.embed(
                TextSegment.textSegment(
                        content,
                        Metadata.from(
                                Map.of(
                                        "Path", absoluteFilePath,
                                        "Summary", summary
                                )
                        )
                )
        ).content();
        embeddingStore.addAll(
                List.of(uuid),
                List.of(embedding),
                List.of(TextSegment.textSegment(absoluteFilePath))
        );
    }

    /**
     * Removes the embedding(s) associated with the given vector UUIDs, e.g. when the
     * underlying file has been deleted from disk.
     */
    public void removeEmbeddings(Collection<String> vectorUUIDs) {
        if (vectorUUIDs == null || vectorUUIDs.isEmpty()) {
            return;
        }
        embeddingStore.removeAll(vectorUUIDs);
    }

    /**
     * Runs a vector similarity search using the configured default top-k and minimum score.
     * Kept for backward compatibility with callers that don't need per-request overrides.
     */
    public List<String> getSimilarFiles(String prompt) {
        return getSimilarFiles(prompt, defaultTopK, defaultMinScore);
    }

    /**
     * Runs a vector similarity search with an explicit top-k and minimum similarity score,
     * allowing callers to tune retrieval quality per request instead of relying on a fixed cutoff.
     */
    public List<String> getSimilarFiles(String prompt, int topK, double minScore) {
        Embedding embedding = embeddingModel.embed(prompt).content();
        EmbeddingSearchRequest.EmbeddingSearchRequestBuilder requestBuilder = EmbeddingSearchRequest
                .builder()
                .queryEmbedding(embedding)
                .maxResults(topK > 0 ? topK : defaultTopK);
        if (minScore > 0.0) {
            requestBuilder.minScore(minScore);
        }
        EmbeddingSearchResult<TextSegment> result = embeddingStore.search(requestBuilder.build());
        SequencedSet<String> seen = new LinkedHashSet<>();
        result
                .matches()
                .stream()
                .sorted(Comparator.comparingDouble(value -> ((EmbeddingMatch<TextSegment>) value).score()).reversed())
                .map(EmbeddingMatch::embedded)
                .map(TextSegment::text)
                .forEach(seen::add);
        return new ArrayList<>(seen);
    }
}