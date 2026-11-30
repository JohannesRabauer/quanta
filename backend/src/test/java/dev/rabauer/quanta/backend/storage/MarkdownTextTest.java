package dev.rabauer.quanta.backend.storage;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class MarkdownTextTest {

    @Test
    void stripsHeadingsRulesEmphasisAndPageMarkers() {
        String markdown = """
                <!-- page 2 -->
                ### Class C: Folklore
                ---
                ## <mark>BIGFOOT</mark> / SASQUATCH
                ### *Gigantopithecus americanus* (proposed)
                **Class**: A (Plausible)""";

        assertEquals("Class C: Folklore <mark>BIGFOOT</mark> / SASQUATCH Gigantopithecus americanus (proposed) "
                + "Class: A (Plausible)", MarkdownText.toPlainText(markdown));
    }

    @Test
    void stripsListMarkersTablesQuotesAndBoxLines() {
        String markdown = """
                ═══════════════
                > quoted
                - Smart home
                * Weather sync
                1. First
                | Length | 1,240 m |
                |--------|---------|
                Phone 1-800-837-8422, `code`""";

        assertEquals("quoted Smart home Weather sync First Length 1,240 m Phone 1-800-837-8422, code",
                MarkdownText.toPlainText(markdown));
    }

    @Test
    void keepsPlainTextAndArithmetic() {
        assertEquals("C# and 5 * 3 = 15, see #12", MarkdownText.toPlainText("C# and 5 * 3 = 15, see #12"));
        assertNull(MarkdownText.toPlainText(null));
    }
}
