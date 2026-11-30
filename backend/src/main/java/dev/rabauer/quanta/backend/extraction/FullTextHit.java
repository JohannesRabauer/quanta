package dev.rabauer.quanta.backend.extraction;

/** One full-text search result: the source file and its last modification time. */
public record FullTextHit(String sourcePath, Long lastModified) {
}
