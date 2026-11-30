package dev.rabauer.quanta.backend.extraction;

public enum OutputMode {
    /** Outputs live in a separate folder tree mirroring the watched folder. */
    MIRROR,
    /** Outputs live next to the originals. */
    SIDECAR
}
