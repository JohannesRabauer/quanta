package dev.rabauer.quanta.backend.storage;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;

import java.util.List;

/**
 * Ranked full-text search over the extracted document text (German + English, same expression as the GIN index
 * {@code extraction_text_fts}), returning a highlighted excerpt for every hit.
 */
@ApplicationScoped
public class FullTextSearchRepository {

    /** One hit: the source file, its modification time, the ts_rank and an excerpt with {@code <mark>} tags. */
    public record Match(String path, Long lastModified, double rank, String headline) {
    }

    private static final String TSVECTOR = "(to_tsvector('german', coalesce(text,'')) "
            + "|| to_tsvector('english', coalesce(text,'')))";
    private static final String TSQUERY = "(plainto_tsquery('german', :q) || plainto_tsquery('english', :q))";
    private static final String HEADLINE_OPTIONS =
            "StartSel=<mark>, StopSel=</mark>, MaxFragments=2, MinWords=12, MaxWords=35, FragmentDelimiter=\" … \"";

    @Inject
    EntityManager entityManager;

    @SuppressWarnings("unchecked")
    public List<Match> search(String query, int limit) {
        if (query == null || query.isBlank() || limit <= 0) {
            return List.of();
        }
        // Excerpts are computed only for the ranked, limited rows (ts_headline is expensive on long texts).
        List<Object[]> rows = entityManager.createNativeQuery(
                        "select t.source_path, t.source_last_modified, t.rank, "
                                + "ts_headline('simple', t.text, plainto_tsquery('simple', :q), '" + HEADLINE_OPTIONS + "') "
                                + "from (select source_path, source_last_modified, text, ts_rank(" + TSVECTOR + ", " + TSQUERY
                                + ") as rank from extraction where " + TSVECTOR + " @@ " + TSQUERY
                                + " order by rank desc, source_path limit :lim) t order by t.rank desc, t.source_path")
                .setParameter("q", query)
                .setParameter("lim", limit)
                .getResultList();
        return rows.stream()
                .map(r -> new Match((String) r[0], r[1] == null ? null : ((Number) r[1]).longValue(),
                        ((Number) r[2]).doubleValue(), cleanHeadline((String) r[3])))
                .toList();
    }

    /** Drops the page markers of the extraction format and collapses whitespace. */
    static String cleanHeadline(String headline) {
        if (headline == null) {
            return null;
        }
        String cleaned = headline.replaceAll("<!--\\s*page\\s+\\d+\\s*-->", " ").replaceAll("\\s+", " ").strip();
        return cleaned.isEmpty() ? null : cleaned;
    }
}
