package dev.rabauer.quanta.backend.counterpart;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** JSON shapes of the Counterpart API. */
public final class CounterpartViews {

    private CounterpartViews() {
    }

    /**
     * The home screen. The lists (waiting on them, waiting on me, overdue) are built in the browser, because only the
     * browser knows which day it is for the user.
     */
    public record Overview(List<ObligationView> obligations, List<CaseView> cases, List<DocumentView> unsorted) {
    }

    public record CaseView(long id, String organisation, String title, boolean closed, int documents,
                           LocalDate firstDate, LocalDate lastDate, Instant updatedAt) {
    }

    /** @param contact mail address the other side last wrote from, or null */
    public record CaseDetail(CaseView summary, List<DocumentView> documents, List<ObligationView> obligations,
                             List<NoteView> notes, String contact) {
    }

    public record NoteView(long id, NoteKind kind, LocalDate date, String text) {
    }

    /** @param available false if the file is gone; what the user confirmed about it is kept */
    public record DocumentView(String path, Long caseId, LocalDate date, boolean writtenByMe, String matter,
                               List<String> references, boolean sortedByUser, boolean available) {
    }

    /** Where a document is now; {@code caseId} is null if it belongs to no case. */
    public record SortedView(Long caseId) {
    }

    /**
     * @param firstDue   the date that was missed first, if a reminder has set a new one since
     * @param path       null if the user added the obligation by hand; then there is no quote either
     * @param calculated the document names a period and the date was worked out from the document's date
     */
    public record ObligationView(long id, String path, Long caseId, String organisation, String caseTitle, Side side,
                                 String action, LocalDate due, String quote, ObligationStatus status,
                                 BigDecimal amount, String currency, boolean calculated, LocalDate doneOn,
                                 LocalDate firstDue, LocalDate documentDate) {
    }

    /** The text of a document with the position of every quote in it (end exclusive), for click-to-source. */
    public record SourceView(String path, String text, List<Highlight> highlights) {
    }

    public record Highlight(long obligationId, int start, int end) {
    }

    /**
     * @param missing name of the setting that still has to be filled in, or null
     * @param me      the user's name, to sign letters with
     */
    public record StatusView(boolean enabled, String missing, String me, boolean running, String currentFile, int done, int total,
                             Instant startedAt, Instant finishedAt, RunResult lastResult) {
    }

    public record RunResult(int analysed, int renamed, int removed, int failed) {
    }
}
