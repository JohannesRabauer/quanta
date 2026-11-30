package dev.rabauer.quanta.backend.extraction;

import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.response.ChatResponse;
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
            if (isModelUnavailable(e)) {
                throw new VisionUnavailableException(e.toString(), e);
            }
            throw e;
        }
        return toResult(response.aiMessage().text(), response.finishReason());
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
                    || t instanceof InternalServerException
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
            if (t instanceof HttpException http && http.statusCode() >= 500) {
                return true;
            }
            String name = t.getClass().getSimpleName();
            if (name.equals("ConnectTimeoutException") || name.equals("ConnectionClosedException")
                    || name.equals("ConnectException")) {
                return true; // netty / vertx variants
            }
        }
        return false;
    }
}
