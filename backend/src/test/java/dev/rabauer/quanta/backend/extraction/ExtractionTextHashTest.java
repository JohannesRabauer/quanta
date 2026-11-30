package dev.rabauer.quanta.backend.extraction;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExtractionTextHashTest {

    @Test
    void backfillNeededOnlyForTextWithoutHash() {
        Extraction e = new Extraction();
        assertFalse(ExtractionService.needsTextHashBackfill(e));
        e.text = "hello";
        assertTrue(ExtractionService.needsTextHashBackfill(e));
        e.textSha256 = ExtractionRepository.textHash(e.text);
        assertFalse(ExtractionService.needsTextHashBackfill(e));
    }

    @Test
    void textHashIsStableAndNullSafe() {
        assertNull(ExtractionRepository.textHash(null));
        assertNotNull(ExtractionRepository.textHash(""));
        assertEquals(ExtractionRepository.textHash("a"), ExtractionRepository.textHash("a"));
    }
}
