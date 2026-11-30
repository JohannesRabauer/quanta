package dev.rabauer.quanta.backend.extraction;

import dev.langchain4j.model.output.FinishReason;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class VisionOcrServiceTest {

    @Test
    void blankAnswerFailsTheFile() {
        VisionEmptyResultException e = assertThrows(VisionEmptyResultException.class,
                () -> VisionOcrService.toResult("  \n ", FinishReason.STOP));
        assertEquals("vision model returned no text", e.toString());
        assertFalse(VisionOcrService.isModelUnavailable(e));
        assertThrows(VisionEmptyResultException.class, () -> VisionOcrService.toResult(null, FinishReason.STOP));
        assertThrows(VisionEmptyResultException.class,
                () -> VisionOcrService.toResult("<think>x</think>", FinishReason.LENGTH));
    }

    @Test
    void truncatedAnswerIsKeptAndMarked() {
        VisionResult r = VisionOcrService.toResult("Seite eins", FinishReason.LENGTH);
        assertEquals("Seite eins\n[truncated]", r.text());
    }

    @Test
    void normalAnswerAndNoTextDescriptionAreFine() {
        assertEquals("Hallo", VisionOcrService.toResult("Hallo", FinishReason.STOP).text());
        VisionResult d = VisionOcrService.toResult("NO_TEXT: Ein Hund.", null);
        assertTrue(d.noText());
        assertEquals("Ein Hund.", d.text());
    }
}
