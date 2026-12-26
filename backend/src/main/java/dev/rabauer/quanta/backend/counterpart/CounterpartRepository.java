package dev.rabauer.quanta.backend.counterpart;

import dev.rabauer.quanta.backend.counterpart.CounterpartViews.CaseView;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.DocumentView;
import dev.rabauer.quanta.backend.counterpart.CounterpartViews.ObligationView;
import dev.rabauer.quanta.backend.extraction.ExtractionStatus;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Records;
import org.jooq.impl.DSL;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static dev.rabauer.quanta.backend.jooq.Tables.COUNTERPART_CASE;
import static dev.rabauer.quanta.backend.jooq.Tables.COUNTERPART_DOCUMENT;
import static dev.rabauer.quanta.backend.jooq.Tables.COUNTERPART_OBLIGATION;
import static dev.rabauer.quanta.backend.jooq.Tables.EXTRACTION;

@ApplicationScoped
public class CounterpartRepository {

    private static final int MAX_NAME_CHARS = 300;
    /** Enough of a text to read the header lines of an e-mail. */
    private static final int HEAD_CHARS = 1500;

    @Inject
    DSLContext dsl;

    /** A readable document of the extraction stage; {@code head} is the beginning of its text. */
    public record Source(String path, String textSha256, Long lastModified, String head) {
    }

    /** What is stored about an analysed document. */
    public record Known(String path, Long caseId, String textSha256, int analysisVersion, boolean sortedByUser) {
    }

    /** One line of the case list the model chooses from. */
    public record Candidate(long id, String organisation, String title, Set<String> references, String lastMatter) {
    }

    public record NewObligation(Side side, String action, LocalDate due, String quote) {
    }

    /** Where a document goes: an existing case, a new one (organisation and title), or none (all null). */
    public record Target(Long caseId, String organisation, String title) {
        static final Target NONE = new Target(null, null, null);
    }

    /** The checked result of one analysis. */
    public record Analysed(String path, String textSha256, int version, LocalDate date, boolean writtenByMe,
                           String matter, List<String> references, Target target, List<NewObligation> obligations) {
    }

    // ------------------------------------------------------------ reading, for the background run

    public List<Source> sources() {
        return dsl.select(EXTRACTION.SOURCE_PATH, EXTRACTION.TEXT_SHA256, EXTRACTION.SOURCE_LAST_MODIFIED,
                        DSL.left(EXTRACTION.TEXT, HEAD_CHARS))
                .from(EXTRACTION)
                .where(EXTRACTION.STATUS.in(ExtractionStatus.DONE, ExtractionStatus.CONFLICT))
                .and(EXTRACTION.TEXT.isNotNull())
                .and(EXTRACTION.TEXT_SHA256.isNotNull())
                .fetch(Records.mapping(Source::new));
    }

    public List<Known> known() {
        return dsl.select(COUNTERPART_DOCUMENT.SOURCE_PATH, COUNTERPART_DOCUMENT.CASE_ID,
                        COUNTERPART_DOCUMENT.TEXT_SHA256, COUNTERPART_DOCUMENT.ANALYSIS_VERSION,
                        COUNTERPART_DOCUMENT.SORTED_BY_USER)
                .from(COUNTERPART_DOCUMENT)
                .fetch(Records.mapping(Known::new));
    }

    /** The most recently used cases, oldest first. Closed ones are included: a late letter belongs to its old case. */
    public List<Candidate> candidates(int limit) {
        List<Candidate> result = new ArrayList<>();
        dsl.selectFrom(COUNTERPART_CASE)
                .orderBy(COUNTERPART_CASE.UPDATED_AT.desc(), COUNTERPART_CASE.ID.desc()).limit(limit)
                .forEach(c -> {
                    Set<String> references = new LinkedHashSet<>();
                    String last = null;
                    for (DocumentView d : documents(COUNTERPART_DOCUMENT.CASE_ID.eq(c.getId()))) {
                        references.addAll(d.references());
                        last = d.matter() == null ? last : d.matter();
                    }
                    result.add(new Candidate(c.getId(), c.getOrganisation(), c.getTitle(), references, last));
                });
        return result.reversed();
    }

    // ------------------------------------------------------------ writing, by the background run

    /**
     * Stores an analysis. The user's decisions win: a document that already has a case (or was sorted by hand) stays
     * where it is, and only suggestions nobody has looked at are replaced.
     */
    @Transactional
    public void store(Analysed a, Instant now) {
        Known before = known(a.path());
        boolean keepCase = before != null && (before.sortedByUser() || before.caseId() != null);
        Long caseId = keepCase ? before.caseId() : resolve(a.target(), now);

        var record = dsl.newRecord(COUNTERPART_DOCUMENT);
        record.setSourcePath(a.path());
        record.setCaseId(caseId);
        record.setTextSha256(a.textSha256());
        record.setAnalysisVersion(a.version());
        record.setDocumentDate(a.date());
        record.setWrittenByMe(a.writtenByMe());
        record.setMatter(a.matter());
        record.setReferenceNumbers(String.join("\n", a.references()));
        record.setSortedByUser(before != null && before.sortedByUser());
        record.setAnalysedAt(now);
        dsl.insertInto(COUNTERPART_DOCUMENT).set(record)
                .onConflict(COUNTERPART_DOCUMENT.SOURCE_PATH).doUpdate().set(record)
                .execute();

        dsl.deleteFrom(COUNTERPART_OBLIGATION)
                .where(COUNTERPART_OBLIGATION.SOURCE_PATH.eq(a.path()))
                .and(COUNTERPART_OBLIGATION.STATUS.eq(ObligationStatus.SUGGESTED))
                .execute();
        Set<LocalDate> decided = dsl.select(COUNTERPART_OBLIGATION.DUE).from(COUNTERPART_OBLIGATION)
                .where(COUNTERPART_OBLIGATION.SOURCE_PATH.eq(a.path()))
                .fetchSet(COUNTERPART_OBLIGATION.DUE);
        for (NewObligation o : a.obligations()) {
            if (!decided.contains(o.due())) {
                dsl.insertInto(COUNTERPART_OBLIGATION)
                        .set(COUNTERPART_OBLIGATION.SOURCE_PATH, a.path())
                        .set(COUNTERPART_OBLIGATION.SIDE, o.side())
                        .set(COUNTERPART_OBLIGATION.ACTION, o.action())
                        .set(COUNTERPART_OBLIGATION.DUE, o.due())
                        .set(COUNTERPART_OBLIGATION.QUOTE, o.quote())
                        .set(COUNTERPART_OBLIGATION.STATUS, ObligationStatus.SUGGESTED)
                        .set(COUNTERPART_OBLIGATION.CREATED_AT, now)
                        .execute();
            }
        }
        touch(caseId, now, true);
    }

    /** A moved file keeps its case and obligations (the foreign key cascades the new path). */
    @Transactional
    public void rename(String oldPath, String newPath) {
        dsl.update(COUNTERPART_DOCUMENT).set(COUNTERPART_DOCUMENT.SOURCE_PATH, newPath)
                .where(COUNTERPART_DOCUMENT.SOURCE_PATH.eq(oldPath)).execute();
    }

    /** Forgets a vanished document, unless the user has worked with it. Returns whether it was removed. */
    @Transactional
    public boolean removeUntouched(String path) {
        Known before = known(path);
        int removed = dsl.deleteFrom(COUNTERPART_DOCUMENT)
                .where(COUNTERPART_DOCUMENT.SOURCE_PATH.eq(path))
                .and(COUNTERPART_DOCUMENT.SORTED_BY_USER.isFalse())
                .andNotExists(dsl.selectOne().from(COUNTERPART_OBLIGATION)
                        .where(COUNTERPART_OBLIGATION.SOURCE_PATH.eq(path))
                        .and(COUNTERPART_OBLIGATION.STATUS.ne(ObligationStatus.SUGGESTED)))
                .execute();
        if (removed > 0) {
            deleteIfEmpty(before.caseId());
        }
        return removed > 0;
    }

    // ------------------------------------------------------------ the user's decisions

    /** Moves a document to another case, a new case or none. False if the document or the case does not exist. */
    @Transactional
    public boolean sort(String path, Target target, Instant now) {
        Known before = known(path);
        if (before == null || (target.caseId() != null && !caseExists(target.caseId()))) {
            return false;
        }
        Long caseId = resolve(target, now);
        dsl.update(COUNTERPART_DOCUMENT)
                .set(COUNTERPART_DOCUMENT.CASE_ID, caseId)
                .set(COUNTERPART_DOCUMENT.SORTED_BY_USER, true)
                .where(COUNTERPART_DOCUMENT.SOURCE_PATH.eq(path)).execute();
        touch(caseId, now, false);
        if (!Objects.equals(before.caseId(), caseId)) {
            deleteIfEmpty(before.caseId());
        }
        return true;
    }

    @Transactional
    public boolean updateCase(long id, String organisation, String title, boolean closed, Instant now) {
        return dsl.update(COUNTERPART_CASE)
                .set(COUNTERPART_CASE.ORGANISATION, cut(organisation))
                .set(COUNTERPART_CASE.TITLE, cut(title))
                .set(COUNTERPART_CASE.CLOSED, closed)
                .set(COUNTERPART_CASE.UPDATED_AT, now)
                .where(COUNTERPART_CASE.ID.eq(id)).execute() > 0;
    }

    @Transactional
    public boolean updateObligation(long id, Side side, String action, LocalDate due, ObligationStatus status) {
        return dsl.update(COUNTERPART_OBLIGATION)
                .set(COUNTERPART_OBLIGATION.SIDE, side)
                .set(COUNTERPART_OBLIGATION.ACTION, action)
                .set(COUNTERPART_OBLIGATION.DUE, due)
                .set(COUNTERPART_OBLIGATION.STATUS, status)
                .where(COUNTERPART_OBLIGATION.ID.eq(id)).execute() > 0;
    }

    // ------------------------------------------------------------ reading, for the UI

    public List<CaseView> cases() {
        return cases(DSL.noCondition());
    }

    public CaseView findCase(long id) {
        return cases(COUNTERPART_CASE.ID.eq(id)).stream().findFirst().orElse(null);
    }

    private List<CaseView> cases(Condition condition) {
        Field<Integer> documents = DSL.count(COUNTERPART_DOCUMENT.SOURCE_PATH);
        Field<LocalDate> first = DSL.min(COUNTERPART_DOCUMENT.DOCUMENT_DATE);
        Field<LocalDate> last = DSL.max(COUNTERPART_DOCUMENT.DOCUMENT_DATE);
        return dsl.select(COUNTERPART_CASE.ID, COUNTERPART_CASE.ORGANISATION, COUNTERPART_CASE.TITLE,
                        COUNTERPART_CASE.CLOSED, documents, first, last, COUNTERPART_CASE.UPDATED_AT)
                .from(COUNTERPART_CASE)
                .leftJoin(COUNTERPART_DOCUMENT).on(COUNTERPART_DOCUMENT.CASE_ID.eq(COUNTERPART_CASE.ID))
                .where(condition)
                .groupBy(COUNTERPART_CASE.ID)
                .orderBy(COUNTERPART_CASE.CLOSED, last.desc().nullsLast(), COUNTERPART_CASE.ID.desc())
                .fetch(Records.mapping(CaseView::new));
    }

    /** The documents of a case, oldest first; {@code null} lists those that belong to none. */
    public List<DocumentView> documentsOf(Long caseId) {
        return documents(caseId == null ? COUNTERPART_DOCUMENT.CASE_ID.isNull() : COUNTERPART_DOCUMENT.CASE_ID.eq(caseId));
    }

    private List<DocumentView> documents(Condition condition) {
        return dsl.select(COUNTERPART_DOCUMENT.SOURCE_PATH, COUNTERPART_DOCUMENT.CASE_ID,
                        COUNTERPART_DOCUMENT.DOCUMENT_DATE, COUNTERPART_DOCUMENT.WRITTEN_BY_ME,
                        COUNTERPART_DOCUMENT.MATTER, COUNTERPART_DOCUMENT.REFERENCE_NUMBERS,
                        COUNTERPART_DOCUMENT.SORTED_BY_USER, EXTRACTION.SOURCE_PATH)
                .from(COUNTERPART_DOCUMENT)
                .leftJoin(EXTRACTION).on(EXTRACTION.SOURCE_PATH.eq(COUNTERPART_DOCUMENT.SOURCE_PATH))
                .where(condition)
                .orderBy(COUNTERPART_DOCUMENT.DOCUMENT_DATE.asc().nullsLast(), COUNTERPART_DOCUMENT.SOURCE_PATH)
                .fetch(r -> new DocumentView(r.value1(), r.value2(), r.value3(), r.value4(), r.value5(),
                        r.value6() == null || r.value6().isEmpty() ? List.of() : List.of(r.value6().split("\n")),
                        r.value7(), r.value8() != null));
    }

    /** All obligations with one of the statuses, earliest due date first. */
    public List<ObligationView> obligations(Collection<ObligationStatus> statuses) {
        return obligations(COUNTERPART_OBLIGATION.STATUS.in(statuses));
    }

    public List<ObligationView> obligationsOfCase(long caseId) {
        return obligations(COUNTERPART_DOCUMENT.CASE_ID.eq(caseId));
    }

    public List<ObligationView> obligationsOfDocument(String path) {
        return obligations(COUNTERPART_OBLIGATION.SOURCE_PATH.eq(path));
    }

    public ObligationView findObligation(long id) {
        return obligations(COUNTERPART_OBLIGATION.ID.eq(id)).stream().findFirst().orElse(null);
    }

    private List<ObligationView> obligations(Condition condition) {
        return dsl.select(COUNTERPART_OBLIGATION.ID, COUNTERPART_OBLIGATION.SOURCE_PATH, COUNTERPART_CASE.ID,
                        COUNTERPART_CASE.ORGANISATION, COUNTERPART_CASE.TITLE, COUNTERPART_OBLIGATION.SIDE,
                        COUNTERPART_OBLIGATION.ACTION, COUNTERPART_OBLIGATION.DUE, COUNTERPART_OBLIGATION.QUOTE,
                        COUNTERPART_OBLIGATION.STATUS)
                .from(COUNTERPART_OBLIGATION)
                .join(COUNTERPART_DOCUMENT).on(COUNTERPART_DOCUMENT.SOURCE_PATH.eq(COUNTERPART_OBLIGATION.SOURCE_PATH))
                .leftJoin(COUNTERPART_CASE).on(COUNTERPART_CASE.ID.eq(COUNTERPART_DOCUMENT.CASE_ID))
                .where(condition)
                .orderBy(COUNTERPART_OBLIGATION.DUE, COUNTERPART_OBLIGATION.ID)
                .fetch(Records.mapping(ObligationView::new));
    }

    // ------------------------------------------------------------ helpers

    private Known known(String path) {
        return dsl.select(COUNTERPART_DOCUMENT.SOURCE_PATH, COUNTERPART_DOCUMENT.CASE_ID,
                        COUNTERPART_DOCUMENT.TEXT_SHA256, COUNTERPART_DOCUMENT.ANALYSIS_VERSION,
                        COUNTERPART_DOCUMENT.SORTED_BY_USER)
                .from(COUNTERPART_DOCUMENT)
                .where(COUNTERPART_DOCUMENT.SOURCE_PATH.eq(path))
                .fetchOne(Records.mapping(Known::new));
    }

    private boolean caseExists(long id) {
        return dsl.fetchExists(COUNTERPART_CASE, COUNTERPART_CASE.ID.eq(id));
    }

    private Long resolve(Target target, Instant now) {
        if (target.caseId() != null && caseExists(target.caseId())) {
            return target.caseId();
        }
        if (target.title() == null) {
            return null;
        }
        return dsl.insertInto(COUNTERPART_CASE)
                .set(COUNTERPART_CASE.ORGANISATION, cut(target.organisation()))
                .set(COUNTERPART_CASE.TITLE, cut(target.title()))
                .set(COUNTERPART_CASE.CLOSED, false)
                .set(COUNTERPART_CASE.CREATED_AT, now)
                .set(COUNTERPART_CASE.UPDATED_AT, now)
                .returningResult(COUNTERPART_CASE.ID)
                .fetchSingle().value1();
    }

    private void touch(Long caseId, Instant now, boolean reopen) {
        if (caseId != null) {
            var update = dsl.update(COUNTERPART_CASE).set(COUNTERPART_CASE.UPDATED_AT, now);
            (reopen ? update.set(COUNTERPART_CASE.CLOSED, false) : update)
                    .where(COUNTERPART_CASE.ID.eq(caseId)).execute();
        }
    }

    private void deleteIfEmpty(Long caseId) {
        if (caseId != null) {
            dsl.deleteFrom(COUNTERPART_CASE)
                    .where(COUNTERPART_CASE.ID.eq(caseId))
                    .andNotExists(dsl.selectOne().from(COUNTERPART_DOCUMENT).where(COUNTERPART_DOCUMENT.CASE_ID.eq(caseId)))
                    .execute();
        }
    }

    private static String cut(String name) {
        String value = name == null ? "" : name.replaceAll("\\s+", " ").strip();
        return value.length() > MAX_NAME_CHARS ? value.substring(0, MAX_NAME_CHARS) : value;
    }
}
