package dev.rabauer.quanta.backend.extraction;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExtractionDeletionGuardTest {

    @Test
    void noTrackedRowsNeverTrips() {
        assertFalse(ExtractionService.shouldSkipDeletions(0, 0, 0, 0.5));
    }

    @Test
    void emptyWalkWithTrackedRowsTrips() {
        assertTrue(ExtractionService.shouldSkipDeletions(3, 3, 0, 0.5));
        assertTrue(ExtractionService.shouldSkipDeletions(100, 100, 0, 1.0));
    }

    @Test
    void smallFolderMayStillDeleteMostFiles() {
        assertFalse(ExtractionService.shouldSkipDeletions(4, 3, 1, 0.5));
        assertFalse(ExtractionService.shouldSkipDeletions(20, 10, 10, 0.1));
    }

    @Test
    void largeShareOfVanishedSourcesTrips() {
        assertTrue(ExtractionService.shouldSkipDeletions(100, 60, 40, 0.5));
        assertTrue(ExtractionService.shouldSkipDeletions(20, 11, 9, 0.5));
    }

    @Test
    void ratioAtOrBelowLimitAllowsDeletion() {
        assertFalse(ExtractionService.shouldSkipDeletions(100, 50, 50, 0.5));
        assertFalse(ExtractionService.shouldSkipDeletions(100, 90, 10, 1.0));
    }
}
