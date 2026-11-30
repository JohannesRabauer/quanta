package dev.rabauer.quanta.backend.extraction;

import java.time.Instant;
import java.util.Map;

/** Progress snapshot returned by {@code GET /extraction/status}. */
public record ExtractionStatusView(boolean enabled, boolean running, String currentFile, int done, int total,
                                   Instant startedAt, Map<ExtractionStatus, Long> counts) {
}
