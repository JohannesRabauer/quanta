package dev.rabauer.quanta.backend.resources;

import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OriginalFileResponseTest {

    @Test
    void contentType_mapsSafeTypesAndNeutralizesActiveContent() {
        assertEquals("application/pdf", OriginalFileResponse.contentType("Scan.PDF"));
        assertEquals("image/jpeg", OriginalFileResponse.contentType("photo.jpeg"));
        assertEquals(OriginalFileResponse.TEXT, OriginalFileResponse.contentType("page.html"));
        assertEquals(OriginalFileResponse.TEXT, OriginalFileResponse.contentType("logo.svg"));
        assertEquals("application/octet-stream", OriginalFileResponse.contentType("archive.zip"));
        assertEquals("application/octet-stream", OriginalFileResponse.contentType("noextension"));
    }

    @Test
    void of_servesPdfInlineWithoutSandbox_andUnknownTypesAsSandboxedDownload(@TempDir Path dir) throws Exception {
        Path pdf = Files.writeString(dir.resolve("Rechnung 2024.pdf"), "%PDF-1.4");
        Response pdfResponse = OriginalFileResponse.of(pdf);
        assertEquals("inline; filename*=UTF-8''Rechnung%202024.pdf", pdfResponse.getHeaderString("Content-Disposition"));
        assertNull(pdfResponse.getHeaderString("Content-Security-Policy"));
        assertEquals("nosniff", pdfResponse.getHeaderString("X-Content-Type-Options"));

        Path zip = Files.writeString(dir.resolve("a.zip"), "PK");
        Response zipResponse = OriginalFileResponse.of(zip);
        assertTrue(zipResponse.getHeaderString("Content-Disposition").startsWith("attachment"));
        assertTrue(zipResponse.getHeaderString("Content-Security-Policy").startsWith("sandbox"));
    }
}
