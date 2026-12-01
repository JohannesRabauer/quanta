package dev.rabauer.quanta.backend.extraction;

import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.ollama.OllamaChatRequestParameters;
import dev.langchain4j.model.output.FinishReason;
import org.jboss.logging.Logger;
import io.quarkiverse.langchain4j.ModelName;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.awt.image.BufferedImage;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.exception.InternalServerException;
import dev.langchain4j.exception.ModelNotFoundException;
import dev.langchain4j.exception.UnresolvedModelServerException;

import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.util.Collections;
import java.util.List;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.Optional;

/** OCR via the named langchain4j chat model "vision" (a local Ollama vision model by default). */
@ApplicationScoped
public class VisionOcrService {

    private static final Logger LOG = Logger.getLogger(VisionOcrService.class);

    static final String PROMPT = """
            Transcribe ALL readable text in this image exactly as written.
            - Keep the original language (usually German or English). Never translate.
            - Output Markdown; keep tables as Markdown tables and keep the reading order and structure.
            - Output only the transcription: no commentary, no introduction, no code fences.
            - Mark illegible parts with [?].
            - If the image contains no meaningful text (e.g. a photo), answer with `NO_TEXT:` followed by \
            one German sentence that describes the image.""";

    @Inject
    @ModelName("vision")
    ChatModel chatModel;

    @ConfigProperty(name = "quarkus.langchain4j.vision.chat-model.provider", defaultValue = "ollama")
    String provider;

    @ConfigProperty(name = "quarkus.langchain4j.ollama.vision.chat-model.model-name")
    Optional<String> ollamaModel;

    @ConfigProperty(name = "quarkus.langchain4j.openai.vision.chat-model.model-name")
    Optional<String> openAiModel;

    /** Second-attempt sampling options for looping output (Ollama only; ignored for other providers). */
    @Inject
    ExtractionConfig config;

    /** Name of the model that is in use, written to the front matter. */
    public String modelName() {
        return ("openai".equals(provider) ? openAiModel : ollamaModel).orElse("unknown");
    }

    public VisionResult recognize(BufferedImage image) throws IOException {
        String base64 = ImageSupport.toBase64Png(image);
        UserMessage message = UserMessage.from(TextContent.from(PROMPT), ImageContent.from(base64, "image/png"));
        ChatResponse response;
        try {
            response = chatModel.chat(message);
        } catch (RuntimeException e) {
            if (isLoopingOutput(e) && "ollama".equals(provider)) {
                LOG.warnf("Vision model looped on a page (%s); retrying once with repeat penalty %s and temperature %s",
                        summarize(e), config.visionRetryRepeatPenalty(), config.visionRetryTemperature());
                response = retryWithAntiLoopOptions(message);
            } else {
                throw translate(e);
            }
        }
        return toResult(response.aiMessage().text(), response.finishReason());
    }

    /** One more attempt with a stronger repeat penalty and a little randomness (per-request Ollama options). */
    private ChatResponse retryWithAntiLoopOptions(UserMessage message) {
        ChatRequest request = ChatRequest.builder()
                .messages(message)
                .parameters(OllamaChatRequestParameters.builder()
                        .repeatPenalty(config.visionRetryRepeatPenalty())
                        .temperature(config.visionRetryTemperature())
                        .build())
                .build();
        try {
            return chatModel.chat(request);
        } catch (RuntimeException second) {
            RuntimeException translated = translate(second);
            if (translated instanceof VisionModelErrorException) {
                throw new VisionModelErrorException(
                        "vision model keeps repeating itself on this page (repeat limit reached, also with a higher "
                                + "repeat penalty): " + summarize(second), second);
            }
            throw translated;
        }
    }

    /** Maps a raw model-call failure to the exception that tells the extraction stage what to do. */
    static RuntimeException translate(RuntimeException e) {
        if (isModelUnavailable(e)) {
            return new VisionUnavailableException(e.toString(), e);
        }
        if (isModelError(e)) {
            return new VisionModelErrorException("vision model failed on this page: " + summarize(e), e);
        }
        return e;
    }

    /**
     * Cleans the model answer. A blank answer fails the file; an answer cut off by the output limit is kept
     * but marked with a trailing {@code [truncated]} line.
     */
    static VisionResult toResult(String answer, FinishReason finishReason) {
        VisionResult result = VisionResult.parse(answer);
        if (result.text().isBlank()) {
            throw new VisionEmptyResultException("vision model returned no text");
        }
        if (finishReason == FinishReason.LENGTH) {
            LOG.warn("Vision model output was truncated (finish reason LENGTH); marking the page as [truncated]");
            return new VisionResult(result.text() + "\n[truncated]", result.noText());
        }
        return result;
    }

    /**
     * True if the failure is about the model service (model missing, connection refused/unknown host/connect
     * timeout, HTTP 5xx) rather than about the file being processed. Read/response timeouts are deliberately
     * NOT included: a single huge page that always times out must not postpone every other file forever.
     */
    static boolean isModelUnavailable(Throwable error) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable t = error; t != null && seen.add(t); t = t.getCause()) {
            if (t instanceof ModelNotFoundException
                    || t instanceof UnresolvedModelServerException
                    || t instanceof ConnectException
                    || t instanceof UnknownHostException
                    || t instanceof HttpConnectTimeoutException
                    || t instanceof NoRouteToHostException) {
                return true;
            }
            if ((t instanceof dev.langchain4j.exception.TimeoutException || t instanceof SocketTimeoutException
                    || t instanceof java.util.concurrent.TimeoutException)
                    && t.getMessage() != null && t.getMessage().toLowerCase().contains("connect")) {
                return true; // generic timeout wrapper whose message says it was the connect phase
            }
            if (t instanceof HttpException http && http.statusCode() >= 502) {
                return true; // bad gateway / unavailable / gateway timeout: the service (or its proxy) is down
            }
            String name = t.getClass().getSimpleName();
            if (name.equals("ConnectTimeoutException") || name.equals("ConnectionClosedException")
                    || name.equals("ConnectException")) {
                return true; // netty / vertx variants
            }
        }
        // Plain HTTP 500 / InternalServerException: Ollama reports per-request model errors that way too (see
        // isModelError); only a 500 that does not look like such an error counts as an outage.
        return isServerError(error) && !isModelError(error);
    }

    private static final List<String> SERVICE_STATE_MARKERS = List.of(
            "failed to load", "unable to load", "requires more system memory", "runner process", "out of memory",
            "connection refused", "no such host", "service unavailable");

    private static final List<String> LOOP_MARKERS = List.of("token repeat limit", "repeat limit", "prediction aborted");

    private static boolean isServerError(Throwable error) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable t = error; t != null && seen.add(t); t = t.getCause()) {
            if (t instanceof InternalServerException || (t instanceof HttpException http && http.statusCode() >= 500)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasStatusAbove500(Throwable error) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable t = error; t != null && seen.add(t); t = t.getCause()) {
            if (t instanceof HttpException http && http.statusCode() > 500) {
                return true;
            }
        }
        return false;
    }

    private static String messages(Throwable error) {
        StringBuilder sb = new StringBuilder();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable t = error; t != null && seen.add(t); t = t.getCause()) {
            if (t.getMessage() != null) {
                sb.append(t.getMessage()).append('\n');
            }
        }
        return sb.toString().toLowerCase();
    }

    /** The model produced runaway/repeating output and Ollama aborted the prediction (HTTP 500). */
    static boolean isLoopingOutput(Throwable error) {
        if (!isServerError(error)) {
            return false;
        }
        String text = messages(error);
        return LOOP_MARKERS.stream().anyMatch(text::contains);
    }

    /**
     * An HTTP 500 that carries a model error body ({"error":"..."}, e.g. "prediction aborted, token repeat limit
     * reached"): a problem with this page, not with the service. Messages that point to the model/runner state
     * (failed to load, out of memory, runner crashed) and 502/503/504 are NOT model errors in this sense.
     */
    static boolean isModelError(Throwable error) {
        if (!isServerError(error) || hasStatusAbove500(error)) {
            return false;
        }
        String text = messages(error);
        if (SERVICE_STATE_MARKERS.stream().anyMatch(text::contains)) {
            return false;
        }
        return isLoopingOutput(error) || text.contains("\"error\"");
    }

    private static String summarize(Throwable error) {
        String text = messages(error).strip().replace('\n', ' ');
        return text.length() > 300 ? text.substring(0, 300) + "..." : text;
    }
}
