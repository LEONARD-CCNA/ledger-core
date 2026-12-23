package io.github.leonardccna.ledger;

import java.util.Locale;

/** The five kinds of account, and the side on which each one grows. */
public enum AccountType {
    ASSET(Side.DEBIT),
    LIABILITY(Side.CREDIT),
    EQUITY(Side.CREDIT),
    INCOME(Side.CREDIT),
    EXPENSE(Side.DEBIT);

    private final Side normal;

    AccountType(Side normal) {
        this.normal = normal;
    }

    public Side normal() {
        return normal;
    }

    public static AccountType parse(String text) {
        try {
            return valueOf(text.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new LedgerException("\"" + text + "\" is not a kind of account; use asset, liability, equity, income or expense");
        }
    }
}
