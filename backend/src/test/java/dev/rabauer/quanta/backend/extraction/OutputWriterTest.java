package dev.rabauer.quanta.backend.extraction;

import dev.rabauer.quanta.backend.extraction.OutputWriter.State;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OutputWriterTest {

    @TempDir
    Path tmp;

    private final OutputWriter writer = new OutputWriter();
    private final FrontMatter frontMatter =
            new FrontMatter("x/scan.pdf", "src-hash", "vision", "m", Instant.parse("2026-11-30T12:00:00Z"));

    @Test
    void writeCreatesParentsAndReturnsHashOfFile() throws IOException {
        Path out = tmp.resolve("deep/er/scan.pdf.quanta.txt");

        String sha = writer.write(out, frontMatter, "Text\n");

        assertEquals(Hashing.sha256(out), sha);
        assertTrue(Files.readString(out).endsWith("---\nText\n"));
        assertFalse(Files.exists(out.resolveSibling("scan.pdf.quanta.txt.tmp")));
    }

    @Test
    void absentAndUnmodified() throws IOException {
        Path out = tmp.resolve("a.txt.quanta.txt");
        assertEquals(State.ABSENT, writer.inspect(out, null).state());

        String sha = writer.write(out, frontMatter, "Text\n");

        OutputWriter.Inspection inspection = writer.inspect(out, sha);
        assertEquals(State.UNMODIFIED, inspection.state());
        assertEquals("Text\n", inspection.parsed().body());
    }

    @Test
    void manualEditIsDetectedAndEditedBodyReturned() throws IOException {
        Path out = tmp.resolve("a.txt.quanta.txt");
        String sha = writer.write(out, frontMatter, "Original\n");
        Files.writeString(out, Files.readString(out).replace("Original", "Korrigiert"), StandardCharsets.UTF_8);

        OutputWriter.Inspection inspection = writer.inspect(out, sha);

        assertEquals(State.EDITED, inspection.state());
        assertEquals("Korrigiert\n", inspection.parsed().body());
    }

    @Test
    void withoutRecordedHashTheFileIsUntracked() throws IOException {
        Path out = tmp.resolve("a.txt.quanta.txt");
        writer.write(out, frontMatter, "Text\n");
        assertEquals(State.UNTRACKED, writer.inspect(out, null).state());
    }

    @Test
    void foreignFilesAreNeverDeleted() throws IOException {
        Path foreign = tmp.resolve("notes.quanta.txt");
        Files.writeString(foreign, "my own notes, no front matter");

        assertEquals(State.FOREIGN, writer.inspect(foreign, "whatever").state());
        assertNull(writer.inspect(foreign, "whatever").parsed());
        assertFalse(writer.deleteIfOurs(foreign));
        assertTrue(Files.exists(foreign));
    }

    @Test
    void ownFilesAreDeleted() throws IOException {
        Path out = tmp.resolve("a.txt.quanta.txt");
        writer.write(out, frontMatter, "Text\n");

        assertTrue(writer.deleteIfOurs(out));
        assertFalse(Files.exists(out));
        assertFalse(writer.deleteIfOurs(out));
    }
}
