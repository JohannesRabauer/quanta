package dev.rabauer.quanta.backend.extraction;

/**
 * CDI event fired after every completed extraction run (also when triggered via REST).
 * The indexing stage can observe it: {@code void onExtracted(@Observes ExtractionRunFinished e)}.
 */
public record ExtractionRunFinished(RunSummary summary) {
}
