package dev.rabauer.quanta.backend.extraction;

import java.time.Instant;

/** Response of {@code GET /extraction/file}: one extraction row including the extracted text. */
public record ExtractionDetail(String sourcePath, String relativePath, ExtractionStatus status, String method,
                               String model, Integer pageCount, Instant extractedAt, String outputPath, String error,
                               String text) {

    static ExtractionDetail of(Extraction e) {
        return new ExtractionDetail(e.sourcePath, e.relativePath, e.status, e.method, e.model, e.pageCount,
                e.extractedAt, e.outputPath, e.error, e.text);
    }
}
