package dev.rabauer.quanta.backend.extraction;

import java.time.Duration;

/**
 * Outcome of one extraction run.
 *
 * @param extracted  files (re-)extracted with a written output
 * @param unchanged  files that needed no work
 * @param renamed    files recognised as moved (same hash) without re-extraction
 * @param failed     files recorded as FAILED
 * @param conflicts  files flagged CONFLICT (source changed, output edited by hand)
 * @param skipped    unsupported or oversize files
 * @param deleted    rows (and outputs) removed because the source vanished
 * @param orphans    orphan output files removed
 * @param postponed files left for the next run because the vision model was unavailable
 * @param error      set if the run aborted early
 * @param deletionsSkipped true if the deletion safety guard tripped and no deletions were made
 */
public record RunSummary(int extracted, int unchanged, int renamed, int failed, int conflicts, int skipped,
                         int deleted, int orphans, int postponed, Duration duration, String error,
                         boolean deletionsSkipped) {

    /** True if anything may have changed that a following indexing stage should pick up. */
    public boolean hasChanges() {
        return extracted > 0 || renamed > 0 || conflicts > 0 || deleted > 0;
    }
}
