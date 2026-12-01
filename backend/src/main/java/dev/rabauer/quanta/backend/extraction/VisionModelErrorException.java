package dev.rabauer.quanta.backend.extraction;

/**
 * The vision model service is reachable but failed on this particular page (e.g. Ollama's "prediction aborted,
 * token repeat limit reached" when the model loops on a scan). A file-level failure: the file is recorded as
 * FAILED, other files are unaffected and the run continues. Only many such failures in a row are treated as a
 * sign of a broken service (see {@code quanta.extraction.vision-max-consecutive-failures}).
 */
public class VisionModelErrorException extends RuntimeException {

    public VisionModelErrorException(String message, Throwable cause) {
        super(message, cause);
    }

    @Override
    public String toString() {
        return getMessage(); // stored as the file's error text
    }
}
