package dev.rabauer.quanta.backend.resources;

/** A file whose text was used to answer a chat question; {@code page} is null for unpaged documents. */
public record SourceDto(String name, String path, Integer page) {
}
