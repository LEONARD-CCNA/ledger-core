package io.github.leonardccna.ledger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class MoneyTest {
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"1250.5|KES|125050|1,250.50", "1,250|KES|125000|1,250.00", "-0.05|KES|-5|-0.05", "500|JPY|500|500", "1.234|KWD|1234|1.234", "2.500|KES|250|2.50"})
    void readsAndPrints(String text, String currency, long minor, String printed) {
        Money m = Money.of(text, currency);
        assertEquals(minor, m.minor());
        assertEquals(printed, m.amount());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "abc", "1,25", "1.", ".5", "1.005", "1e5", "12,34,567", "99999999999999999999", "+5"})
    void refuses(String text) {
        assertThrows(LedgerException.class, () -> Money.of(text, "KES"));
    }

    @Test
    void neverOverflowsOrMixesCurrencies() {
        Money most = new Money(Long.MAX_VALUE, Money.of("1", "KES").currency());
        assertThrows(LedgerException.class, () -> most.plus(Money.of("0.01", "KES")));
        assertThrows(LedgerException.class, () -> Money.of("1", "KES").plus(Money.of("1", "USD")));
        assertThrows(LedgerException.class, () -> new Money(Long.MIN_VALUE, most.currency()).negated());
    }
}
