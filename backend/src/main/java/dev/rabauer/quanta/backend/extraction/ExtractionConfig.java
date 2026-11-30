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
}
