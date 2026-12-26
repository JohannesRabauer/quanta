package dev.rabauer.quanta.backend.counterpart;

import java.time.LocalDate;
import java.time.Month;
import java.time.Period;
import java.time.YearMonth;

/**
 * What a contract says about its end. All dates on the radar are worked out here, never by a model.
 *
 * @param endsOn  last day of the first term if it is written down; otherwise it follows from start and term
 * @param renewal by how much it is extended each time; only with {@link Continuation#RENEWS}
 */
public record ContractTerms(LocalDate startsOn, LocalDate endsOn, Period term, Period notice, Period renewal,
                            Continuation continuation, CancelTo cancelTo) {

    /** What happens when nobody cancels: another fixed term, an open end, or it simply stops. */
    public enum Continuation {
        RENEWS, OPEN, ENDS
    }

    /** The days an open-ended contract can end on. */
    public enum CancelTo {
        ANY_DAY, MONTH_END, QUARTER_END, YEAR_END
    }

    public enum Missing {
        START, NOTICE
    }

    /**
     * @param cancelBy last day on which the other side must have the cancellation; null if any day will do, if the
     *                 contract stops by itself or if something is missing
     * @param endsOn   last day of the contract if it is cancelled by then (or today)
     * @param missing  what has to be filled in before a date can be given
     */
    public record Outlook(LocalDate cancelBy, LocalDate endsOn, Missing missing) {
    }

    private static final int MAX_RENEWALS = 600;

    public Outlook outlook(LocalDate today) {
        LocalDate firstEnd = endsOn != null ? endsOn
                : startsOn != null && isPositive(term) ? startsOn.plus(term).minusDays(1) : null;
        if (continuation == Continuation.ENDS) {
            return new Outlook(null, firstEnd, firstEnd == null ? Missing.START : null);
        }
        boolean yearly = continuation == Continuation.RENEWS && !isPositive(term) && cancelTo != CancelTo.ANY_DAY; // "each 1 January"
        if (firstEnd == null && !yearly && (isPositive(term) || continuation == Continuation.RENEWS)) {
            return new Outlook(null, null, Missing.START);
        }
        if (notice == null) {
            return new Outlook(null, firstEnd != null && !firstEnd.isBefore(today) ? firstEnd : null, Missing.NOTICE);
        }
        if (firstEnd != null && !lastDayToCancel(firstEnd).isBefore(today)) {
            return new Outlook(lastDayToCancel(firstEnd), firstEnd, null);
        }
        return continuation == Continuation.RENEWS && isPositive(renewal) && firstEnd != null ? nextRenewal(firstEnd, today) : openEnd(firstEnd, today);
    }

    private Outlook nextRenewal(LocalDate firstEnd, LocalDate today) {
        LocalDate next = firstEnd.plusDays(1);
        for (int n = 1; n <= MAX_RENEWALS; n++) { // counted from the first end: adding month by month would drift at month ends
            LocalDate end = next.plus(renewal.multipliedBy(n)).minusDays(1);
            if (!lastDayToCancel(end).isBefore(today)) {
                return new Outlook(lastDayToCancel(end), end, null);
            }
        }
        return new Outlook(null, null, Missing.START);
    }

    private Outlook openEnd(LocalDate firstEnd, LocalDate today) {
        LocalDate earliest = today.plus(notice);
        if (firstEnd != null && firstEnd.isAfter(earliest)) {
            earliest = firstEnd;
        }
        if (cancelTo == CancelTo.ANY_DAY) {
            return new Outlook(null, earliest, null);
        }
        LocalDate end = periodEnd(firstEnd != null && firstEnd.isAfter(today) ? firstEnd : today);
        while (lastDayToCancel(end).isBefore(today)) {
            end = periodEnd(end.plusDays(1));
        }
        return new Outlook(lastDayToCancel(end), end, null);
    }

    /** Three months before the end of 31 December is 30 September: the full period must lie between the two days. */
    private LocalDate lastDayToCancel(LocalDate end) {
        return end.plusDays(1).minus(notice).minusDays(1);
    }

    private LocalDate periodEnd(LocalDate day) {
        return switch (cancelTo) {
            case ANY_DAY -> day;
            case MONTH_END -> YearMonth.from(day).atEndOfMonth();
            case QUARTER_END -> YearMonth.of(day.getYear(), (day.getMonthValue() + 2) / 3 * 3).atEndOfMonth();
            case YEAR_END -> LocalDate.of(day.getYear(), Month.DECEMBER, 31);
        };
    }

    private static boolean isPositive(Period p) {
        return p != null && !p.isZero() && !p.isNegative();
    }
}
