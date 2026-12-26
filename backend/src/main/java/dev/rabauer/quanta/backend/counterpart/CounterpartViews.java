package dev.rabauer.quanta.backend.counterpart;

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

    public record CaseDetail(CaseView summary, List<DocumentView> documents, List<ObligationView> obligations) {
    }

    /** @param available false if the file is gone; what the user confirmed about it is kept */
    public record DocumentView(String path, Long caseId, LocalDate date, boolean writtenByMe, String matter,
                               List<String> references, boolean sortedByUser, boolean available) {
    }

    public record ObligationView(long id, String path, Long caseId, String organisation, String caseTitle, Side side,
                                 String action, LocalDate due, String quote, ObligationStatus status) {
    }

    /** The text of a document with the position of every quote in it (end exclusive), for click-to-source. */
    public record SourceView(String path, String text, List<Highlight> highlights) {
    }

    public record Highlight(long obligationId, int start, int end) {
    }

    /** @param missing name of the setting that still has to be filled in, or null */
    public record StatusView(boolean enabled, String missing, boolean running, String currentFile, int done, int total,
                             Instant startedAt, Instant finishedAt, RunResult lastResult) {
    }

    public record RunResult(int analysed, int renamed, int removed, int failed) {
    }
}
