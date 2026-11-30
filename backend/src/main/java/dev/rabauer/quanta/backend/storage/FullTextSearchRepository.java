package dev.rabauer.quanta.backend.storage;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Table;
import org.jooq.impl.DSL;

import java.util.List;

import static dev.rabauer.quanta.backend.jooq.Tables.EXTRACTION;

/**
 * Ranked full-text search over the extracted document text (German + English, same expression as the GIN index
 * {@code extraction_text_fts}), returning a highlighted excerpt for every hit.
 */
@ApplicationScoped
public class FullTextSearchRepository {

    /** One hit: the source file, its modification time, the ts_rank and an excerpt with {@code <mark>} tags. */
    public record Match(String path, Long lastModified, double rank, String headline) {
    }

    private static final String HEADLINE_OPTIONS =
            "StartSel=<mark>, StopSel=</mark>, MaxFragments=2, MinWords=12, MaxWords=35, FragmentDelimiter=\" … \"";

    @Inject
    DSLContext dsl;

    public List<Match> search(String query, int limit) {
        if (query == null || query.isBlank() || limit <= 0) {
            return List.of();
        }
        Field<Object> tsvector = DSL.field(
                "(to_tsvector('german', coalesce({0}, '')) || to_tsvector('english', coalesce({0}, '')))",
                EXTRACTION.TEXT);
        Field<Object> tsquery = DSL.field(
                "(plainto_tsquery('german', {0}) || plainto_tsquery('english', {0}))", DSL.val(query));
        Field<Double> rank = DSL.field("ts_rank({0}, {1})", Double.class, tsvector, tsquery);

        // Excerpts are computed only for the ranked, limited rows (ts_headline is expensive on long texts).
        Table<?> ranked = dsl.select(EXTRACTION.SOURCE_PATH, EXTRACTION.SOURCE_LAST_MODIFIED, EXTRACTION.TEXT,
                        rank.as("rank"))
                .from(EXTRACTION)
                .where(DSL.condition("{0} @@ {1}", tsvector, tsquery))
                .orderBy(rank.desc(), EXTRACTION.SOURCE_PATH)
                .limit(limit)
                .asTable("t");
        Field<String> path = ranked.field(EXTRACTION.SOURCE_PATH);
        Field<Double> rankCol = ranked.field("rank", Double.class);
        Field<String> headline = DSL.field(
                "ts_headline('simple', {0}, plainto_tsquery('simple', {1}), {2})", String.class,
                ranked.field(EXTRACTION.TEXT), DSL.val(query), DSL.val(HEADLINE_OPTIONS));

        return dsl.select(path, ranked.field(EXTRACTION.SOURCE_LAST_MODIFIED), rankCol, headline)
                .from(ranked)
                .orderBy(rankCol.desc(), path)
                .fetch(r -> new Match(r.value1(), r.value2(), r.value3() == null ? 0 : r.value3(),
                        cleanHeadline(r.value4())));
    }

    /** Plain text of the excerpt (no page markers or Markdown), keeping the {@code <mark>} highlights. */
    static String cleanHeadline(String headline) {
        if (headline == null) {
            return null;
        }
        String cleaned = MarkdownText.toPlainText(headline);
        return cleaned.isEmpty() ? null : cleaned;
    }
}
