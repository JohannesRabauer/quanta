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
        assertEquals(Kind.UNSUPPORTED, ExtractionRules.kindOf(Path.of("archive.zip")));
        assertEquals(Kind.UNSUPPORTED, ExtractionRules.kindOf(Path.of("noextension")));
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
