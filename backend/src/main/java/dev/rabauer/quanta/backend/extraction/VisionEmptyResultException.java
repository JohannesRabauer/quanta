package dev.rabauer.quanta.backend.extraction;

/** The vision model answered with no usable text for a page: a file-level failure (not "model unavailable"). */
public class VisionEmptyResultException extends RuntimeException {

    public VisionEmptyResultException(String message) {
        super(message);
    }

    @Override
    public String toString() {
        return getMessage(); // stored as the file's error text
    }
}
