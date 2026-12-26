package dev.rabauer.quanta.backend.extraction;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class OutputLocatorTest {

    @TempDir
    Path tmp;

    @Test
    void mirrorKeepsFolderStructureAndExtension() {
        Path root = tmp.resolve("docs");
        Path mirror = tmp.resolve("mirror");
        OutputLocator locator = new OutputLocator(root, OutputMode.MIRROR, mirror);
        Path source = root.resolve("invoices/2024/scan.pdf");

        Path output = locator.outputFor(source);

        assertEquals(mirror.resolve("invoices/2024/scan.pdf.quanta.txt").toAbsolutePath().normalize(), output);
        assertEquals(source.toAbsolutePath().normalize(), locator.sourceFor(output));
        assertEquals("invoices/2024/scan.pdf", locator.relativeSource(source));
        assertEquals(java.util.List.of(mirror.toAbsolutePath().normalize()), locator.outputBases());
    }

    @Test
    void sidecarLivesNextToOriginal() {
        Path root = tmp.resolve("docs");
        OutputLocator locator = new OutputLocator(root, OutputMode.SIDECAR, null);
        Path source = root.resolve("a/b.jpeg");

        Path output = locator.outputFor(source);

        assertEquals(root.resolve("a/b.jpeg.quanta.txt").toAbsolutePath().normalize(), output);
        assertEquals(source.toAbsolutePath().normalize(), locator.sourceFor(output));
        assertEquals(java.util.List.of(root.toAbsolutePath().normalize()), locator.outputBases());
        assertNull(locator.mirrorRoot());
    }

    @Test
    void mirrorModeRequiresMirrorPath() {
        assertThrows(IllegalArgumentException.class, () -> new OutputLocator(tmp, OutputMode.MIRROR, null));
    }

    @Test
    void inboxOutsideTheWatchedFolderIsMirroredUnderItsOwnPrefix(@TempDir Path tmp) {
        Path root = tmp.resolve("docs"), inbox = tmp.resolve("inbox"), mirror = tmp.resolve("text");
        OutputLocator locator = new OutputLocator(root, OutputMode.MIRROR, mirror, inbox);
        Path mail = inbox.resolve("mail/2026/a.eml");
        Path output = locator.outputFor(mail);
        assertEquals(mirror.resolve("quanta-inbox/mail/2026/a.eml.quanta.txt"), output);
        assertEquals(mail, locator.sourceFor(output));
        assertEquals("quanta-inbox/mail/2026/a.eml", locator.relativeSource(mail));
        Path document = root.resolve("b.pdf");
        assertEquals(document, locator.sourceFor(locator.outputFor(document)));
        assertEquals(java.util.List.of(root, inbox), locator.sourceRoots());
    }
}
