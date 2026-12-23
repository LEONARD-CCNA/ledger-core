package io.github.leonardccna.ledger;

/** Something the rules of the ledger don't allow. The message is written for the person who asked. */
public final class LedgerException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public LedgerException(String message) {
        super(message);
    }
}
