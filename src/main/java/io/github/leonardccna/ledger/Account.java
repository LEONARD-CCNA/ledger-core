package io.github.leonardccna.ledger;

import java.util.Currency;

/**
 * An account in the chart of accounts.
 *
 * @param mayOverdraw whether the balance may go below zero. A cash box can't hold less than nothing.
 */
public record Account(String code, String name, AccountType type, Currency currency, boolean mayOverdraw) {

    public Account {
        if (!code.matches("[A-Za-z0-9][A-Za-z0-9.-]{0,29}")) {
            throw new LedgerException("\"" + code + "\" can't be an account code; use up to 30 letters, digits, dots and dashes");
        }
        if (name.isBlank()) {
            throw new LedgerException("account " + code + " needs a name");
        }
        name = name.strip();
    }

    /** Turns "debits minus credits" into a balance: positive when it's on the account's usual side. */
    Money balance(long debitsMinusCredits) {
        Money m = new Money(debitsMinusCredits, currency);
        return type.normal() == Side.DEBIT ? m : m.negated();
    }
}
