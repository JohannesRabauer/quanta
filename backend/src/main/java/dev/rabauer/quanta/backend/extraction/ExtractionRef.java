package dev.rabauer.quanta.backend.extraction;

/** Lightweight projection of an {@link Extraction} row (without the potentially large text, but with its hash). */
public record ExtractionRef(String sourcePath, String contentSha256, ExtractionStatus status, String outputPath,
                            String textSha256) {
}
