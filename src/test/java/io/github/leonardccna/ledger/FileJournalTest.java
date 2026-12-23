package io.github.leonardccna.ledger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Currency;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileJournalTest {
    private static final LocalDate DAY = LocalDate.of(2026, 12, 1);

    @TempDir
    Path dir;
    private Path file;

    @BeforeEach
    void fill() {
        file = dir.resolve("books.journal");
        try (Ledger l = new Ledger(FileJournal.open(file))) {
            Currency kes = Currency.getInstance("KES");
            l.open(new Account("cash", "Cash\tbox\\n \"1\"", AccountType.ASSET, kes, false));
            l.open(new Account("sales", "Mauzo ya leo", AccountType.INCOME, kes, true));
            l.transfer("k\t1", DAY, "Line one\nline two", "sales", "cash", Money.of("10", "KES"));
            l.reverse(1, DAY, "Oops");
            l.transfer("", DAY, "Again", "sales", "cash", Money.of("12.34", "KES"));
            l.closeThrough(DAY);
        }
    }

    @Test
    void everythingComesBack() {
        try (Ledger l = new Ledger(FileJournal.open(file))) {
            assertEquals("Cash\tbox\\n \"1\"", l.account("cash").name());
            assertEquals("Line one\nline two", l.entry(1).description());
            assertEquals("k\t1", l.entry(1).key());
            assertEquals(1, l.entry(2).reverses().orElseThrow());
            assertEquals(Money.of("12.34", "KES"), l.balance("cash"));
            assertEquals(DAY, l.closedThrough().orElseThrow());
            assertThrows(LedgerException.class, () -> l.reverse(1, DAY.plusDays(1), "x"), "already reversed, and it remembers");
            assertEquals(1, l.transfer("k\t1", DAY, "", "sales", "cash", Money.of("10", "KES")).number());
        }
    }

    @Test
    void anyEditIsNoticed() throws IOException {
        byte[] good = Files.readAllBytes(file);
        for (int i = 0; i < good.length - 1; i++) {
            byte[] bad = good.clone();
            bad[i] ^= 1;
            Files.write(file, bad);
            assertThrows(LedgerException.class, () -> FileJournal.open(file).close(), "byte " + i);
        }
        List<String> lines = Arrays.asList(new String(good, StandardCharsets.UTF_8).split("\n"));
        List<String> without = new java.util.ArrayList<>(lines);
        without.remove(3);
        Files.write(file, without);
        assertThrows(LedgerException.class, () -> FileJournal.open(file), "a line taken out");
        List<String> swapped = new java.util.ArrayList<>(lines);
        java.util.Collections.swap(swapped, 2, 3);
        Files.write(file, swapped);
        assertThrows(LedgerException.class, () -> FileJournal.open(file), "two lines swapped");
    }

    @Test
    void anUnfinishedLastLineIsDropped() throws IOException {
        byte[] good = Files.readAllBytes(file);
        int lastLine = new String(good, StandardCharsets.ISO_8859_1).lastIndexOf('\n', good.length - 2) + 1;
        for (int cut = lastLine; cut < good.length; cut++) {
            Files.write(file, Arrays.copyOf(good, cut));
            try (Ledger l = new Ledger(FileJournal.open(file))) {
                assertTrue(l.closedThrough().isEmpty(), "the close was the last line");
                assertEquals(3, l.entries().size());
                l.closeThrough(DAY);
            }
            assertEquals(new String(good, StandardCharsets.UTF_8), Files.readString(file), "and writing carries on from there");
        }
    }

    @Test
    void onlyOneAtATime() {
        try (FileJournal first = FileJournal.open(file)) {
            assertThrows(LedgerException.class, () -> FileJournal.open(file));
            assertEquals(64, first.fingerprint().length());
        }
    }
}
