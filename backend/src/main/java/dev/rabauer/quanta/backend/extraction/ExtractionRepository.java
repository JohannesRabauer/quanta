package dev.rabauer.quanta.backend.extraction;

import io.quarkus.hibernate.orm.panache.PanacheRepositoryBase;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

@ApplicationScoped
public class ExtractionRepository implements PanacheRepositoryBase<Extraction, String> {

    public List<ExtractionRef> listRefs() {
        return getEntityManager().createQuery(
                "select new dev.rabauer.quanta.backend.extraction.ExtractionRef("
                        + "e.sourcePath, e.contentSha256, e.status, e.outputPath, e.textSha256) from Extraction e",
                ExtractionRef.class).getResultList();
    }

    /** Rows with one of the given statuses (newest extraction first), without their text. */
    public List<ExtractionListItem> listByStatus(java.util.Collection<ExtractionStatus> statuses, int limit) {
        return getEntityManager().createQuery(
                        "select new dev.rabauer.quanta.backend.extraction.ExtractionListItem("
                                + "e.sourcePath, e.relativePath, e.status, e.error, e.method, e.extractedAt) "
                                + "from Extraction e where e.status in :statuses "
                                + "order by e.extractedAt desc nulls last, e.sourcePath",
                        ExtractionListItem.class)
                .setParameter("statuses", statuses)
                .setMaxResults(limit)
                .getResultList();
    }

    public Map<ExtractionStatus, Long> countByStatus() {
        Map<ExtractionStatus, Long> counts = new EnumMap<>(ExtractionStatus.class);
        for (ExtractionStatus status : ExtractionStatus.values()) {
            counts.put(status, 0L);
        }
        List<Object[]> rows = getEntityManager()
                .createQuery("select e.status, count(e) from Extraction e group by e.status", Object[].class)
                .getResultList();
        for (Object[] row : rows) {
            counts.put((ExtractionStatus) row[0], (Long) row[1]);
        }
        return counts;
    }

    private static final String TSVECTOR = "(to_tsvector('german', coalesce(text,'')) "
            + "|| to_tsvector('english', coalesce(text,'')))";
    private static final String TSQUERY = "(plainto_tsquery('german', :q) || plainto_tsquery('english', :q))";

    /** Ranked full-text search over the extracted text (same expression as the GIN index). */
    @SuppressWarnings("unchecked")
    public List<FullTextHit> searchFullText(String query, int limit) {
        List<Object[]> rows = getEntityManager().createNativeQuery(
                        "select source_path, source_last_modified from extraction where " + TSVECTOR + " @@ " + TSQUERY
                                + " order by ts_rank(" + TSVECTOR + ", " + TSQUERY + ") desc, source_path limit :lim")
                .setParameter("q", query)
                .setParameter("lim", limit)
                .getResultList();
        return rows.stream()
                .map(r -> new FullTextHit((String) r[0], r[1] == null ? null : ((Number) r[1]).longValue()))
                .toList();
    }

    /** SHA-256 of the extracted text; keeps {@code text_sha256} in step with {@code text} on every save. */
    static String textHash(String text) {
        return text == null ? null : Hashing.sha256(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /** Insert or update in its own transaction (the entity may be detached). */
    @Transactional
    public void save(Extraction extraction) {
        extraction.textSha256 = textHash(extraction.text);
        getEntityManager().merge(extraction);
    }

    /** Replaces the row of a moved source: removes the old key, stores the new one. */
    @Transactional
    public void rekey(String oldSourcePath, Extraction replacement) {
        replacement.textSha256 = textHash(replacement.text);
        deleteById(oldSourcePath);
        getEntityManager().flush();
        getEntityManager().merge(replacement);
    }

    @Transactional
    public void remove(String sourcePath) {
        deleteById(sourcePath);
    }
}
