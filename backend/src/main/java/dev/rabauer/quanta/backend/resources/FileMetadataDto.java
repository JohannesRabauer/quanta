package dev.rabauer.quanta.backend.resources;

/**
 * A file as shown in search results.
 *
 * @param snippet an excerpt that explains the match: the highlighted text passage (with {@code <mark>} tags)
 *                for full-text hits, the best-matching chunk for vector hits; null if there is none
 * @param page    page of the best-matching chunk, null for unpaged documents or when no chunk matched
 * @param score   similarity (0..1) of the best-matching chunk, null if the file was not found by vector search
 */
public record FileMetadataDto(
        String name,
        String path,
        Long lastModified,
        String summary,
        String tags,
        String relations,
        String snippet,
        Integer page,
        Double score
) {

    public FileMetadataDto(String name, String path, Long lastModified, String summary, String tags,
                           String relations) {
        this(name, path, lastModified, summary, tags, relations, null, null, null);
    }

    public FileMetadataDto withMatch(String snippet, Integer page, Double score) {
        return new FileMetadataDto(name, path, lastModified, summary, tags, relations, snippet, page, score);
    }
}
