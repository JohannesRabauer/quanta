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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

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
        List<SourceDto> sources = sources(context.used());
        CitedAnswer cited = cite(answer, sources);
        if (cited.sources() == sources) { // nothing cited: attribute by content instead of listing every file
            cited = new CitedAnswer(cited.answer(), attribute(cited.answer(), context.used(), sources));
        }
        return new ChatResponse(cited.answer(), cited.sources());
    }

    private static final Pattern NUMBER = Pattern.compile("\\d+(?:[.,]\\d+)*");
    private static final Pattern WORD = Pattern.compile("\\p{L}[\\p{L}\\p{N}]{3,}");

    /**
     * Fallback for answers without citations: keeps the files whose excerpts contain the answer's figures and words.
     * A number found in a file's excerpts counts 3, a word of 4+ letters 1; words that occur in every file's
     * excerpts are ignored. Files scoring at least 2 and at least half of the best file are kept, in source order.
     * Returns no sources if nothing in the answer can be traced to an excerpt (e.g. "not in the documents").
     */
    static List<SourceDto> attribute(String answer, List<ChunkHit> used, List<SourceDto> sources) {
        if (answer == null || answer.isBlank() || sources.isEmpty()) {
            return List.of();
        }
        Map<String, String> textByPath = new LinkedHashMap<>();
        for (ChunkHit hit : used) {
            textByPath.merge(hit.path(), hit.text().toLowerCase(java.util.Locale.ROOT), (a, b) -> a + "\n" + b);
        }
        java.util.Set<String> numbers = tokens(NUMBER, answer);
        java.util.Set<String> words = tokens(WORD, answer.toLowerCase(java.util.Locale.ROOT));
        if (textByPath.size() > 1) {
            words.removeIf(w -> textByPath.values().stream().allMatch(t -> t.contains(w)));
        }
        Map<String, Integer> scores = new LinkedHashMap<>();
        for (SourceDto source : sources) {
            String text = textByPath.getOrDefault(source.path(), "");
            int score = 0;
            for (String n : numbers) {
                if (containsNumber(text, n)) {
                    score += 3;
                }
            }
            for (String w : words) {
                if (text.contains(w)) {
                    score++;
                }
            }
            scores.put(source.path(), score);
        }
        int best = scores.values().stream().max(Integer::compare).orElse(0);
        return sources.stream()
                .filter(s -> scores.get(s.path()) >= 2 && scores.get(s.path()) * 2 >= best)
                .toList();
    }

    private static java.util.Set<String> tokens(Pattern pattern, String text) {
        java.util.Set<String> result = new java.util.LinkedHashSet<>();
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            result.add(m.group());
        }
        return result;
    }

    /** True if the number occurs in the text and is not just part of a longer number (15 is not in 2015). */
    private static boolean containsNumber(String text, String number) {
        Matcher m = Pattern.compile("(?<![\\d.,])" + Pattern.quote(number) + "(?![\\d]|[.,]\\d)").matcher(text);
        return m.find();
    }

    /** The answer with renumbered citations, and the sources those citations point to. */
    record CitedAnswer(String answer, List<SourceDto> sources) {
    }

    /**
     * Keeps only the sources the answer cites and renumbers the citations 1..n in the order they first appear,
     * so the numbers in the text match the listed sources. Citations are bracketed numbers such as {@code [2]} or
     * {@code [1, 3]}; brackets with a number outside the source list are left untouched (e.g. {@code [2024]}).
     * If the answer cites nothing, all sources whose excerpts were provided are returned.
     */
    static CitedAnswer cite(String answer, List<SourceDto> sources) {
        if (answer == null || sources.isEmpty()) {
            return new CitedAnswer(answer == null ? "" : answer, sources);
        }
        Map<Integer, Integer> renumber = new LinkedHashMap<>();
        Matcher m = CITATION.matcher(answer);
        while (m.find()) {
            List<Integer> numbers = citationNumbers(m.group(1), sources.size());
            if (numbers != null) {
                numbers.forEach(n -> renumber.putIfAbsent(n, renumber.size() + 1));
            }
        }
        if (renumber.isEmpty()) {
            return new CitedAnswer(answer, sources);
        }
        String rewritten = CITATION.matcher(answer).replaceAll(match -> {
            List<Integer> numbers = citationNumbers(match.group(1), sources.size());
            if (numbers == null) {
                return Matcher.quoteReplacement(match.group());
            }
            String joined = numbers.stream().map(renumber::get).distinct().sorted()
                    .map(String::valueOf).collect(Collectors.joining(", "));
            return Matcher.quoteReplacement("[" + joined + "]");
        });
        List<SourceDto> cited = renumber.keySet().stream().map(n -> sources.get(n - 1)).toList();
        return new CitedAnswer(rewritten, cited);
    }

    private static final Pattern CITATION = Pattern.compile("\\[(\\d{1,3}(?:\\s*[,;]\\s*\\d{1,3})*)]");

    /** The numbers of one citation, or null if any of them is not a valid source number. */
    private static List<Integer> citationNumbers(String group, int sourceCount) {
        List<Integer> numbers = new ArrayList<>();
        for (String part : group.split("[,;]")) {
            int n = Integer.parseInt(part.strip());
            if (n < 1 || n > sourceCount) {
                return null;
            }
            numbers.add(n);
        }
        return numbers;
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
     * Excerpts (file, page, text) in rank order within the character budget, numbered per file: all excerpts of one
     * file share its number, which is the file's position in {@link #sources}. A chunk that does not fit is cut if
     * enough budget remains for it to be useful, otherwise skipped.
     */
    static Context buildContext(List<ChunkHit> hits, int budgetChars) {
        StringBuilder text = new StringBuilder();
        List<ChunkHit> used = new ArrayList<>();
        Map<String, Integer> fileNumbers = new LinkedHashMap<>();
        int remaining = budgetChars;
        for (ChunkHit hit : hits) {
            if (hit.text() == null || hit.text().isBlank()) {
                continue;
            }
            int number = fileNumbers.getOrDefault(hit.path(), fileNumbers.size() + 1);
            String header = "[" + number + "] " + FileNames.of(hit.path())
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
            fileNumbers.putIfAbsent(hit.path(), number);
            remaining -= entry.length();
        }
        return new Context(text.toString().strip(), used);
    }

    static String systemPrompt(Context context) {
        String intro = """
                You answer questions about the user's own documents. Use only the excerpts below.
                Answer in the language of the question. Be concise and factual, and quote exact figures as they \
                appear in the excerpts.
                Each excerpt starts with its source number in square brackets; all excerpts of one file share a \
                number. End every sentence that uses an excerpt with that number in square brackets, e.g. [1] or \
                [1, 2]. Do not cite sources you did not use.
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
