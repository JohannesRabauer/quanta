package dev.rabauer.quanta.backend.extraction;

import dev.rabauer.quanta.backend.extraction.ExtractionRules.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExtractionRulesTest {

    @TempDir
    Path root;

    @Test
    void classifiesByExtensionCaseInsensitive() {
        assertEquals(Kind.IMAGE, ExtractionRules.kindOf(Path.of("a/Scan.JPG")));
        assertEquals(Kind.IMAGE, ExtractionRules.kindOf(Path.of("a.tiff")));
        assertEquals(Kind.IMAGE, ExtractionRules.kindOf(Path.of("a.webp")));
        assertEquals(Kind.PDF, ExtractionRules.kindOf(Path.of("a.PDF")));
        assertEquals(Kind.TIKA, ExtractionRules.kindOf(Path.of("a.docx")));
        assertEquals(Kind.TIKA, ExtractionRules.kindOf(Path.of("a.eml")));
        assertEquals(Kind.UNSUPPORTED, ExtractionRules.kindOf(Path.of("photo.heic")));
        assertEquals(Kind.ARCHIVE, ExtractionRules.kindOf(Path.of("archive.zip")));
        assertEquals(Kind.UNSUPPORTED, ExtractionRules.kindOf(Path.of("lebenslauf.synctex.gz")));
        assertEquals(Kind.UNSUPPORTED, ExtractionRules.kindOf(Path.of("noextension")));
    }

    @Test
    void illustratorFilesAreReadAsPdfAndMoreTextFormatsAreSupported() {
        assertEquals(Kind.PDF, ExtractionRules.kindOf(Path.of("logo.AI")));
        assertEquals(Kind.TIKA, ExtractionRules.kindOf(Path.of("thesis.tex")));
        assertEquals(Kind.TIKA, ExtractionRules.kindOf(Path.of("slides.ppsx")));
        assertEquals(Kind.UNSUPPORTED, ExtractionRules.kindOf(Path.of("thesis.aux")));
        assertEquals(Kind.UNSUPPORTED, ExtractionRules.kindOf(Path.of("passwords.kdbx")));
    }

    @Test
    void filesWithoutExtensionAreRecognisedByContent() throws Exception {
        Path pdf = java.nio.file.Files.write(root.resolve("6df818c6d8c5"), "%PDF-1.4\n%abc".getBytes());
        Path jpg = java.nio.file.Files.write(root.resolve("9882a6a19205"),
                new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16, 'J', 'F', 'I', 'F', 0, 1});
        Path other = java.nio.file.Files.write(root.resolve("IndexerVolumeGuid"), new byte[]{1, 2, 3, 4, 5, 6});
        assertEquals(Kind.PDF, ExtractionRules.kindOf(pdf));
        assertEquals(Kind.IMAGE, ExtractionRules.kindOf(jpg));
        assertEquals(Kind.UNSUPPORTED, ExtractionRules.kindOf(other));
    }

    @Test
    void ignoresHiddenFilesAndOutputs() {
        assertTrue(ExtractionRules.isIgnoredFile(Path.of("x/.hidden.pdf")));
        assertTrue(ExtractionRules.isIgnoredFile(Path.of("x/scan.pdf.quanta.txt")));
        assertFalse(ExtractionRules.isIgnoredFile(Path.of("x/scan.pdf")));
        assertFalse(ExtractionRules.isIgnoredFile(Path.of("x/quanta.txt")));
    }

    @Test
    void ignoresHiddenDirectoriesAndMirrorButNotRoot() {
        Path mirror = root.resolve("mirror");
        assertTrue(ExtractionRules.isIgnoredDirectory(root.resolve(".git"), root, mirror));
        assertTrue(ExtractionRules.isIgnoredDirectory(mirror, root, mirror));
        assertFalse(ExtractionRules.isIgnoredDirectory(root.resolve("invoices"), root, mirror));
        assertFalse(ExtractionRules.isIgnoredDirectory(root, root, root));
        assertFalse(ExtractionRules.isIgnoredDirectory(root.resolve("invoices"), root, null));
    }

    @Test
    void sizeLimit() {
        assertFalse(ExtractionRules.isTooLarge(200L * 1024 * 1024, 200));
        assertTrue(ExtractionRules.isTooLarge(200L * 1024 * 1024 + 1, 200));
    }
}
