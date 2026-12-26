package dev.rabauer.quanta.backend.counterpart;

/** Life of an obligation. The model only ever creates SUGGESTED ones; everything else is the user's decision. */
public enum ObligationStatus {
    SUGGESTED, CONFIRMED, DONE, DISMISSED
}
