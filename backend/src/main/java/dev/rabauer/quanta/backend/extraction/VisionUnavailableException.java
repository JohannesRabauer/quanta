package dev.rabauer.quanta.backend.extraction;

/**
 * The vision model service is not usable right now (model not pulled, service down, unreachable, overloaded).
 * Not the fault of the file, so the file must not be marked FAILED; it is retried on the next run.
 */
public class VisionUnavailableException extends RuntimeException {

    public VisionUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
