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
        assertEquals(mirror.toAbsolutePath().normalize(), locator.outputBase());
    }

    @Test
    void sidecarLivesNextToOriginal() {
        Path root = tmp.resolve("docs");
        OutputLocator locator = new OutputLocator(root, OutputMode.SIDECAR, null);
        Path source = root.resolve("a/b.jpeg");

        Path output = locator.outputFor(source);

        assertEquals(root.resolve("a/b.jpeg.quanta.txt").toAbsolutePath().normalize(), output);
        assertEquals(source.toAbsolutePath().normalize(), locator.sourceFor(output));
        assertEquals(root.toAbsolutePath().normalize(), locator.outputBase());
        assertNull(locator.mirrorRoot());
    }

    @Test
    void mirrorModeRequiresMirrorPath() {
        assertThrows(IllegalArgumentException.class, () -> new OutputLocator(tmp, OutputMode.MIRROR, null));
    }
}
