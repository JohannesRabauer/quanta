package dev.rabauer.quanta.backend.counterpart;

/** Life of a contract on the radar. The model only ever creates SUGGESTED ones; everything else is the user's decision. */
public enum ContractStatus {
    SUGGESTED, CONFIRMED, CANCELLED, DISMISSED
}
