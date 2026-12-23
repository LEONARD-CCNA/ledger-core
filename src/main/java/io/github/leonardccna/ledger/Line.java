package io.github.leonardccna.ledger;

import java.util.Objects;

/** One line of an entry: an amount on one side of one account. */
public record Line(String account, Side side, Money amount) {

    public Line {
        Objects.requireNonNull(account, "account");
        Objects.requireNonNull(side, "side");
        if (!amount.isPositive()) {
            throw new LedgerException("the amount for " + account + " must be more than zero; to take money out, use the other side");
        }
    }

    public static Line debit(String account, Money amount) {
        return new Line(account, Side.DEBIT, amount);
    }

    public static Line credit(String account, Money amount) {
        return new Line(account, Side.CREDIT, amount);
    }

    /** The effect on "debits minus credits". */
    long signed() {
        return side == Side.DEBIT ? amount.minor() : -amount.minor();
    }

    Line reversed() {
        return new Line(account, side.other(), amount);
    }
}
