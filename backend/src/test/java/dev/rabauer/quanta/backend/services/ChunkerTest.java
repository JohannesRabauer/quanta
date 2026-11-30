package dev.rabauer.quanta.backend.services;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChunkerTest {

    @Test
    void blankOrNullText_givesNoChunks() {
        assertTrue(Chunker.chunk(null, 500, 50).isEmpty());
        assertTrue(Chunker.chunk("  \n ", 500, 50).isEmpty());
    }

    @Test
    void shortText_isOneChunk_withoutPage() {
        List<Chunker.Chunk> chunks = Chunker.chunk("Hello world", 500, 50);

        assertEquals(1, chunks.size());
        assertEquals("Hello world", chunks.get(0).text());
        assertEquals(0, chunks.get(0).index());
        assertNull(chunks.get(0).page());
    }

    @Test
    void longText_isSplitIntoOverlappingChunks_coveringAllWords() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 400; i++) {
            sb.append("word").append(i).append(' ');
        }
        List<Chunker.Chunk> chunks = Chunker.chunk(sb.toString(), 500, 100);

        assertTrue(chunks.size() > 5);
        for (int i = 0; i < chunks.size(); i++) {
            assertEquals(i, chunks.get(i).index());
            assertTrue(chunks.get(i).text().length() <= 500);
        }
        for (int w = 0; w < 400; w++) {
            String word = "word" + w;
            assertTrue(chunks.stream().anyMatch(c -> (" " + c.text() + " ").contains(" " + word + " ")),
                    word + " must appear whole in some chunk");
        }
        // consecutive chunks overlap: the last word of a chunk starts the next one's neighbourhood
        for (int i = 0; i + 1 < chunks.size(); i++) {
            String[] words = chunks.get(i).text().split(" ");
            String lastWord = words[words.length - 1];
            assertTrue(chunks.get(i + 1).text().contains(lastWord), "chunk " + (i + 1) + " should repeat " + lastWord);
        }
    }

    @Test
    void preferParagraphBoundaries() {
        String p1 = "a".repeat(300);
        String p2 = "b".repeat(300);
        List<Chunker.Chunk> chunks = Chunker.chunk(p1 + "\n\n" + p2, 400, 0);

        assertEquals(2, chunks.size());
        assertEquals(p1, chunks.get(0).text());
        assertEquals(p2, chunks.get(1).text());
    }

    @Test
    void pageMarkers_areRemovedFromTextAndGiveThePage() {
        String text = "<!-- page 1 -->\nFirst page text.\n<!-- page 2 -->\nSecond page text.\n<!-- page 3 -->\nThird.\n";

        List<Chunker.Chunk> chunks = Chunker.chunk(text, 20, 0);

        assertFalse(chunks.stream().anyMatch(c -> c.text().contains("<!--")));
        assertEquals(1, chunks.get(0).page());
        Chunker.Chunk second = chunks.stream().filter(c -> c.text().contains("Second")).findFirst().orElseThrow();
        assertEquals(2, second.page());
        Chunker.Chunk third = chunks.stream().filter(c -> c.text().contains("Third")).findFirst().orElseThrow();
        assertEquals(3, third.page());
    }

    @Test
    void chunkSpanningPages_getsThePageOfItsMiddle() {
        String text = "<!-- page 1 -->\n" + "x".repeat(50) + "\n<!-- page 2 -->\n" + "y".repeat(500) + "\n";

        List<Chunker.Chunk> chunks = Chunker.chunk(text, 1000, 0);

        assertEquals(1, chunks.size());
        assertEquals(2, chunks.get(0).page());
    }

    @Test
    void textWithoutBreaks_isStillSplit_andTerminates() {
        List<Chunker.Chunk> chunks = Chunker.chunk("z".repeat(2500), 1000, 200);

        assertTrue(chunks.size() >= 3);
        assertTrue(chunks.stream().allMatch(c -> c.text().length() <= 1000));
    }

    @Test
    void stripPageMarkers_removesMarkerLines() {
        assertEquals("a\nb\n", Chunker.stripPageMarkers("<!-- page 1 -->\na\n<!-- page 2 -->\nb\n"));
    }

    @Test
    void tinyMaxChars_isRejected() {
        assertThrows(IllegalArgumentException.class, () -> Chunker.chunk("text", 10, 0));
    }
}
