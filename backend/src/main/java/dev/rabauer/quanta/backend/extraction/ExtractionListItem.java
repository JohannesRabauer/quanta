package dev.rabauer.quanta.backend.extraction;

import java.time.Instant;

/** One row of {@code GET /extraction/files}: an extraction without its text. */
public record ExtractionListItem(String sourcePath, String relativePath, ExtractionStatus status, String error,
                                 String method, Instant extractedAt) {
}
