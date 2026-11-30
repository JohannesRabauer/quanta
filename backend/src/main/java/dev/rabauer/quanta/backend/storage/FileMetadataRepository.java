package dev.rabauer.quanta.backend.storage;

import dev.rabauer.quanta.backend.jooq.tables.records.FileMetadataRecord;
import dev.rabauer.quanta.backend.resources.TagCount;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.impl.DSL;

import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import static dev.rabauer.quanta.backend.jooq.Tables.FILE_METADATA;

@ApplicationScoped
public class FileMetadataRepository {

    @Inject
    DSLContext dsl;

    /** The row of the path, or null. */
    public FileMetadata findById(String path) {
        FileMetadataRecord record = dsl.selectFrom(FILE_METADATA).where(FILE_METADATA.PATH.eq(path)).fetchOne();
        return record == null ? null : toEntity(record);
    }

    public Optional<FileMetadata> findByIdOptional(String path) {
        return Optional.ofNullable(findById(path));
    }

    public List<FileMetadata> listAll() {
        return dsl.selectFrom(FILE_METADATA).fetch(FileMetadataRepository::toEntity);
    }

    /** Inserts the row, or replaces all its columns if the path exists. */
    @Transactional
    public void persist(FileMetadata metadata) {
        upsert(metadata);
    }

    @Transactional
    public void deleteAll() {
        dsl.deleteFrom(FILE_METADATA).execute();
    }

    /** Returns the metadata row of the path, creating an empty one if needed. */
    @Transactional
    public FileMetadata ensure(String path) {
        dsl.insertInto(FILE_METADATA).set(FILE_METADATA.PATH, path).onConflictDoNothing().execute();
        return findById(path);
    }

    /** Stores the result of indexing a file, including the hash of the indexed content. */
    @Transactional
    public void markIndexed(String path, String contentSha256, String textSha256, Long lastModified, String summary,
                            String tags, String relations, int indexVersion) {
        FileMetadata metadata = new FileMetadata(path, lastModified, normalizeText(summary),
                TagLists.normalize(tags), TagLists.normalize(relations));
        metadata.setContentSha256(contentSha256);
        metadata.setIndexedTextSha256(textSha256);
        metadata.setIndexVersion(indexVersion);
        upsert(metadata);
    }

    /**
     * Moves a metadata row to a new path (renamed source), keeping summary, tags and relations, in one transaction.
     * Returns the moved row, or null if the old path is unknown.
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
        moved.setIndexVersion(old.getIndexVersion());
        moved.setContentSha256(contentSha256);
        moved.setIndexedTextSha256(textSha256);
        dsl.deleteFrom(FILE_METADATA).where(FILE_METADATA.PATH.eq(oldPath)).execute();
        upsert(moved);
        return moved;
    }

    @Transactional
    public void deleteByPath(String path) {
        dsl.deleteFrom(FILE_METADATA).where(FILE_METADATA.PATH.eq(path)).execute();
    }

    @Transactional
    public boolean updateTags(String path, String tags) {
        return dsl.update(FILE_METADATA).set(FILE_METADATA.TAGS, TagLists.normalize(tags))
                .where(FILE_METADATA.PATH.eq(path)).execute() > 0;
    }

    /**
     * All tags with the number of files carrying them, most used first. Tags are grouped case-insensitively;
     * the first spelling seen is reported.
     */
    public List<TagCount> tagCounts() {
        Map<String, String> spelling = new HashMap<>();
        Map<String, Long> counts = new HashMap<>();
        List<String> rows = dsl.select(FILE_METADATA.TAGS).from(FILE_METADATA)
                .where(FILE_METADATA.TAGS.isNotNull()).fetch(FILE_METADATA.TAGS);
        for (String row : rows) {
            for (String tag : new LinkedHashSet<>(TagLists.parse(row))) {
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

    /** Document searched by the keyword side of hybrid search: summary, tags and path. */
    private static Field<Object> keywordVector() {
        String doc = "(coalesce({0}, '') || ' ' || coalesce({1}, '') || ' ' || {2})";
        return DSL.field("(to_tsvector('german', " + doc + ") || to_tsvector('english', " + doc + "))",
                FILE_METADATA.SUMMARY, FILE_METADATA.TAGS, FILE_METADATA.PATH);
    }

    private static Field<Object> keywordQuery(String query) {
        return DSL.field("(plainto_tsquery('german', {0}) || plainto_tsquery('english', {0}))", DSL.val(query));
    }

    /**
     * Full-text keyword search over summary, tags and path (German and English configurations), ranked by
     * Postgres' {@code ts_rank}. Used as the keyword side of hybrid search, complementing vector matches.
     *
     * @return matching file paths ordered by descending keyword relevance
     */
    public List<String> searchByKeyword(String query, int limit) {
        String normalizedQuery = normalizeText(query);
        if (normalizedQuery == null || limit <= 0) {
            return List.of();
        }
        Field<Object> rank = DSL.field("ts_rank({0}, {1})", keywordVector(), keywordQuery(normalizedQuery));
        return dsl.select(FILE_METADATA.PATH).from(FILE_METADATA)
                .where(DSL.condition("{0} @@ {1}", keywordVector(), keywordQuery(normalizedQuery)))
                .orderBy(rank.desc())
                .limit(limit)
                .fetch(FILE_METADATA.PATH);
    }

    public List<FileMetadata> findByTag(String tag) {
        String normalizedTag = normalizeText(tag);
        if (normalizedTag == null) {
            return List.of();
        }

        String candidateMatch = "%" + normalizedTag.toLowerCase(Locale.ROOT) + "%";
        return dsl.selectFrom(FILE_METADATA).where(FILE_METADATA.TAGS.lower().like(candidateMatch))
                .fetch(FileMetadataRepository::toEntity).stream()
                .filter(metadata -> TagLists.parse(metadata.getTags()).stream()
                        .anyMatch(existingTag -> existingTag.equalsIgnoreCase(normalizedTag)))
                .toList();
    }

    private void upsert(FileMetadata m) {
        FileMetadataRecord record = dsl.newRecord(FILE_METADATA);
        record.setPath(m.getPath());
        record.setLastModified(m.getLastModified());
        record.setContentSha256(m.getContentSha256());
        record.setIndexedTextSha256(m.getIndexedTextSha256());
        record.setIndexVersion(m.getIndexVersion());
        record.setSummary(m.getSummary());
        record.setTags(m.getTags());
        record.setRelations(m.getRelations());
        dsl.insertInto(FILE_METADATA).set(record)
                .onConflict(FILE_METADATA.PATH).doUpdate().set(record)
                .execute();
    }

    private static FileMetadata toEntity(FileMetadataRecord r) {
        FileMetadata m = new FileMetadata(r.getPath(), r.getLastModified(), r.getSummary(), r.getTags(),
                r.getRelations());
        m.setContentSha256(r.getContentSha256());
        m.setIndexedTextSha256(r.getIndexedTextSha256());
        m.setIndexVersion(r.getIndexVersion());
        return m;
    }

    private static String normalizeText(String value) {
        if (value == null) {
            return null;
        }

        String normalized = value.trim();
        return normalized.isEmpty() ? null : normalized;
    }
}
