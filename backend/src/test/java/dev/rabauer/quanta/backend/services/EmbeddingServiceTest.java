package dev.rabauer.quanta.backend.services;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingSearchResult;
import dev.langchain4j.store.embedding.filter.Filter;
import dev.langchain4j.data.document.Metadata;
import io.quarkiverse.langchain4j.pgvector.PgVectorEmbeddingStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

class EmbeddingServiceTest {

    private EmbeddingModel embeddingModel;
    private PgVectorEmbeddingStore embeddingStore;
    private EmbeddingService embeddingService;

    @BeforeEach
    void setUp() {
        embeddingModel = mock(EmbeddingModel.class);
        embeddingStore = mock(PgVectorEmbeddingStore.class);

        embeddingService = new EmbeddingService();
        embeddingService.embeddingModel = embeddingModel;
        embeddingService.embeddingStore = embeddingStore;
        embeddingService.chunkChars = 300;
        embeddingService.chunkOverlapChars = 50;
        embeddingService.queryInstructionEnabled = false;
        embeddingService.queryInstruction = "find passages";
    }

    private static Embedding dummyEmbedding() {
        return Embedding.from(new float[]{0.1f, 0.2f, 0.3f});
    }

    private static EmbeddingMatch<TextSegment> match(String path, Integer page, int chunk, String text, double score) {
        Metadata metadata = new Metadata().put("path", path).put("chunk", chunk);
        if (page != null) {
            metadata.put("page", page);
        }
        return new EmbeddingMatch<>(score, "id", dummyEmbedding(), TextSegment.from(text, metadata));
    }

    @SuppressWarnings("unchecked")
    private void stubEmbedAll() {
        when(embeddingModel.embedAll(anyList())).thenAnswer(inv -> {
            List<TextSegment> in = inv.getArgument(0);
            List<Embedding> out = new ArrayList<>();
            in.forEach(x -> out.add(dummyEmbedding()));
            return Response.from(out);
        });
    }

    @Test
    void indexFile_removesOldChunksFirst_thenStoresOneEmbeddingPerChunk_withMetadata() {
        stubEmbedAll();
        String text = "<!-- page 1 -->\n" + "Alpha sentence. ".repeat(30) + "\n<!-- page 2 -->\n" + "Beta sentence. ".repeat(30);

        int count = embeddingService.indexFile("/docs/a.pdf", text);

        assertTrue(count >= 3, "two pages of ~450 chars with 300 char chunks");
        InOrder order = inOrder(embeddingStore);
        order.verify(embeddingStore).removeAll(any(Filter.class));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<TextSegment>> segments = ArgumentCaptor.forClass(List.class);
        order.verify(embeddingStore).addAll(anyList(), segments.capture());
        List<TextSegment> stored = segments.getValue();
        assertEquals(count, stored.size());
        for (int i = 0; i < stored.size(); i++) {
            assertEquals("/docs/a.pdf", stored.get(i).metadata().getString("path"));
            assertEquals(i, stored.get(i).metadata().getInteger("chunk"));
            assertNotNull(stored.get(i).metadata().getInteger("page"));
            assertTrue(!stored.get(i).text().contains("<!--"), "page markers are not part of the chunk text");
        }
        assertEquals(1, stored.get(0).metadata().getInteger("page"));
        assertEquals(2, stored.get(stored.size() - 1).metadata().getInteger("page"));
    }

    @Test
    void indexFile_embedsFileNameTogetherWithChunk_butStoresOnlyChunkText() {
        stubEmbedAll();

        embeddingService.indexFile("/docs/Gangstaria.pdf", "Length 1,240 meters");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<TextSegment>> embedded = ArgumentCaptor.forClass(List.class);
        verify(embeddingModel).embedAll(embedded.capture());
        assertEquals("Gangstaria.pdf\nLength 1,240 meters", embedded.getValue().get(0).text());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<TextSegment>> stored = ArgumentCaptor.forClass(List.class);
        verify(embeddingStore).addAll(anyList(), stored.capture());
        assertEquals("Length 1,240 meters", stored.getValue().get(0).text());
        assertNull(stored.getValue().get(0).metadata().getInteger("page"));
    }

    @Test
    void indexFile_blankText_onlyRemovesExistingChunks() {
        assertEquals(0, embeddingService.indexFile("/docs/empty.txt", "  \n"));

        verify(embeddingStore).removeAll(any(Filter.class));
        verify(embeddingStore, never()).addAll(anyList(), anyList());
        verifyNoInteractions(embeddingModel);
    }

    @Test
    void removeFile_usesMetadataFilter_andIgnoresBlankPaths() {
        embeddingService.removeFile("/docs/a.pdf");
        embeddingService.removeFile(" ");
        embeddingService.removeFile(null);

        verify(embeddingStore, times(1)).removeAll(any(Filter.class));
    }

    @Test
    void searchChunks_returnsHitsBestFirst_withPageAndChunk() {
        when(embeddingModel.embed(any(String.class))).thenReturn(Response.from(dummyEmbedding()));
        when(embeddingStore.search(any(EmbeddingSearchRequest.class))).thenReturn(new EmbeddingSearchResult<>(List.of(
                match("/a.pdf", 2, 5, "low", 0.6), match("/b.pdf", null, 0, "high", 0.9))));

        List<ChunkHit> hits = embeddingService.searchChunks("q", 5, 0.5, null);

        assertEquals(List.of("/b.pdf", "/a.pdf"), hits.stream().map(ChunkHit::path).toList());
        assertEquals(2, hits.get(1).page());
        assertEquals(5, hits.get(1).chunk());
        assertEquals("high", hits.get(0).text());
    }

    @Test
    void searchChunks_passesMaxResultsMinScoreAndPathFilter() {
        when(embeddingModel.embed(any(String.class))).thenReturn(Response.from(dummyEmbedding()));
        when(embeddingStore.search(any(EmbeddingSearchRequest.class))).thenReturn(new EmbeddingSearchResult<>(List.of()));

        embeddingService.searchChunks("q", 7, 0.55, List.of("/a.pdf", "/b.pdf"));

        ArgumentCaptor<EmbeddingSearchRequest> request = ArgumentCaptor.forClass(EmbeddingSearchRequest.class);
        verify(embeddingStore).search(request.capture());
        assertEquals(7, request.getValue().maxResults());
        assertEquals(0.55, request.getValue().minScore());
        assertNotNull(request.getValue().filter());
    }

    @Test
    void searchChunks_emptyPathRestriction_matchesNothingWithoutQuerying() {
        assertTrue(embeddingService.searchChunks("q", 5, 0.0, List.of()).isEmpty());

        verifyNoInteractions(embeddingModel, embeddingStore);
    }

    @Test
    void searchChunks_ignoresLegacyRowsWithoutPathMetadata() {
        when(embeddingModel.embed(any(String.class))).thenReturn(Response.from(dummyEmbedding()));
        when(embeddingStore.search(any(EmbeddingSearchRequest.class))).thenReturn(new EmbeddingSearchResult<>(List.of(
                new EmbeddingMatch<>(0.9, "old", dummyEmbedding(), TextSegment.from("/old/path.txt")))));

        assertTrue(embeddingService.searchChunks("q", 5, 0.0, null).isEmpty());
    }

    @Test
    void queryText_addsInstructionOnlyWhenEnabled() {
        assertEquals("hello", embeddingService.queryText("hello"));

        embeddingService.queryInstructionEnabled = true;

        assertEquals("Instruct: find passages\nQuery: hello", embeddingService.queryText("hello"));
    }

    @Test
    void bestPerFile_keepsHighestScoringChunkOfEachFile_orderedByScore() {
        List<ChunkHit> best = EmbeddingService.bestPerFile(List.of(
                new ChunkHit("/a", 1, 0, "a-low", 0.5),
                new ChunkHit("/b", 1, 0, "b", 0.7),
                new ChunkHit("/a", 4, 3, "a-high", 0.9),
                new ChunkHit("/a", 2, 1, "a-mid", 0.6)));

        assertEquals(2, best.size());
        assertEquals("a-high", best.get(0).text());
        assertEquals(4, best.get(0).page());
        assertEquals("/b", best.get(1).path());
    }
}
