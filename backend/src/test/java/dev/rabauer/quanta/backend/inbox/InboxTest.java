package dev.rabauer.quanta.backend.inbox;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InboxTest {

    @TempDir
    Path dir;

    private Inbox inbox() {
        Inbox inbox = new Inbox();
        inbox.path = Optional.of(dir.toString());
        return inbox;
    }

    @Test
    void fileNamesAreSafeOnEverySystem() {
        assertEquals("etc passwd", Inbox.safeName("../../etc/passwd", "x"));
        assertEquals("AW Rechnung 5 7", Inbox.safeName("AW: Rechnung\r\n5/7?", "x"));
        assertEquals("x", Inbox.safeName(" ... ", "x"));
        assertEquals("x", Inbox.safeName(null, "x"));
        assertTrue(Inbox.safeName("ä".repeat(500), "x").length() <= 80);
    }

    @Test
    void neverOverwritesAndLeavesNothingBehind() throws Exception {
        Path first = inbox().saveAsNew("added", "brief.jpg", new ByteArrayInputStream(new byte[]{1}), 10);
        Path second = inbox().saveAsNew("added", "brief.jpg", new ByteArrayInputStream(new byte[]{2}), 10);
        assertEquals("brief.jpg", first.getFileName().toString());
        assertEquals("brief (2).jpg", second.getFileName().toString());
        assertEquals(1, Files.readAllBytes(first)[0]);
        assertThrows(Inbox.FileTooLargeException.class,
                () -> inbox().saveAsNew("added", "gross.jpg", new ByteArrayInputStream(new byte[11]), 10));
        assertThrows(IllegalArgumentException.class, () -> inbox().save("added", "../../x.jpg", out -> { }, null));
        try (var files = Files.list(dir.resolve("added"))) {
            assertEquals(2, files.count());
        }
    }
}
