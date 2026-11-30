package dev.rabauer.quanta.backend.services;

import dev.rabauer.quanta.backend.resources.ChatMessageRequest;
import dev.rabauer.quanta.backend.resources.SourceDto;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatServiceTest {

    private static ChatMessageRequest user(String c) {
        return new ChatMessageRequest("user", c);
    }

    private static ChatMessageRequest assistant(String c) {
        return new ChatMessageRequest("assistant", c);
    }

    @Test
    void buildContext_numbersChunks_withFileAndPage() {
        ChatService.Context context = ChatService.buildContext(List.of(
                new ChunkHit("/docs/Gangstaria.pdf", 4, 2, "Length 1,240 meters\nCrew Capacity 2,100", 0.9),
                new ChunkHit("/docs/notes.txt", null, 0, "Plain note", 0.7)), 10_000);

        assertTrue(context.text().contains("[1] Gangstaria.pdf, page 4\nLength 1,240 meters"));
        assertTrue(context.text().contains("[2] notes.txt\nPlain note"));
        assertFalse(context.text().contains("null"));
        assertEquals(2, context.used().size());
    }

    @Test
    void buildContext_staysWithinBudget_cuttingTheLastChunkOrSkippingTooSmallRemainders() {
        ChunkHit big = new ChunkHit("/a.txt", null, 0, "a".repeat(1000), 0.9);
        ChunkHit second = new ChunkHit("/b.txt", null, 0, "b".repeat(1000), 0.8);
        ChunkHit third = new ChunkHit("/c.txt", null, 0, "c".repeat(1000), 0.7);

        ChatService.Context context = ChatService.buildContext(List.of(big, second, third), 1700);

        assertTrue(context.text().length() <= 1700);
        assertEquals(List.of("/a.txt", "/b.txt"), context.used().stream().map(ChunkHit::path).toList());
        assertTrue(context.used().get(1).text().endsWith("…"));

        ChatService.Context tight = ChatService.buildContext(List.of(big, second), 1100);
        assertEquals(List.of("/a.txt"), tight.used().stream().map(ChunkHit::path).toList());
    }

    @Test
    void buildContext_noChunks_isEmpty() {
        ChatService.Context context = ChatService.buildContext(List.of(), 1000);

        assertEquals("", context.text());
        assertTrue(context.used().isEmpty());
        assertTrue(ChatService.systemPrompt(context).contains("No relevant excerpts"));
    }

    @Test
    void sources_areOnePerFile_inRankOrder_withPageOfBestChunk() {
        List<SourceDto> sources = ChatService.sources(List.of(
                new ChunkHit("/a.pdf", 3, 1, "x", 0.9),
                new ChunkHit("/b.txt", null, 0, "y", 0.8),
                new ChunkHit("/a.pdf", 7, 5, "z", 0.7)));

        assertEquals(List.of(new SourceDto("a.pdf", "/a.pdf", 3), new SourceDto("b.txt", "/b.txt", null)), sources);
    }

    @Test
    void trimHistory_keepsTheLastMessages_startingWithAUserMessage() {
        List<ChatMessageRequest> messages = List.of(user("1"), assistant("2"), user("3"), assistant("4"), user("5"));

        List<ChatMessageRequest> trimmed = ChatService.trimHistory(messages, 4);

        // last 4 are assistant(2), user(3), assistant(4), user(5): the leading assistant message is dropped
        assertEquals(List.of(user("3"), assistant("4"), user("5")), trimmed);
        assertEquals(messages, ChatService.trimHistory(messages, 10));
        assertEquals(List.of(user("5")), ChatService.trimHistory(messages, 1));
    }

    @Test
    void trimHistory_ignoresUnknownRolesAndNullContent() {
        List<ChatMessageRequest> trimmed = ChatService.trimHistory(
                List.of(new ChatMessageRequest("system", "ignored"), user("q"), new ChatMessageRequest("user", null)), 6);

        assertEquals(List.of(user("q")), trimmed);
    }

    @Test
    void retrievalQuery_combinesShortFollowUpsWithThePreviousQuestion() {
        List<ChatMessageRequest> messages = List.of(user("How long is the Gangstaria?"), assistant("1,240 m"),
                user("And the crew?"));

        assertEquals("How long is the Gangstaria? And the crew?", ChatService.retrievalQuery(messages, "And the crew?"));
        assertEquals("A long standalone question about something else entirely",
                ChatService.retrievalQuery(List.of(user("x"), user("A long standalone question about something else entirely")),
                        "A long standalone question about something else entirely"));
        assertEquals("Hi", ChatService.retrievalQuery(List.of(user("Hi")), "Hi"));
    }
}
