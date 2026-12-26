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
}
