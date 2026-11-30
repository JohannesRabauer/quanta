package dev.rabauer.quanta.backend.resources;

/** One entry of {@code GET /tags}: a tag and the number of files carrying it. */
public record TagCount(String tag, long count) {
}
