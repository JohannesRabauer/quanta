package dev.rabauer.quanta.backend.extraction;

import dev.langchain4j.model.ollama.OllamaChatModel;
import io.quarkiverse.langchain4j.ModelBuilderCustomizer;
import io.quarkiverse.langchain4j.ModelName;
import jakarta.enterprise.context.ApplicationScoped;

/**
 * langchain4j retries every failed Ollama chat call 2 more times (default {@code maxRetries = 2}); for a page on
 * which the model loops that means three identical ~50 s attempts that fail the same way. The vision model
 * therefore does not retry on this level: {@link VisionOcrService} decides itself what is worth a second try
 * (looping output, with different sampling options). Applies to the named model "vision" only.
 */
@ApplicationScoped
@ModelName("vision")
public class VisionModelCustomizer implements ModelBuilderCustomizer<OllamaChatModel.OllamaChatModelBuilder> {

    @Override
    public void customize(OllamaChatModel.OllamaChatModelBuilder builder) {
        builder.maxRetries(0);
    }
}
