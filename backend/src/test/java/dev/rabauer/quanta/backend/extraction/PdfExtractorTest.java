package dev.rabauer.quanta.backend.extraction;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PdfExtractorTest {

    @TempDir
    Path tmp;

    @Test
    void textLayerHeuristicCountsLettersAndDigitsOnly() {
        assertFalse(PdfExtractor.hasUsableTextLayer(null, 50));
        assertFalse(PdfExtractor.hasUsableTextLayer("", 50));
        assertFalse(PdfExtractor.hasUsableTextLayer("   \n\n . . . - - - ".repeat(20), 50));
        assertFalse(PdfExtractor.hasUsableTextLayer("a".repeat(49), 50));
        assertTrue(PdfExtractor.hasUsableTextLayer("a".repeat(50), 50));
        assertTrue(PdfExtractor.hasUsableTextLayer("Rechnung Nr. 2024-0815 über 1.234,56 EUR, zahlbar innerhalb 14 Tagen", 50));
    }

    @Test
    void usesTextLayerWhereUsableAndVisionOtherwise() throws Exception {
        Path pdf = tmp.resolve("mixed.pdf");
        try (PDDocument doc = new PDDocument()) {
            addPage(doc, "Dies ist ein ausreichend langer Text auf der ersten Seite des Dokuments, 12345.");
            addPage(doc, null);
            doc.save(pdf.toFile());
        }
        PdfExtractor extractor = extractor(new VisionResult("Gescannter Text", false));

        ExtractedDocument result = extractor.extract(pdf);

        assertEquals(ExtractionMethod.MIXED, result.method());
        assertEquals("m", result.model());
        assertEquals(2, result.pages().size());
        assertTrue(result.pages().get(0).contains("ausreichend langer Text"));
        assertEquals("Gescannter Text", result.pages().get(1));
        assertTrue(result.body().startsWith("<!-- page 1 -->\nDies ist"));
        assertTrue(result.body().contains("<!-- page 2 -->\nGescannter Text\n"));
        verify(extractor.vision, times(1)).recognize(any());
    }

    @Test
    void pureTextPdfNeverCallsVision() throws Exception {
        Path pdf = tmp.resolve("text.pdf");
        try (PDDocument doc = new PDDocument()) {
            addPage(doc, "Dies ist ein ausreichend langer Text auf der einzigen Seite des Dokuments, 12345.");
            doc.save(pdf.toFile());
        }
        PdfExtractor extractor = extractor(new VisionResult("x", false));

        ExtractedDocument result = extractor.extract(pdf);

        assertEquals(ExtractionMethod.PDF_TEXT, result.method());
        assertNull(result.model());
        assertFalse(result.body().contains("<!-- page"));
        verify(extractor.vision, never()).recognize(any());
    }

    @Test
    void scannedPdfWithoutTextIsPlainVision() throws Exception {
        Path pdf = tmp.resolve("scan.pdf");
        try (PDDocument doc = new PDDocument()) {
            addPage(doc, null);
            doc.save(pdf.toFile());
        }

        ExtractedDocument result = extractor(new VisionResult("Text", false)).extract(pdf);
        assertEquals(ExtractionMethod.VISION, result.method());

        ExtractedDocument photo = extractor(new VisionResult("Ein Foto.", true)).extract(pdf);
        assertEquals(ExtractionMethod.IMAGE_DESCRIPTION, photo.method());
    }

    @Test
    void passwordProtectedPdfIsOpenedWithAConfiguredPassword() throws Exception {
        Path pdf = tmp.resolve("secret.pdf");
        try (PDDocument doc = new PDDocument()) {
            addPage(doc, "Vertraulicher Befund mit ausreichend langem Text auf der einzigen Seite, 12345.");
            var policy = new org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy(
                    "owner-pw", "user-pw", new org.apache.pdfbox.pdmodel.encryption.AccessPermission());
            policy.setEncryptionKeyLength(128);
            doc.protect(policy);
            doc.save(pdf.toFile());
        }
        PdfExtractor extractor = extractor(new VisionResult("x", false));

        // no / wrong passwords: still fails with the PDFBox error
        assertThrows(org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException.class, () -> extractor.extract(pdf));
        when(extractor.config.pdfPasswords()).thenReturn(java.util.Optional.of(java.util.List.of("nope", "also-no")));
        assertThrows(org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException.class, () -> extractor.extract(pdf));

        when(extractor.config.pdfPasswords()).thenReturn(java.util.Optional.of(java.util.List.of("nope", "user-pw")));
        ExtractedDocument result = extractor.extract(pdf);
        assertEquals(ExtractionMethod.PDF_TEXT, result.method());
        assertTrue(result.body().contains("Vertraulicher Befund"));
    }

    private PdfExtractor extractor(VisionResult answer) throws IOException {
        PdfExtractor extractor = new PdfExtractor();
        extractor.vision = mock(VisionOcrService.class);
        when(extractor.vision.recognize(any(BufferedImage.class))).thenReturn(answer);
        when(extractor.vision.modelName()).thenReturn("m");
        ExtractionConfig config = mock(ExtractionConfig.class);
        when(config.pdfMinTextChars()).thenReturn(50);
        when(config.pdfRenderDpi()).thenReturn(50);
        when(config.maxImageEdge()).thenReturn(400);
        extractor.config = config;
        return extractor;
    }

    private static void addPage(PDDocument doc, String text) throws IOException {
        PDPage page = new PDPage();
        doc.addPage(page);
        if (text == null) {
            return;
        }
        try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
            content.beginText();
            content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 10);
            content.newLineAtOffset(20, 700);
            content.showText(text);
            content.endText();
        }
    }
}
