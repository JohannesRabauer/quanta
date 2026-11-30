package dev.rabauer.quanta.backend.extraction;

import dev.rabauer.quanta.backend.jooq.tables.records.ExtractionRecord;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.impl.DSL;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static dev.rabauer.quanta.backend.jooq.Tables.EXTRACTION;

@ApplicationScoped
public class ExtractionRepository {

    @Inject
    DSLContext dsl;

    /** The row of the source path, or null. */
    public Extraction findById(String sourcePath) {
        ExtractionRecord record = dsl.selectFrom(EXTRACTION).where(EXTRACTION.SOURCE_PATH.eq(sourcePath)).fetchOne();
        return record == null ? null : toEntity(record);
    }

    public List<ExtractionRef> listRefs() {
        return dsl.select(EXTRACTION.SOURCE_PATH, EXTRACTION.CONTENT_SHA256, EXTRACTION.STATUS,
                        EXTRACTION.OUTPUT_PATH, EXTRACTION.TEXT_SHA256)
                .from(EXTRACTION)
                .fetch(r -> new ExtractionRef(r.value1(), r.value2(), ExtractionStatus.valueOf(r.value3()),
                        r.value4(), r.value5()));
    }

    /** Rows with one of the given statuses (newest extraction first), without their text. */
    public List<ExtractionListItem> listByStatus(Collection<ExtractionStatus> statuses, int limit) {
        if (statuses.isEmpty()) {
            return List.of();
        }
        return dsl.select(EXTRACTION.SOURCE_PATH, EXTRACTION.RELATIVE_PATH, EXTRACTION.STATUS, EXTRACTION.ERROR,
                        EXTRACTION.METHOD, EXTRACTION.EXTRACTED_AT)
                .from(EXTRACTION)
                .where(EXTRACTION.STATUS.in(statuses.stream().map(Enum::name).toList()))
                .orderBy(EXTRACTION.EXTRACTED_AT.desc().nullsLast(), EXTRACTION.SOURCE_PATH)
                .limit(limit)
                .fetch(r -> new ExtractionListItem(r.value1(), r.value2(), ExtractionStatus.valueOf(r.value3()),
                        r.value4(), r.value5(), r.value6() == null ? null : r.value6().toInstant()));
    }

    public Map<ExtractionStatus, Long> countByStatus() {
        Map<ExtractionStatus, Long> counts = new EnumMap<>(ExtractionStatus.class);
        for (ExtractionStatus status : ExtractionStatus.values()) {
            counts.put(status, 0L);
        }
        dsl.select(EXTRACTION.STATUS, DSL.count()).from(EXTRACTION).groupBy(EXTRACTION.STATUS)
                .forEach(r -> counts.put(ExtractionStatus.valueOf(r.value1()), r.value2().longValue()));
        return counts;
    }

    /** The tsvector expression of the GIN index {@code extraction_text_fts} (V1 migration); keep both identical. */
    static Field<Object> tsvector() {
        return DSL.field("(to_tsvector('german', coalesce({0}, '')) || to_tsvector('english', coalesce({0}, '')))",
                EXTRACTION.TEXT);
    }

    static Field<Object> tsquery(String query) {
        return DSL.field("(plainto_tsquery('german', {0}) || plainto_tsquery('english', {0}))", DSL.val(query));
    }

    /** Ranked full-text search over the extracted text (same expression as the GIN index). */
    public List<FullTextHit> searchFullText(String query, int limit) {
        Field<Object> rank = DSL.field("ts_rank({0}, {1})", tsvector(), tsquery(query));
        return dsl.select(EXTRACTION.SOURCE_PATH, EXTRACTION.SOURCE_LAST_MODIFIED)
                .from(EXTRACTION)
                .where(DSL.condition("{0} @@ {1}", tsvector(), tsquery(query)))
                .orderBy(rank.desc(), EXTRACTION.SOURCE_PATH)
                .limit(limit)
                .fetch(r -> new FullTextHit(r.value1(), r.value2()));
    }

    /** SHA-256 of the extracted text; keeps {@code text_sha256} in step with {@code text} on every save. */
    static String textHash(String text) {
        return text == null ? null : Hashing.sha256(text.getBytes(StandardCharsets.UTF_8));
    }

    /** Insert or update (upsert on the source path) in its own transaction. */
    @Transactional
    public void save(Extraction extraction) {
        extraction.textSha256 = textHash(extraction.text);
        upsert(extraction);
    }

    /** Replaces the row of a moved source atomically: removes the old key, stores the new one. */
    @Transactional
    public void rekey(String oldSourcePath, Extraction replacement) {
        replacement.textSha256 = textHash(replacement.text);
        dsl.deleteFrom(EXTRACTION).where(EXTRACTION.SOURCE_PATH.eq(oldSourcePath)).execute();
        upsert(replacement);
    }

    @Transactional
    public void remove(String sourcePath) {
        dsl.deleteFrom(EXTRACTION).where(EXTRACTION.SOURCE_PATH.eq(sourcePath)).execute();
    }

    private void upsert(Extraction e) {
        ExtractionRecord record = toRecord(e);
        dsl.insertInto(EXTRACTION).set(record)
                .onConflict(EXTRACTION.SOURCE_PATH).doUpdate().set(record)
                .execute();
    }

    private ExtractionRecord toRecord(Extraction e) {
        ExtractionRecord r = dsl.newRecord(EXTRACTION);
        r.setSourcePath(e.sourcePath);
        r.setRelativePath(e.relativePath);
        r.setContentSha256(e.contentSha256);
        r.setOutputPath(e.outputPath);
        r.setMethod(e.method);
        r.setModel(e.model);
        r.setStatus(e.status == null ? null : e.status.name());
        r.setError(e.error);
        r.setPageCount(e.pageCount);
        r.setExtractedAt(e.extractedAt == null ? null : OffsetDateTime.ofInstant(e.extractedAt, ZoneOffset.UTC));
        r.setWrittenSha256(e.writtenSha256);
        r.setText(e.text);
        r.setTextSha256(e.textSha256);
        r.setSourceLastModified(e.sourceLastModified);
        return r;
    }

    private static Extraction toEntity(ExtractionRecord r) {
        Extraction e = new Extraction();
        e.sourcePath = r.getSourcePath();
        e.relativePath = r.getRelativePath();
        e.contentSha256 = r.getContentSha256();
        e.outputPath = r.getOutputPath();
        e.method = r.getMethod();
        e.model = r.getModel();
        e.status = ExtractionStatus.valueOf(r.getStatus());
        e.error = r.getError();
        e.pageCount = r.getPageCount();
        e.extractedAt = r.getExtractedAt() == null ? null : r.getExtractedAt().toInstant();
        e.writtenSha256 = r.getWrittenSha256();
        e.text = r.getText();
        e.textSha256 = r.getTextSha256();
        e.sourceLastModified = r.getSourceLastModified();
        return e;
    }
}
