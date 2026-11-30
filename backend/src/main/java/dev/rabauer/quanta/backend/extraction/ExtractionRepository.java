package dev.rabauer.quanta.backend.extraction;

import dev.rabauer.quanta.backend.jooq.tables.records.ExtractionRecord;
import dev.rabauer.quanta.backend.storage.PgTextSearch;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Records;
import org.jooq.impl.DSL;

import java.nio.charset.StandardCharsets;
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

    /** Reference projection of every row (no text, but its hash); explicit columns keep the large text out. */
    public List<ExtractionRef> listRefs() {
        return dsl.select(EXTRACTION.SOURCE_PATH, EXTRACTION.CONTENT_SHA256, EXTRACTION.STATUS,
                        EXTRACTION.OUTPUT_PATH, EXTRACTION.TEXT_SHA256)
                .from(EXTRACTION)
                .fetch(Records.mapping(ExtractionRef::new));
    }

    /** Rows with one of the given statuses (newest extraction first), without their text. */
    public List<ExtractionListItem> listByStatus(Collection<ExtractionStatus> statuses, int limit) {
        if (statuses.isEmpty()) {
            return List.of();
        }
        return dsl.select(EXTRACTION.SOURCE_PATH, EXTRACTION.RELATIVE_PATH, EXTRACTION.STATUS, EXTRACTION.ERROR,
                        EXTRACTION.METHOD, EXTRACTION.EXTRACTED_AT)
                .from(EXTRACTION)
                .where(EXTRACTION.STATUS.in(statuses))
                .orderBy(EXTRACTION.EXTRACTED_AT.desc().nullsLast(), EXTRACTION.SOURCE_PATH)
                .limit(limit)
                .fetch(Records.mapping(ExtractionListItem::new));
    }

    public Map<ExtractionStatus, Long> countByStatus() {
        Map<ExtractionStatus, Long> counts = new EnumMap<>(ExtractionStatus.class);
        for (ExtractionStatus status : ExtractionStatus.values()) {
            counts.put(status, 0L);
        }
        dsl.select(EXTRACTION.STATUS, DSL.count()).from(EXTRACTION).groupBy(EXTRACTION.STATUS)
                .forEach(r -> counts.put(r.value1(), r.value2().longValue()));
        return counts;
    }

    /** Ranked full-text search over the extracted text (same expression as the GIN index). */
    public List<FullTextHit> searchFullText(String query, int limit) {
        Field<Object> vector = PgTextSearch.vector(PgTextSearch.orEmpty(EXTRACTION.TEXT));
        Field<Object> tsquery = PgTextSearch.query(query);
        return dsl.select(EXTRACTION.SOURCE_PATH, EXTRACTION.SOURCE_LAST_MODIFIED)
                .from(EXTRACTION)
                .where(PgTextSearch.matches(vector, tsquery))
                .orderBy(PgTextSearch.rank(vector, tsquery).desc(), EXTRACTION.SOURCE_PATH)
                .limit(limit)
                .fetch(Records.mapping(FullTextHit::new));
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
        r.setStatus(e.status);
        r.setError(e.error);
        r.setPageCount(e.pageCount);
        r.setExtractedAt(e.extractedAt);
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
        e.status = r.getStatus();
        e.error = r.getError();
        e.pageCount = r.getPageCount();
        e.extractedAt = r.getExtractedAt();
        e.writtenSha256 = r.getWrittenSha256();
        e.text = r.getText();
        e.textSha256 = r.getTextSha256();
        e.sourceLastModified = r.getSourceLastModified();
        return e;
    }
}
