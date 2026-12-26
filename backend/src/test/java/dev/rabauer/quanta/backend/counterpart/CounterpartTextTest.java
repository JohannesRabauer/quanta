package dev.rabauer.quanta.backend.counterpart;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Quotes, due dates and mail headers: the checks that keep invented facts out. */
class CounterpartTextTest {

    private static final LocalDate LETTER = LocalDate.of(2026, 4, 14);

    private static String found(String text, String quote) {
        return QuoteFinder.find(text, quote).map(s -> text.substring(s.start(), s.end())).orElse(null);
    }

    @Test
    void quoteIsFoundAcrossLineBreaksCaseAndMarkdown() {
        String text = "Hallo,\n\nBitte zahlen Sie **417,80 EUR**,\n  bis zum 31.07.2026.\nGruß";
        assertEquals("Bitte zahlen Sie **417,80 EUR**,\n  bis zum 31.07.2026",
                found(text, "bitte zahlen Sie 417,80 EUR, bis zum 31.07.2026."));
    }

    @Test
    void alteredInventedOrTinyQuotesAreNotFound() {
        String text = "Bitte zahlen Sie 417,80 EUR bis zum 31.07.2026.";
        assertEquals(null, found(text, "Bitte zahlen Sie 471,80 EUR bis zum 31.07.2026."));
        assertEquals(null, found(text, "Wir erstatten den Betrag."));
        assertEquals(null, found(text, "bis zum"));
        assertEquals(null, found(text, null));
        assertEquals(null, found(null, "Bitte zahlen Sie"));
    }

    @Test
    void spanIsRightWhenLowerCasingWouldChangeTheLength() {
        assertEquals("Zahlung bis Freitag", found("İİİ Zahlung bis Freitag İ", "Zahlung bis Freitag"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "2026-07-31 | bis zum 31.07.2026                | 2026-07-31",
            "2026-07-31 | bis 31. 7. 26                     | 2026-07-31",
            "2026-03-31 | bis zum 31. März 2026             | 2026-03-31",
            "2026-06-17 | by 17 June 2026                   | 2026-06-17",
            "2026-06-17 | by June 17th, 2026                | 2026-06-17",
            "2026-06-17 | due 2026-06-17                    | 2026-06-17",
            "2026-04-17 | bis Freitag, 17.04., zurück       | 2026-04-17",
            "2025-04-17 | bis Freitag, 17.04., zurück       | 2026-04-17", // wrong year from the model
            "2026-01-10 | bis zum 10. Januar                | 2027-01-10", // next January, not the past one
            "2026-04-14 | Bitte schicken Sie mir Kopien     |",           // the letter's own date
            "2027-07-31 | bis zum 31.07.2026                |",
            "2026-07-30 | bis zum 31.07.2026                |",
            "2026-08-13 | Betrag 13.08 EUR                  |",
            "tomorrow   | bis zum 31.07.2026                |",
    })
    void dueDateMustBeWrittenInTheQuote(String reported, String quote, String expected) {
        assertEquals(Optional.ofNullable(expected).map(LocalDate::parse), DueDates.verify(reported, quote, LETTER));
    }

    @Test
    void mailHeaderTellsSenderAndDate() {
        MailHeader header = MailHeader.parse("From: Mara Vogt <mara@vogt.example>\nTo: x\nDate: 2026-03-03T09:12:00Z\nSubject: a\n\nFrom: nobody").orElseThrow();
        assertEquals(LocalDate.of(2026, 3, 3), header.date());
        assertTrue(header.isFromAny(List.of("MARA@vogt.example")));
        assertFalse(header.isFromAny(List.of("jonas@vogt.example", " ")));
        assertTrue(MailHeader.parse("Sehr geehrte Frau Vogt").isEmpty());
        assertEquals(null, MailHeader.parse("From: a@b.example\nSubject: x\n\nHallo").orElseThrow().date());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = { // the letter is from Tuesday, 14 April 2026
            "Bitte zahlen Sie innerhalb von 14 Tagen        | 2026-04-28",
            "binnen zwei Wochen nach Zugang                 | 2026-04-28",
            "within ten (10) days of this letter            | 2026-04-24",
            "We will reply within 5 working days            | 2026-04-21",
            "innerhalb eines Monats Widerspruch einlegen    | 2026-05-14",
            "zahlbar 30 Tage netto                          | 2026-05-14",
            "Ich melde mich in den nächsten 3 Tagen         | 2026-04-17",
            "Wir melden uns bis Freitag                     | 2026-04-17",
            "bis spätestens Dienstag                        | 2026-04-21",
            "Please reply by next Monday                    | 2026-04-20",
            "bis Ende September                             | 2026-09-30",
            "by the end of February                         | 2027-02-28",
            "bis Ende des Monats                            | 2026-04-30",
            "bis Ende Mai 2027                              | 2027-05-31",
            "Der Betrag wurde vor 14 Tagen überwiesen       |",
            "in the last 14 days                            |",
            "innerhalb der letzten 14 Tage                  |",
            "bis Ende der Woche                             |",
            "in 0 Tagen                                     |",
            "Vertrag mit 24 Monaten Laufzeit                |",
            "Bitte so bald wie möglich antworten            |",
    })
    void periodsCountFromTheDocumentsDate(String quote, String expected) {
        assertEquals(Optional.ofNullable(expected).map(d -> new DueDates.Due(LocalDate.parse(d), true)),
                DueDates.resolve("", quote, LETTER));
        assertEquals(Optional.empty(), DueDates.resolve("", quote, null));
    }

    @Test
    void aWrittenDateBeatsThePeriodAndAWrongOneIsNotReplacedByAPeriod() {
        String both = "innerhalb von 14 Tagen, also bis zum 30.04.2026";
        assertEquals(Optional.of(new DueDates.Due(LocalDate.of(2026, 4, 30), false)), DueDates.resolve("2026-04-30", both, LETTER));
        assertEquals(Optional.empty(), DueDates.resolve("2026-04-28", both, LETTER));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "5,00 EUR Mahngebühr, insgesamt 1.417,80 EUR | 1417.80 | EUR",
            "refund of €318.40                           | 318.40  | EUR",
            "Preis 49,- € im Jahr                        | 49.00   | EUR",
            "invoice for $1,250                          | 1250.00 | USD",
            "bis zum 31.07.2026                          |         |",
            "Rechnung 2026-031                           |         |",
    })
    void theLargestAmountCounts(String quote, java.math.BigDecimal amount, String currency) {
        assertEquals(Optional.ofNullable(amount).map(a -> new Money(a, currency)), Money.in(quote));
    }

    @Test
    void anAnsweredMailIsNotReadAgain() {
        String head = "From: A <a@b.example>\nSubject: Re: Termin\n\n";
        String old = "Am 03.03.2026 um 10:00 schrieb B <b@b.example>:\n> Bitte bis 10.03.2026 zahlen.";
        assertEquals(head + "Ist erledigt.", MailHeader.ownWords(head + "Ist erledigt.\n\n" + old));
        assertEquals(head + "Done.", MailHeader.ownWords(head + "Done.\n\nOn Tue, 3 Mar 2026 at 10:00, B wrote:\n> Pay by 10 March."));
        String below = MailHeader.ownWords(head + "> Wann kommst du?\n\nAm Freitag.");
        assertTrue(below.contains("Am Freitag.") && !below.contains("Wann"));
        assertEquals("On Monday he wrote:\nx", MailHeader.ownWords("On Monday he wrote:\nx"), "letters are left alone");
    }

    @Test
    void calendarEscapesAndFoldsLines() {
        var o = new CounterpartViews.ObligationView(5, "/a", 1L, "Müller; Söhne", "Kaution, Teil 2", Side.THEM,
                "Kaution überweisen", LocalDate.of(2026, 12, 31), "Wir überweisen,\nbis zum 31.12.2026 an Sie persönlich zurück",
                ObligationStatus.CONFIRMED, null, null, false, null, null, null);
        String ics = CounterpartCalendar.of(List.of(o), List.of(), LocalDate.of(2026, 12, 1), java.time.Instant.EPOCH);
        assertTrue(ics.contains("DTSTART;VALUE=DATE:20261231\r\nDTEND;VALUE=DATE:20270101\r\n"));
        assertTrue(ics.lines().allMatch(l -> l.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 75));
        String unfolded = ics.replace("\r\n ", "");
        assertTrue(unfolded.contains("SUMMARY:Müller\\; Söhne: Kaution überweisen"), unfolded);
        assertTrue(unfolded.contains("Wir überweisen\\,\\nbis zum"), unfolded);
    }

    @Test
    void sentencesWithADeadlineAreFoundWithoutTheModel() {
        String text = """
                Guten Tag,

                wir haben am 02.03.2026 gemessen. Für den Ausfall vom 06.02. bis 20.02.2026 schreiben wir 19,95 EUR gut. \
                Der Betrag wird Ihnen bis Ende Juni überwiesen. Das Geld ist bis zum 15.09. auf deinem Konto.
                - accounts will pay the full 2,856 by Friday
                - nothing else

                We will transfer EUR 1,420.00 by the end of May to the account.
                Bitte antworten Sie bis Mittwoch, 22. April.
                """;
        List<String> found = DeadlineSentences.in(text, LETTER).stream().map(f -> f.due().date() + " " + f.sentence().substring(0, 12)).toList();
        assertEquals(List.of("2026-06-30 Der Betrag w", "2026-09-15 Das Geld ist", "2026-04-17 - accounts w",
                "2026-05-31 We will tran", "2026-04-22 Bitte antwor"), found);
        assertEquals(List.of(), DeadlineSentences.in(text, null));
    }

    @Test
    void aQuoteWithABrokenNumberStillMatches() {
        assertEquals("paid by 17 June 2026", found("It is paid by 17 June 2026.", "paid by 17 June 2 026."));
    }

    @Test
    void customerNumbersDoNotIdentifyAMatter() {
        assertFalse(FileNumbers.namesAMatter("Kundennummer: 70338112", "70338112"));
        assertFalse(FileNumbers.namesAMatter("Customer no. 70338112, IBAN DE12", "70338112"));
        assertTrue(FileNumbers.namesAMatter("Rechnung im August 70338112", "70338112"));
        assertTrue(FileNumbers.namesAMatter("Kundennummer 70338112\nRechnung 70338112-5", "70338112"));
        assertFalse(FileNumbers.namesAMatter("nichts", "70338112"));
    }

    @Test
    void datesThatBindNobodyAreNoDeadlines() {
        String text = """
                From: Shop <a@shop.example>
                Date: 2026-04-10T10:00:00Z
                Subject: Nur bis zum 31. Mai

                Die Preise gelten bis 24.04.2026, danach steigen sie. Im Sommer sind wir vom 11. bis 25. Juli in Dänemark.
                Unser Büro bleibt vom 24.12.2026 bis 06.01.2027 geschlossen. The invoice fell due on 2 April.

                You have the right to withdraw from this contract within 14 days without giving any reason.
                """;
        assertEquals(List.of(), DeadlineSentences.in(text, LETTER));
    }

    @Test
    void numbersWithALabelAreFoundWithoutTheModel() {
        assertEquals(List.of("GC-90455", "R-2026/17"), FileNumbers.labelled("""
                Kundennummer: 70338112
                Vertrag: GartenCube LTE, Nr. GC-90455 (beendet)
                Ihre Rechnung vom 03.04.2026, R-2026/17
                Ihr Auftrag vom 3. Mai
                """));
    }
}
