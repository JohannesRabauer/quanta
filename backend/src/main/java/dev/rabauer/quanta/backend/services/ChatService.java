package dev.rabauer.quanta.backend.services;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.rabauer.quanta.backend.resources.ChatMessageRequest;
import dev.rabauer.quanta.backend.resources.ChatRequest;
import dev.rabauer.quanta.backend.resources.ChatResponse;
import dev.rabauer.quanta.backend.resources.SourceDto;
import dev.rabauer.quanta.backend.storage.FileMetadata;
import dev.rabauer.quanta.backend.storage.FileMetadataRepository;
import io.smallrye.mutiny.Multi;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

@ApplicationScoped
public class ChatService {

    @Inject
    ChatModel chatModel;

    @Inject
    StreamingChatModel streamingChatModel;

    @Inject
    EmbeddingService embeddingService;

    @Inject
    FileMetadataRepository fileMetadataRepository;

    @Inject
    ChatAuditService chatAuditService;

    @ConfigProperty(name = "quanta.chat.history.max-messages", defaultValue = "20")
    int maxHistoryMessages = 20;

    @ConfigProperty(name = "quanta.chat.sources.max-display", defaultValue = "5")
    int maxDisplaySources = 5;

    // Holds the sources for the most recently streamed answer so the frontend can fetch them
    // once the token stream has finished (the SSE channel itself only carries answer text).
    private List<SourceDto> lastStreamSources = List.of();

    public ChatResponse chat(ChatRequest request) {
        List<ChatMessageRequest> messages = validateAndTrim(request);
        String userQuery = latestUserMessage(messages);

        List<FileMetadata> sources = retrieveSources(userQuery);
        String systemPrompt = buildSystemPrompt(sources);
        List<dev.langchain4j.data.message.ChatMessage> lcMessages = buildLangchainMessages(systemPrompt, messages);

        String answer = chatModel.chat(lcMessages).aiMessage().text();
        List<SourceDto> sourceDtos = toSourceDtos(sources);

        chatAuditService.logInteraction(userQuery, answer, sourceDtos);

        return new ChatResponse(answer, sourceDtos);
    }

    /**
     * Streams the assistant's answer token-by-token. Retrieved sources are computed up front and
     * exposed separately via {@link #getLastStreamSources()} once the stream completes, since the
     * SSE channel only carries plain answer text.
     */
    public Multi<String> chatStream(ChatRequest request) {
        List<ChatMessageRequest> messages = validateAndTrim(request);
        String userQuery = latestUserMessage(messages);

        List<FileMetadata> sources = retrieveSources(userQuery);
        String systemPrompt = buildSystemPrompt(sources);
        List<dev.langchain4j.data.message.ChatMessage> lcMessages = buildLangchainMessages(systemPrompt, messages);

        this.lastStreamSources = toSourceDtos(sources);

        return Multi.createFrom().emitter(emitter ->
                streamingChatModel.chat(lcMessages, new StreamingChatResponseHandler() {
                    @Override
                    public void onPartialResponse(String partialResponse) {
                        emitter.emit(partialResponse);
                    }

                    @Override
                    public void onCompleteResponse(dev.langchain4j.model.chat.response.ChatResponse response) {
                        emitter.complete();
                    }

                    @Override
                    public void onError(Throwable throwable) {
                        emitter.complete();
                    }
                }));
    }

    public List<SourceDto> getLastStreamSources() {
        return lastStreamSources;
    }

    private List<ChatMessageRequest> validateAndTrim(ChatRequest request) {
        List<ChatMessageRequest> messages = request.messages();
        if (messages == null || messages.isEmpty()) {
            throw new BadRequestException("messages must not be empty");
        }
        return trimHistory(messages, maxHistoryMessages);
    }

    private String latestUserMessage(List<ChatMessageRequest> messages) {
        String userQuery = messages.stream()
                .filter(m -> "user".equals(m.role()))
                .reduce((a, b) -> b)
                .map(ChatMessageRequest::content)
                .orElseThrow(() -> new BadRequestException("at least one user message is required"));

        if (userQuery.isBlank()) {
            throw new BadRequestException("user message content must not be blank");
        }
        return userQuery;
    }

    /**
     * Keeps the conversation history within a bounded context window so long conversations don't
     * blow up the prompt size sent to the LLM.
     */
    private List<ChatMessageRequest> trimHistory(List<ChatMessageRequest> messages, int maxMessages) {
        if (messages.size() <= maxMessages) {
            return messages;
        }
        return messages.subList(0, maxMessages);
    }

    private List<FileMetadata> retrieveSources(String userQuery) {
        List<String> similarPaths = embeddingService.getSimilarFiles(userQuery);
        return similarPaths.stream()
                .map(fileMetadataRepository::findByIdOptional)
                .filter(Optional::isPresent)
                .map(Optional::get)
                .toList();
    }

    private String buildSystemPrompt(List<FileMetadata> sources) {
        String context = sources.stream()
                .map(f -> "File: " + f.getPath() + "\nSummary: " + f.getSummary())
                .collect(Collectors.joining("\n\n"));

        return """
                You are a helpful assistant that answers questions based on the user's indexed local files.
                Use the file context below to ground your answer. Be concise and factual.
                If the context does not contain enough information to answer, say so honestly.
                Do not make up information that is not in the context.

                """ + (context.isBlank() ? "No relevant files were found." : "Relevant files:\n\n" + context);
    }

    private List<dev.langchain4j.data.message.ChatMessage> buildLangchainMessages(
            String systemPrompt, List<ChatMessageRequest> messages) {
        List<dev.langchain4j.data.message.ChatMessage> lcMessages = new ArrayList<>();
        lcMessages.add(SystemMessage.from(systemPrompt));

        for (ChatMessageRequest msg : messages) {
            if ("user".equals(msg.role())) {
                lcMessages.add(UserMessage.from(msg.content()));
            } else if ("assistant".equals(msg.role())) {
                lcMessages.add(AiMessage.from(msg.content()));
            }
        }
        return lcMessages;
    }

    private List<SourceDto> toSourceDtos(List<FileMetadata> sources) {
        return sources.stream()
                .limit(5)
                .map(f -> new SourceDto(extractFileName(f.getPath()), f.getPath(), buildSnippet(f)))
                .toList();
    }

    private String buildSnippet(FileMetadata f) {
        String summary = f.getSummary();
        return summary.length() > 200 ? summary.substring(0, 200) + "..." : summary;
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
