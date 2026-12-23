package io.github.leonardccna.ledger;

/** The two sides of every entry. */
public enum Side {
    DEBIT,
    CREDIT;

    public Side other() {
        return this == DEBIT ? CREDIT : DEBIT;
    }
}
