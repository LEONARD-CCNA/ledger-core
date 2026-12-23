package io.github.leonardccna.ledger;

import java.time.LocalDate;
import java.util.List;
import java.util.OptionalLong;

/**
 * A journal entry that has been posted. It never changes: a mistake is put right by a second entry.
 *
 * @param key      the caller's own reference, or empty. Posting the same key twice makes one entry.
 * @param reverses the number of the entry this one undoes
 */
public record Entry(long number, LocalDate date, String description, String key, OptionalLong reverses, List<Line> lines) {

    public Entry {
        lines = List.copyOf(lines);
    }

    /** The total of the debits, which is also the total of the credits. */
    public Money total() {
        return lines.stream().filter(l -> l.side() == Side.DEBIT).map(Line::amount).reduce(Money::plus).orElseThrow();
    }
}
