package dev.rabauer.quanta.backend.extraction;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DocumentExtractorTest {

    @TempDir
    Path tmp;

    private DocumentExtractor extractor() {
        DocumentExtractor extractor = new DocumentExtractor();
        extractor.pdfExtractor = mock(PdfExtractor.class);
        extractor.vision = mock(VisionOcrService.class);
        extractor.config = mock(ExtractionConfig.class);
        return extractor;
    }

    @Test
    void aPdfSavedAsJpgIsExtractedAsPdf() throws Exception {
        Path file = Files.write(tmp.resolve("ticket.jpg"), "%PDF-1.7\n%abc".getBytes());
        DocumentExtractor extractor = extractor();
        ExtractedDocument expected = new ExtractedDocument(List.of("Ticket"), ExtractionMethod.PDF_TEXT, null);
        when(extractor.pdfExtractor.extract(file)).thenReturn(expected);

        assertEquals(expected, extractor.extract(file, ExtractionRules.Kind.IMAGE));
    }

    @Test
    void aBrokenImageStillFails() throws Exception {
        Path file = Files.write(tmp.resolve("broken.jpg"), "not an image".getBytes());
        DocumentExtractor extractor = extractor();

        assertThrows(IOException.class, () -> extractor.extract(file, ExtractionRules.Kind.IMAGE));
        verify(extractor.pdfExtractor, never()).extract(any());
    }

    @Test
    void zipFilesAreListedNotUnpacked() throws Exception {
        DocumentExtractor extractor = extractor();
        extractor.archiveLister = mock(ArchiveLister.class);
        Path zip = tmp.resolve("a.zip");
        ExtractedDocument listing = new ExtractedDocument(List.of("- x.txt"), ExtractionMethod.ARCHIVE_LISTING, null);
        when(extractor.archiveLister.list(zip)).thenReturn(listing);

        assertEquals(listing, extractor.extract(zip, ExtractionRules.Kind.ARCHIVE));
    }
}
