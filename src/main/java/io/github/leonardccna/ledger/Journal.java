package io.github.leonardccna.ledger;

import java.time.LocalDate;
import java.util.List;

/** Where a ledger keeps what has happened, in order. */
public interface Journal extends AutoCloseable {

    /** One thing that happened. */
    sealed interface Event {
        record Opened(Account account) implements Event {}

        record Posted(Entry entry) implements Event {}

        record Closed(LocalDate through) implements Event {}
    }

    /** Everything recorded so far, oldest first. */
    List<Event> read();

    /** Records an event. When this returns, the event is safely stored. */
    void append(Event event);

    @Override
    void close();

    /** A journal that is gone when the program ends, for tests and trying things out. */
    static Journal inMemory() {
        return new Journal() {
            private final List<Event> events = new java.util.ArrayList<>();

            @Override
            public List<Event> read() {
                return List.copyOf(events);
            }

            @Override
            public void append(Event event) {
                events.add(event);
            }

            @Override
            public void close() {}
        };
    }
}
