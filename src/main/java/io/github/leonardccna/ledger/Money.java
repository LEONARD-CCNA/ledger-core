package io.github.leonardccna.ledger;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.Objects;

/**
 * An exact amount, held as a whole number of the currency's smallest unit: KES 12.50 is 1250 cents.
 * Sums that don't fit in 64 bits are an error, never a wrong number.
 */
public record Money(long minor, Currency currency) implements Comparable<Money> {

    public Money {
        Objects.requireNonNull(currency, "currency");
    }

    public static Money zero(Currency currency) {
        return new Money(0, currency);
    }

    /** Reads "1,250.50". More decimal places than the currency has is an error, not a rounding. */
    public static Money parse(String text, Currency currency) {
        String plain = text.strip();
        if (!plain.matches("-?(\\d+|\\d{1,3}(,\\d{3})+)(\\.\\d+)?")) {
            throw new LedgerException("\"" + text + "\" is not an amount; write it like 1250.50");
        }
        BigDecimal value = new BigDecimal(plain.replace(",", ""));
        int places = currency.getDefaultFractionDigits();
        try {
            return new Money(value.movePointRight(places).longValueExact(), currency);
        } catch (ArithmeticException e) {
            String why = value.stripTrailingZeros().scale() > places
                    ? currency + " has " + places + " decimal places" : "the amount is too large";
            throw new LedgerException("\"" + text + "\": " + why);
        }
    }

    public static Money of(String text, String currency) {
        return parse(text, Currency.getInstance(currency));
    }

    public Money plus(Money other) {
        requireSame(other);
        return exact(() -> Math.addExact(minor, other.minor));
    }

    public Money minus(Money other) {
        requireSame(other);
        return exact(() -> Math.subtractExact(minor, other.minor));
    }

    public Money negated() {
        return exact(() -> Math.negateExact(minor));
    }

    public boolean isZero() {
        return minor == 0;
    }

    public boolean isPositive() {
        return minor > 0;
    }

    public boolean isNegative() {
        return minor < 0;
    }

    private Money exact(java.util.function.LongSupplier sum) {
        try {
            return new Money(sum.getAsLong(), currency);
        } catch (ArithmeticException e) {
            throw new LedgerException("the total is too large to hold");
        }
    }

    private void requireSame(Money other) {
        if (!currency.equals(other.currency)) {
            throw new LedgerException("can't mix " + currency + " and " + other.currency);
        }
    }

    @Override
    public int compareTo(Money other) {
        requireSame(other);
        return Long.compare(minor, other.minor);
    }

    /** The amount alone, with commas: 1,250.50 */
    public String amount() {
        BigDecimal v = BigDecimal.valueOf(minor, currency.getDefaultFractionDigits());
        return String.format(java.util.Locale.ROOT, "%,." + currency.getDefaultFractionDigits() + "f", v);
    }

    @Override
    public String toString() {
        return currency + " " + amount();
    }
}
