package dev.rabauer.quanta.backend.extraction;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

import java.util.Optional;

@ConfigMapping(prefix = "quanta.extraction")
public interface ExtractionConfig {

    @WithDefault("true")
    boolean enabled();

    @WithDefault("MIRROR")
    OutputMode outputMode();

    /** Root of the mirror folder; required in MIRROR mode, must not lie inside the watched folder. */
    Optional<String> mirrorPath();

    @WithDefault("1600")
    int maxImageEdge();

    @WithDefault("200")
    int pdfRenderDpi();

    @WithDefault("50")
    int pdfMinTextChars();

    @WithDefault("200")
    long maxFileSizeMb();

    /**
     * Safety guard: if more than this share of tracked sources has vanished (and more than 10 files),
     * a run deletes nothing. Protects the mirror against an unmounted or wrongly mounted folder.
     */
    @WithDefault("0.5")
    double maxDeletionRatio();

    /**
     * After this many consecutive vision-model failures on different files (HTTP 500 model errors such as looping
     * output) the remaining image/PDF files are postponed to the next run; 0 disables the rule. A single failing
     * file never postpones anything.
     */
    @WithDefault("5")
    int visionMaxConsecutiveFailures();

    /**
     * Passwords tried (in order) for password-protected PDFs, comma separated. Set it through the environment
     * (QUANTA_EXTRACTION_PDF_PASSWORDS), never commit it. Encrypted PDFs that failed before are retried as soon as
     * this is set.
     */
    Optional<java.util.List<String>> pdfPasswords();

    /**
     * Number of files extracted at the same time (the slow part, the extraction itself, runs in parallel; database
     * work stays serialized). 1 = strictly sequential. Match it to OLLAMA_NUM_PARALLEL of the model server.
     */
    @WithDefault("1")
    int concurrency();

    /** Ollama repeat_penalty of the one extra attempt for a page on which the vision model loops. */
    @WithDefault("1.3")
    double visionRetryRepeatPenalty();

    /** Temperature of that extra attempt. */
    @WithDefault("0.3")
    double visionRetryTemperature();
}
