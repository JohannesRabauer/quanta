package dev.rabauer.quanta.backend.counterpart;

import dev.rabauer.quanta.backend.counterpart.ContractAnalyst.After;
import dev.rabauer.quanta.backend.counterpart.ContractAnalyst.Interval;
import dev.rabauer.quanta.backend.counterpart.ContractAnalyst.Kind;
import dev.rabauer.quanta.backend.counterpart.ContractAnalyst.Reading;
import dev.rabauer.quanta.backend.counterpart.ContractTerms.CancelTo;
import dev.rabauer.quanta.backend.counterpart.ContractTerms.Continuation;
import dev.rabauer.quanta.backend.counterpart.ContractTerms.Missing;
import dev.rabauer.quanta.backend.counterpart.ContractTerms.Outlook;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.Period;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The date arithmetic of the contract radar, and what is accepted from the model. */
class ContractTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 26);
    private static final Period YEAR = Period.ofMonths(12);
    private static final Period THREE_MONTHS = Period.ofMonths(3);
    private static final Period MONTH = Period.ofMonths(1);

    private static ContractTerms terms(String start, Period term, Period notice, Period renewal, Continuation c, CancelTo to) {
        return new ContractTerms(start == null ? null : LocalDate.parse(start), null, term, notice, renewal, c, to);
    }

    private static Outlook by(String cancelBy, String endsOn) {
        return new Outlook(cancelBy == null ? null : LocalDate.parse(cancelBy), LocalDate.parse(endsOn), null);
    }

    @Test
    void theFirstTermCanStillBeLeft() {
        assertEquals(by("2026-12-31", "2027-03-31"), terms("2025-04-01", Period.ofMonths(24), THREE_MONTHS, YEAR, Continuation.RENEWS, CancelTo.ANY_DAY).outlook(TODAY));
        assertEquals(by("2027-02-17", "2027-03-31"), terms("2025-04-01", Period.ofMonths(24), Period.ofWeeks(6), YEAR, Continuation.RENEWS, CancelTo.ANY_DAY).outlook(TODAY));
    }

    @Test
    void onTheLastDayItIsNotTooLateAndTheDayAfterTheNextTermCounts() {
        ContractTerms t = terms("2024-04-01", YEAR, THREE_MONTHS, YEAR, Continuation.RENEWS, CancelTo.ANY_DAY);
        assertEquals(by("2026-12-31", "2027-03-31"), t.outlook(LocalDate.of(2026, 12, 31)));
        assertEquals(by("2027-12-31", "2028-03-31"), t.outlook(LocalDate.of(2027, 1, 1)));
    }

    @Test
    void renewalsDoNotDriftAtMonthEnds() {
        // starts on the 31st, renewed monthly: every end is counted from the first one
        ContractTerms t = terms("2026-01-31", MONTH, Period.ofDays(1), MONTH, Continuation.RENEWS, CancelTo.ANY_DAY);
        assertEquals(LocalDate.of(2026, 12, 27), t.outlook(TODAY).endsOn());
    }

    @Test
    void anOpenEndIsReachedAtTheNextPossibleDay() {
        assertEquals(by(null, "2027-01-26"), terms("2020-01-01", YEAR, MONTH, null, Continuation.OPEN, CancelTo.ANY_DAY).outlook(TODAY));
        assertEquals(by("2026-12-31", "2027-01-31"), terms(null, null, MONTH, null, Continuation.OPEN, CancelTo.MONTH_END).outlook(TODAY));
        assertEquals(by("2027-09-30", "2027-12-31"), terms(null, null, THREE_MONTHS, null, Continuation.OPEN, CancelTo.YEAR_END).outlook(TODAY));
        assertEquals(by("2027-02-17", "2027-03-31"), terms(null, null, Period.ofWeeks(6), null, Continuation.OPEN, CancelTo.QUARTER_END).outlook(TODAY));
        assertEquals(by("2027-11-30", "2027-12-31"), terms("2025-04-17", null, MONTH, YEAR, Continuation.RENEWS, CancelTo.YEAR_END).outlook(TODAY));
        // the notice for the end of the first term is late, so it ends a month after today, but not before that term
        assertEquals(by(null, "2027-01-26"), terms("2025-01-10", Period.ofMonths(24), MONTH, null, Continuation.OPEN, CancelTo.ANY_DAY).outlook(TODAY));
    }

    @Test
    void withoutStartOrNoticeThereIsNoDate() {
        assertEquals(Missing.START, terms(null, YEAR, MONTH, YEAR, Continuation.RENEWS, CancelTo.ANY_DAY).outlook(TODAY).missing());
        assertEquals(Missing.NOTICE, terms("2026-06-01", YEAR, null, YEAR, Continuation.RENEWS, CancelTo.ANY_DAY).outlook(TODAY).missing());
        assertEquals(Missing.START, terms(null, YEAR, null, null, Continuation.ENDS, CancelTo.ANY_DAY).outlook(TODAY).missing());
        assertEquals(by(null, "2027-05-31"), terms("2026-06-01", YEAR, null, null, Continuation.ENDS, CancelTo.ANY_DAY).outlook(TODAY));
    }

    @Test
    void lengthsAreReadInGermanAndEnglish() {
        assertEquals(List.of(Period.ofMonths(24)), Durations.in("Die Mindestlaufzeit beträgt 24 Monate."));
        assertEquals(List.of(THREE_MONTHS), Durations.in("mit einer Frist von drei (3) Monaten zum Ende der Laufzeit"));
        assertEquals(List.of(Period.ofWeeks(4)), Durations.in("Kündigungsfrist: | 4 Wochen |"));
        assertEquals(List.of(YEAR, MONTH), Durations.in("a twelve-month term, then one month's notice"));
        assertEquals(List.of(YEAR), Durations.in("verlängert sich um ein weiteres Jahr"));
        assertEquals(List.of(Period.ofMonths(24)), Durations.in("for 2 years"));
        assertEquals(List.of(Period.ofDays(28)), Durations.in("not less than twenty-eight days' notice"));
        assertEquals(List.of(Period.ofWeeks(6)), Durations.in("sechswöchige Frist"));
        assertEquals(List.of(THREE_MONTHS), Durations.in("ein Quartal vorher"));
        assertEquals(List.of(), Durations.in("bis Ende März eines Jahres, am 5. eines Monats"));
        assertEquals(List.of(MONTH), Durations.in("innerhalb eines Monats"));
        assertEquals(List.of(), Durations.in("im Jahr 2026 für 24,95 Euro"));
        assertEquals(List.of(MONTH), Durations.noticeIn("Danach monatlich kündbar"));
        assertEquals(List.of(Period.ZERO), Durations.noticeIn("You can cancel at any time"));
        assertEquals(CancelTo.YEAR_END, Durations.cancelTo("drei Monate zum 31.12. eines Jahres"));
        assertEquals(CancelTo.MONTH_END, Durations.cancelTo("mit einer Frist von vier Wochen zum Monatsende"));
        assertEquals(CancelTo.ANY_DAY, Durations.cancelTo("drei Monate zum Ende der Laufzeit"));
    }

    private static final String LETTER = """
            Willkommen bei Fitnessfabrik!
            Ihr Vertrag beginnt am 01.04.2026. Die Mindestlaufzeit beträgt 12 Monate. Er verlängert sich um 6 Monate, \
            wenn er nicht mit einer Frist von vier Wochen zum Ende der Laufzeit gekündigt wird.
            Der Beitrag beträgt 29,90 EUR pro Monat.""";
    private static final String CLAUSE = "Er verlängert sich um 6 Monate, wenn er nicht mit einer Frist von vier Wochen zum Ende der Laufzeit gekündigt wird.";

    private static Reading reading(Kind kind, String term, String notice, String price, Interval every) {
        return new Reading("", kind, "Fitnessfabrik", "Mitgliedschaft", "2026-04-01", "", term, notice, After.RENEWS, "6 Monate", price, every);
    }

    @Test
    void onlyWhatTheDocumentSaysCounts() {
        var found = ContractFinder.check(reading(Kind.RUNNING_CONTRACT, "12 months", "4 weeks", "29.90 EUR", Interval.MONTH), LETTER, TODAY).orElseThrow();
        assertEquals(new ContractTerms(LocalDate.of(2026, 4, 1), null, YEAR, Period.ofWeeks(4), Period.ofMonths(6), Continuation.RENEWS, CancelTo.ANY_DAY), found.terms());
        assertEquals(ContractFinder.Every.MONTH, found.every());
        assertTrue(found.quotes().contains(CLAUSE), found.quotes() + "");
        assertEquals(by("2027-03-03", "2027-03-31"), found.terms().outlook(TODAY));

        var invented = ContractFinder.check(reading(Kind.RUNNING_CONTRACT, "24 Monate", "3 months", "29,90 EUR", Interval.YEAR), LETTER, TODAY).orElseThrow();
        assertNull(invented.terms().term());
        assertNull(invented.terms().notice());
        assertEquals(ContractFinder.Every.MONTH, invented.every(), "the letter says per month");
        assertTrue(ContractFinder.check(reading(Kind.RUNNING_CONTRACT, "12 Monate", "", "", Interval.OTHER), LETTER.replace("Fitnessfabrik", "uns"), TODAY).isEmpty(),
                "nobody of this name is in the letter");
        assertTrue(ContractFinder.check(reading(Kind.OFFER, "12 Monate", "4 weeks", "", Interval.OTHER), LETTER, TODAY).isEmpty());
    }

    @Test
    void theRightClauseProvesAValue() {
        String text = """
                Glasnetz GmbH
                Preisgarantie                   | 24 Monate
                Mindestvertragslaufzeit         | 24 Monate
                Kündigungsfrist                 | 4 Wochen
                Nach der Mindestlaufzeit        | unbefristet, jederzeit mit der oben
                                                | genannten Frist kündbar

                Sie können den Vertrag innerhalb von 14 Tagen widerrufen.
                Erhöhen wir den Preis, können Sie innerhalb von 14 Tagen kündigen.""";
        var found = ContractFinder.check(new Reading("", Kind.RUNNING_CONTRACT, "Glasnetz", "Internet", "", "", "24 Monate", "4 Wochen",
                After.RUNS_ON, "", "", Interval.OTHER), text, TODAY).orElseThrow();
        assertEquals(Continuation.OPEN, found.terms().continuation());
        assertEquals(3, found.quotes().size(), found.quotes() + "");
        assertTrue(found.quotes().getFirst().startsWith("Mindestvertragslaufzeit"));
        assertTrue(found.quotes().stream().allMatch(q -> QuoteFinder.find(text, q).isPresent()));
    }

    private static Reading car(After after, String term, String renewal) {
        return new Reading("", Kind.RUNNING_CONTRACT, "Karwendel", "Kfz", "", "", term, "ein Monat", after, renewal, "", Interval.OTHER);
    }

    @Test
    void aRenewalIsNoFirstTermAndAFirstTermNoRenewal() {
        String yearly = "Karwendel. Der Vertrag verlängert sich jeweils am 1. Januar um ein Jahr. Ihre Kündigung muss uns einen Monat vor dem Jahresende (31.12.) erreichen.";
        var car = ContractFinder.check(car(After.RENEWS, "1 Jahr", "1 Jahr"), yearly, TODAY).orElseThrow().terms();
        assertNull(car.term());
        assertEquals(by("2027-11-30", "2027-12-31"), car.outlook(TODAY));

        String once = "Karwendel. Beide Seiten binden sich zunächst für achtzehn Monate.";
        var bound = ContractFinder.check(car(After.RENEWS, "18 Monate", "18 Monate"), once, TODAY).orElseThrow().terms();
        assertEquals(Period.ofMonths(18), bound.term());
        assertNull(bound.renewal());
    }

    @Test
    void aContractThatEndsByItselfNeedsNoCancellation() {
        String text = "Harbour Insurance\n\nYour cover begins on 1 May 2026 and ends on 30 April 2027. We do not renew this policy automatically.";
        var found = ContractFinder.check(new Reading("", Kind.RUNNING_CONTRACT, "Harbour", "Contents", "2026-05-01", "2027-04-30", "", "21 days",
                After.ENDS, "", "", Interval.OTHER), text, TODAY).orElseThrow();
        assertEquals(new Outlook(null, LocalDate.of(2027, 4, 30), null), found.terms().outlook(TODAY));
    }

    @Test
    void longTermsAreCutToWhatMatters() {
        String filler = "Dies ist eine allgemeine Bestimmung ohne Belang. ".repeat(200);
        String excerpt = ContractFinder.excerpt(filler + CLAUSE + filler, 6000);
        assertTrue(excerpt.contains(CLAUSE) && excerpt.length() < 6000, excerpt.length() + "");
        assertFalse(ContractFinder.excerpt(LETTER, 6000).contains("[…]"));
    }
}
