package dev.rabauer.quanta.backend.services;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TextExtractorServiceTest {

    @TempDir
    Path tmp;

    private final TextExtractorService service = new TextExtractorService();

    private String extract(String name, String content) throws IOException {
        return service.extractFromFile(Files.writeString(tmp.resolve(name), content, StandardCharsets.UTF_8));
    }

    @Test
    void emailKeepsSenderRecipientDateAndSubject() throws Exception {
        String text = extract("mail.eml", """
                From: Hausverwaltung Lindner <kontakt@lindner.example>
                To: Mara Vogt <mara@vogt.example>
                Cc: Jonas Vogt <jonas@vogt.example>
                Date: Tue, 03 Mar 2026 09:15:00 +0100
                Subject: =?UTF-8?Q?R=C3=BCckzahlung_Ihrer_Kaution?=
                MIME-Version: 1.0
                Content-Type: text/plain; charset=UTF-8
                Content-Transfer-Encoding: 8bit

                Wir überweisen die Kaution bis zum 31. März.
                """.replace("\n", "\r\n"));

        assertTrue(text.contains("Hausverwaltung Lindner <kontakt@lindner.example>"), text);
        assertTrue(text.contains("mara@vogt.example"), text);
        assertTrue(text.contains("jonas@vogt.example"), text);
        assertTrue(text.contains("Date: 2026-03-03"), text);
        assertTrue(text.contains("Subject: Rückzahlung Ihrer Kaution"), text);
        assertTrue(text.contains("Wir überweisen die Kaution bis zum 31. März."), text);
        assertTrue(text.indexOf("Subject:") < text.indexOf("Wir überweisen"), text);
    }

    @Test
    void emailWithoutHeadersStillExtractsTheBody() throws Exception {
        String text = extract("bare.eml", "Subject: Hallo\r\n\r\nNur Text.\r\n");

        assertTrue(text.contains("Subject: Hallo"), text);
        assertTrue(text.contains("Nur Text."), text);
        assertFalse(text.contains("null"), text);
    }

    @Test
    void otherFilesGetNoHeaderBlock() throws Exception {
        assertEquals("Nur Text.", extract("note.txt", "Nur Text.").strip());
    }
}
