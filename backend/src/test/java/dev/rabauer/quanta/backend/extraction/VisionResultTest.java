package dev.rabauer.quanta.backend.extraction;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VisionResultTest {

    @Test
    void plainTranscriptionIsKept() {
        VisionResult r = VisionResult.parse("  # Rechnung\n\n| a | b |\n|---|---|\n| 1 | [?] |\n ");
        assertFalse(r.noText());
        assertEquals("# Rechnung\n\n| a | b |\n|---|---|\n| 1 | [?] |", r.text());
    }

    @Test
    void noTextMarkerGivesDescription() {
        VisionResult r = VisionResult.parse("NO_TEXT: Ein Urlaubsfoto von einem Strand bei Sonnenuntergang.");
        assertTrue(r.noText());
        assertEquals("Ein Urlaubsfoto von einem Strand bei Sonnenuntergang.", r.text());
    }

    @Test
    void noTextMarkerInsideFence() {
        VisionResult r = VisionResult.parse("```\nNO_TEXT: Ein Hund im Garten.\n```");
        assertTrue(r.noText());
        assertEquals("Ein Hund im Garten.", r.text());
    }

    @Test
    void stripsMarkdownFence() {
        VisionResult r = VisionResult.parse("```markdown\n# Titel\nText\n```");
        assertFalse(r.noText());
        assertEquals("# Titel\nText", r.text());
    }

    @Test
    void stripsPreambleAndFence() {
        VisionResult r = VisionResult.parse("Here is the transcription of the image:\n\n```md\nHallo Welt\n```\n");
        assertEquals("Hallo Welt", r.text());
    }

    @Test
    void stripsPreambleWithoutFence() {
        assertEquals("Hallo Welt", VisionResult.parse("Hier ist der Text:\nHallo Welt").text());
    }

    @Test
    void stripsThinkBlocks() {
        VisionResult r = VisionResult.parse("<think>hmm\nlet me see</think>\nEchter Text");
        assertEquals("Echter Text", r.text());
    }

    @Test
    void doesNotTouchTextContainingNoTextLaterOrColonLines() {
        VisionResult r = VisionResult.parse("Betrag: 12,00 EUR\nNO_TEXT bla");
        assertFalse(r.noText());
        assertEquals("Betrag: 12,00 EUR\nNO_TEXT bla", r.text());
    }

    @Test
    void nullBecomesEmpty() {
        assertEquals("", VisionResult.parse(null).text());
    }
}
