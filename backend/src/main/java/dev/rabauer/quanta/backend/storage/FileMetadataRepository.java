package dev.rabauer.quanta.backend.storage;

import io.quarkus.hibernate.orm.panache.PanacheRepositoryBase;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;

import dev.rabauer.quanta.backend.resources.TagCount;

import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@ApplicationScoped
public class FileMetadataRepository implements PanacheRepositoryBase<FileMetadata, String> {

    public Long findLastModifiedByPath(String path) {
        FileMetadata metadata = findById(path);
        return metadata != null ? metadata.getLastModified() : null;
    }

    public FileMetadata saveMetadata(String path, Long lastModified, String summary, String tags, String relations) {
        FileMetadata newFileMetadata = new FileMetadata(
                path,
                lastModified,
                normalizeText(summary),
                normalizeCommaSeparatedList(tags),
                normalizeCommaSeparatedList(relations)
        );
        persist(newFileMetadata);
        return newFileMetadata;
    }

    public void updateMetadata(String path, Long lastModified, String summary, String tags, String relations) {
        FileMetadata metadata = findById(path);
        if (metadata != null) {
            metadata.setLastModified(lastModified);
            metadata.setSummary(normalizeText(summary));
            metadata.setTags(normalizeCommaSeparatedList(tags));
            metadata.setRelations(normalizeCommaSeparatedList(relations));
        }
    }

    /** Returns the metadata row of the path, creating an empty one (with a fresh vector UUID) if needed. */
    @Transactional
    public FileMetadata ensure(String path) {
        FileMetadata metadata = findById(path);
        if (metadata == null) {
            metadata = new FileMetadata(path, null, null, null, null);
            persist(metadata);
        }
        return metadata;
    }

    /** Stores the result of indexing a file, including the hash of the indexed content. */
    @Transactional
    public void markIndexed(String path, String contentSha256, String textSha256, Long lastModified, String summary, String tags,
                            String relations) {
        FileMetadata metadata = ensure(path);
        metadata.setContentSha256(contentSha256);
        metadata.setIndexedTextSha256(textSha256);
        metadata.setLastModified(lastModified);
        metadata.setSummary(normalizeText(summary));
        metadata.setTags(normalizeCommaSeparatedList(tags));
        metadata.setRelations(normalizeCommaSeparatedList(relations));
    }

    /**
     * Moves a metadata row to a new path (renamed source), keeping summary, tags, relations and the vector
     * UUID. Returns the moved row, or null if the old path is unknown.
     */
    @Transactional
    public FileMetadata move(String oldPath, String newPath, String contentSha256, String textSha256,
                             Long lastModified) {
        FileMetadata old = findById(oldPath);
        if (old == null) {
            return null;
        }
        FileMetadata moved = new FileMetadata(newPath, lastModified, old.getSummary(), old.getTags(),
                old.getRelations());
        moved.setVectorUUID(old.getVectorUUID());
        moved.setContentSha256(contentSha256);
        moved.setIndexedTextSha256(textSha256);
        delete(old);
        flush();
        persist(moved);
        return moved;
    }

    @Transactional
    public void deleteByPath(String path) {
        deleteById(path);
    }

    public boolean updateTags(String path, String tags) {
        FileMetadata metadata = findById(path);
        if (metadata == null) {
            return false;
        }

        metadata.setTags(normalizeCommaSeparatedList(tags));
        return true;
    }

    /**
     * All tags with the number of files carrying them, most used first. Tags are grouped case-insensitively;
     * the first spelling seen is reported.
     */
    public List<TagCount> tagCounts() {
        Map<String, String> spelling = new HashMap<>();
        Map<String, Long> counts = new HashMap<>();
        List<String> rows = getEntityManager()
                .createQuery("select m.tags from FileMetadata m where m.tags is not null", String.class)
                .getResultList();
        for (String row : rows) {
            for (String tag : new LinkedHashSet<>(parseCommaSeparatedList(row))) {
                String key = tag.toLowerCase(Locale.ROOT);
                spelling.putIfAbsent(key, tag);
                counts.merge(key, 1L, Long::sum);
            }
        }
        return counts.entrySet().stream()
                .map(e -> new TagCount(spelling.get(e.getKey()), e.getValue()))
                .sorted(Comparator.comparingLong(TagCount::count).reversed()
                        .thenComparing(t -> t.tag().toLowerCase(Locale.ROOT)))
                .toList();
    }

    /**
     * Full-text keyword search over summary, tags and path, ranked by Postgres' {@code ts_rank}.
     * Used as the keyword side of hybrid search, complementing vector similarity matches.
     *
     * @return matching file paths ordered by descending keyword relevance
     */
    @SuppressWarnings("unchecked")
    public List<String> searchByKeyword(String query, int limit) {
        String normalizedQuery = normalizeText(query);
        if (normalizedQuery == null || limit <= 0) {
            return List.of();
        }

        List<String> rows = getEntityManager()
                .createNativeQuery(
                        "SELECT path FROM file_metadata " +
                                "WHERE to_tsvector('english', coalesce(summary, '') || ' ' || coalesce(tags, '') || ' ' || path) " +
                                "@@ plainto_tsquery('english', ?1) " +
                                "ORDER BY ts_rank(to_tsvector('english', coalesce(summary, '') || ' ' || coalesce(tags, '') || ' ' || path), plainto_tsquery('english', ?1)) DESC " +
                                "LIMIT ?2")
                .setParameter(1, normalizedQuery)
                .setParameter(2, limit)
                .getResultList();
        return rows;
    }

    public List<FileMetadata> findByTag(String tag) {
        String normalizedTag = normalizeText(tag);
        if (normalizedTag == null) {
            return List.of();
        }

        String candidateMatch = "%" + normalizedTag.toLowerCase(Locale.ROOT) + "%";
        return list("lower(tags) like ?1", candidateMatch).stream()
                .filter(metadata -> parseCommaSeparatedList(metadata.getTags()).stream()
                        .anyMatch(existingTag -> existingTag.equalsIgnoreCase(normalizedTag)))
                .toList();
    }

    private String normalizeText(String value) {
        if (value == null) {
            return null;
        }

        String normalized = value.trim();
        return normalized.isEmpty() ? null : normalized;
    }

    private String normalizeCommaSeparatedList(String value) {
        List<String> items = parseCommaSeparatedList(value);
        if (items.isEmpty()) {
            return null;
        }

        return String.join(", ", new LinkedHashSet<>(items));
    }

    private List<String> parseCommaSeparatedList(String value) {
        String normalized = normalizeText(value);
        if (normalized == null) {
            return List.of();
        }

        return List.of(normalized.split(",")).stream()
                .map(String::trim)
                .filter(item -> !item.isEmpty())
                .toList();
    }
}
