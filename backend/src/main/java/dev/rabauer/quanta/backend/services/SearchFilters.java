package dev.rabauer.quanta.backend.services;

/**
 * Optional constraints applied to search results after retrieval and ranking.
 * All fields are optional; a {@code null} value means "no constraint" for that dimension.
 *
 * @param extension      file extension without the leading dot, matched case-insensitively
 * @param modifiedAfter  inclusive lower bound (epoch millis) on {@code lastModified}
 * @param modifiedBefore inclusive upper bound (epoch millis) on {@code lastModified}
 * @param tag            a tag that must be present on the file, matched case-insensitively
 */
public record SearchFilters(String extension, Long modifiedAfter, Long modifiedBefore, String tag) {

    public static SearchFilters none() {
        return new SearchFilters(null, null, null, null);
    }

    public boolean isEmpty() {
        return extension == null && modifiedAfter == null && modifiedBefore == null && tag == null;
    }
}
