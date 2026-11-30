package dev.rabauer.quanta.backend.services;

/** A stored chunk returned by vector search: where it comes from, its text and the similarity score. */
public record ChunkHit(String path, Integer page, Integer chunk, String text, double score) {
}
