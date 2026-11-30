package dev.rabauer.quanta.backend.services;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.rabauer.quanta.backend.resources.ChatMessageRequest;
import dev.rabauer.quanta.backend.resources.ChatRequest;
import dev.rabauer.quanta.backend.resources.ChatResponse;
import dev.rabauer.quanta.backend.resources.SourceDto;
import dev.rabauer.quanta.backend.storage.FileNames;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@ApplicationScoped
public class ChatService {

    /** A follow-up shorter than this is searched together with the previous user question. */
    static final int SHORT_FOLLOW_UP_CHARS = 30;

    /** A last, truncated chunk is only worth including if at least this much of the budget is left. */
    static final int MIN_TRUNCATED_CHUNK_CHARS = 400;

    @Inject
    ChatModel chatModel;

    @Inject
    RetrievalService retrievalService;

    /** Maximum number of document chunks handed to the model. */
    @ConfigProperty(name = "quanta.chat.max-chunks", defaultValue = "8")
    int maxChunks;

    /** Character budget for the document text in the system prompt (the model's num-ctx must fit it). */
    @ConfigProperty(name = "quanta.chat.context-chars", defaultValue = "12000")
    int contextChars;

    /** Number of most recent conversation messages forwarded to the model. */
    @ConfigProperty(name = "quanta.chat.max-history-messages", defaultValue = "6")
    int maxHistoryMessages;

    /** The document text placed into the prompt and the chunks it was built from. */
    record Context(String text, List<ChunkHit> used) {
    }

    public ChatResponse chat(ChatRequest request) {
        List<ChatMessageRequest> messages = request.messages();
        if (messages == null || messages.isEmpty()) {
            throw new BadRequestException("messages must not be empty");
        }

        String userQuery = lastUserMessage(messages, 0);
        if (userQuery == null) {
            throw new BadRequestException("at least one user message is required");
        }
        if (userQuery.isBlank()) {
            throw new BadRequestException("user message content must not be blank");
        }

        List<ChunkHit> hits = retrievalService.findChunks(retrievalQuery(messages, userQuery), maxChunks);
        Context context = buildContext(hits, contextChars);

        List<dev.langchain4j.data.message.ChatMessage> lcMessages = new ArrayList<>();
        lcMessages.add(SystemMessage.from(systemPrompt(context)));
        for (ChatMessageRequest msg : trimHistory(messages, maxHistoryMessages)) {
            if ("user".equals(msg.role())) {
                lcMessages.add(UserMessage.from(msg.content()));
            } else {
                lcMessages.add(AiMessage.from(msg.content()));
            }
        }

        String answer = chatModel.chat(lcMessages).aiMessage().text();
        return new ChatResponse(answer, sources(context.used()));
    }

    private static String lastUserMessage(List<ChatMessageRequest> messages, int skip) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if ("user".equals(messages.get(i).role()) && skip-- == 0) {
                return messages.get(i).content();
            }
        }
        return null;
    }

    /** The question used for retrieval; a very short follow-up is combined with the previous question. */
    static String retrievalQuery(List<ChatMessageRequest> messages, String userQuery) {
        if (userQuery.strip().length() < SHORT_FOLLOW_UP_CHARS) {
            String previous = lastUserMessage(messages, 1);
            if (previous != null && !previous.isBlank()) {
                return previous.strip() + " " + userQuery.strip();
            }
        }
        return userQuery;
    }

    /** The last {@code max} user/assistant messages, starting with a user message. */
    static List<ChatMessageRequest> trimHistory(List<ChatMessageRequest> messages, int max) {
        List<ChatMessageRequest> relevant = messages.stream()
                .filter(m -> m.content() != null && ("user".equals(m.role()) || "assistant".equals(m.role())))
                .toList();
        List<ChatMessageRequest> tail = relevant.subList(Math.max(0, relevant.size() - Math.max(1, max)),
                relevant.size());
        int first = 0;
        while (first < tail.size() - 1 && !"user".equals(tail.get(first).role())) {
            first++;
        }
        return tail.subList(first, tail.size());
    }

    /**
     * Numbered excerpts (file, page, text) in rank order within the character budget. A chunk that does not fit is
     * cut if enough budget remains for it to be useful, otherwise skipped.
     */
    static Context buildContext(List<ChunkHit> hits, int budgetChars) {
        StringBuilder text = new StringBuilder();
        List<ChunkHit> used = new ArrayList<>();
        int remaining = budgetChars;
        for (ChunkHit hit : hits) {
            if (hit.text() == null || hit.text().isBlank()) {
                continue;
            }
            String header = "[" + (used.size() + 1) + "] " + FileNames.of(hit.path())
                    + (hit.page() != null ? ", page " + hit.page() : "") + "\n";
            String body = hit.text().strip();
            int available = remaining - header.length() - 2; // 2 = blank line after the entry
            if (available < body.length()) {
                if (available < MIN_TRUNCATED_CHUNK_CHARS) {
                    continue;
                }
                body = body.substring(0, available - 2) + " …";
                hit = new ChunkHit(hit.path(), hit.page(), hit.chunk(), body, hit.score());
            }
            String entry = header + body + "\n\n";
            text.append(entry);
            used.add(hit);
            remaining -= entry.length();
        }
        return new Context(text.toString().strip(), used);
    }

    static String systemPrompt(Context context) {
        String intro = """
                You answer questions about the user's own documents. Use only the excerpts below.
                Answer in the language of the question. Be concise and factual, and quote exact figures as they \
                appear in the excerpts.
                When you use an excerpt, cite it in the form [file name, page N] (omit the page if there is none).
                If the excerpts do not contain the answer, say so plainly and do not guess.

                """;
        return intro + (context.used().isEmpty()
                ? "No relevant excerpts were found in the indexed documents."
                : "Excerpts:\n\n" + context.text());
    }

    /** One source per file whose chunks were used, in rank order, with the page of its best chunk. */
    static List<SourceDto> sources(List<ChunkHit> used) {
        Map<String, SourceDto> byPath = new LinkedHashMap<>();
        for (ChunkHit hit : used) {
            byPath.putIfAbsent(hit.path(), new SourceDto(FileNames.of(hit.path()), hit.path(), hit.page()));
        }
        return new ArrayList<>(byPath.values());
    }
}
