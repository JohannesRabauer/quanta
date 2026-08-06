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

    @ConfigProperty(name = "quanta.chat.retrieval.top-k", defaultValue = "8")
    int topK = 8;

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

    public List<String> getSimilarFiles(String prompt) {
        Embedding embedding = embeddingModel.embed(prompt).content();
        EmbeddingSearchResult<TextSegment> result = embeddingStore.search(
                EmbeddingSearchRequest
                        .builder()
                        .queryEmbedding(embedding)
                        .maxResults(topK)
                        .build()
        );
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