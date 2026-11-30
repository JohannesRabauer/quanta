package dev.rabauer.quanta.backend.extraction;

import dev.rabauer.quanta.backend.services.TextExtractorService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** Dispatches a source file to the right extraction technique. */
@ApplicationScoped
public class DocumentExtractor {

    @Inject
    VisionOcrService vision;

    @Inject
    PdfExtractor pdfExtractor;

    @Inject
    TextExtractorService textExtractor;

    @Inject
    ExtractionConfig config;

    public ExtractedDocument extract(Path file, ExtractionRules.Kind kind) throws IOException {
        return switch (kind) {
            case IMAGE -> extractImage(file);
            case PDF -> pdfExtractor.extract(file);
            case TIKA -> new ExtractedDocument(List.of(textExtractor.extractFromFile(file)), ExtractionMethod.TIKA, null);
            case UNSUPPORTED -> throw new IllegalArgumentException("Unsupported file type: " + file.getFileName());
        };
    }

    private ExtractedDocument extractImage(Path file) throws IOException {
        List<VisionResult> results = ImageSupport.mapPages(file, image -> {
            try {
                return vision.recognize(ImageSupport.downscale(image, config.maxImageEdge()));
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        boolean allDescriptions = results.stream().allMatch(VisionResult::noText);
        ExtractionMethod method = allDescriptions ? ExtractionMethod.IMAGE_DESCRIPTION : ExtractionMethod.VISION;
        return new ExtractedDocument(results.stream().map(VisionResult::text).toList(), method, vision.modelName());
    }
}
