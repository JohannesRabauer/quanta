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

    /** Words proven to be in the record; {@code path} is null if they are from a note. */
    public record Passage(String path, LocalDate date, boolean mine, String quote) {
    }

    public record AnswerPoint(String statement, Passage source) {
    }

    /** @param leftOut letters and notes that did not fit into the question to the model */
    public record AnswerView(String question, List<AnswerPoint> points, int leftOut) {
    }

    /**
     * @param answer the passage that answers it, or null
     * @param unsure the model sees an answer but could not show where it is
     */
    public record QuestionView(Passage question, Passage answer, boolean unsure) {
    }

    public record ChangedStory(String topic, Passage earlier, Passage later) {
    }

    public record CaseCheckView(List<QuestionView> questions, List<ChangedStory> changes) {
    }

    /** Everything needed to work out how organisations behaved over time. */
    public record HistoryView(List<CaseView> cases, List<EventView> events, List<ObligationView> obligations) {
    }

    /**
     * Somebody wrote: a document, or a letter the user recorded as sent.
     *
     * @param seenAt when the document first turned up; null for a recorded letter
     */
    public record EventView(long caseId, LocalDate date, boolean mine, Instant seenAt) {
    }

    /** The text of a document with the position of every quote in it (end exclusive), for click-to-source. */
    public record SourceView(String path, String text, List<Highlight> highlights) {
    }

    /** @param obligationId the obligation, or minus the id of a contract */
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
