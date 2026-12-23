package io.github.leonardccna.ledger;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LedgerTest {
    private static final Currency KES = Currency.getInstance("KES");
    private static final LocalDate DEC_1 = LocalDate.of(2026, 12, 1);

    private Ledger ledger;

    @BeforeEach
    void chart() {
        ledger = Ledger.inMemory();
        open("cash", AccountType.ASSET, false);
        open("bank", AccountType.ASSET, true);
        open("loan", AccountType.LIABILITY, true);
        open("capital", AccountType.EQUITY, true);
        open("sales", AccountType.INCOME, true);
        open("rent", AccountType.EXPENSE, true);
    }

    private void open(String code, AccountType type, boolean overdraw) {
        ledger.open(new Account(code, code, type, KES, overdraw));
    }

    private static Money kes(String s) {
        return Money.parse(s, KES);
    }

    private static LocalDate day(int d) {
        return DEC_1.plusDays(d - 1L);
    }

    private Entry move(int day, String from, String to, String amount) {
        return ledger.transfer("", day(day), "move", from, to, kes(amount));
    }

    private static void refused(String because, org.junit.jupiter.api.function.Executable what) {
        String message = assertThrows(LedgerException.class, what).getMessage();
        assertTrue(message.contains(because), message);
    }

    @Test
    void balancesGrowOnEachAccountsOwnSide() {
        move(1, "capital", "cash", "1000");
        move(2, "sales", "cash", "300");
        move(3, "cash", "rent", "200.50");
        assertAll(
                () -> assertEquals(kes("1099.50"), ledger.balance("cash")),
                () -> assertEquals(kes("1000"), ledger.balance("capital")),
                () -> assertEquals(kes("300"), ledger.balance("sales")),
                () -> assertEquals(kes("200.50"), ledger.balance("rent")),
                () -> assertEquals(kes("1300"), ledger.balance("cash", day(2))),
                () -> assertEquals(kes("0"), ledger.balance("cash", DEC_1.minusDays(1))));
    }

    @Test
    void refusesEntriesThatBreakTheRules() {
        Money ten = kes("10");
        refused("debits are KES 10.00 and credits are KES 9.00", () -> ledger.post(DEC_1, "x", Line.debit("bank", ten), Line.credit("sales", kes("9"))));
        refused("at least two lines", () -> ledger.post(DEC_1, "x", Line.debit("bank", ten)));
        refused("no account nowhere", () -> ledger.post(DEC_1, "x", Line.debit("nowhere", ten), Line.credit("sales", ten)));
        refused("say what the entry is for", () -> ledger.post(DEC_1, " ", Line.debit("bank", ten), Line.credit("sales", ten)));
        refused("more than zero", () -> Line.debit("bank", kes("0")));
        refused("is in KES, not USD", () -> ledger.post(DEC_1, "x", Line.debit("bank", Money.of("10", "USD")), Line.credit("sales", Money.of("10", "USD"))));
        refused("already an account cash", () -> open("cash", AccountType.ASSET, true));
        assertEquals(0, ledger.entries().size());
    }

    @Test
    void cashCanNotGoBelowZeroOnAnyDay() {
        move(1, "capital", "cash", "100");
        move(10, "cash", "rent", "80");
        refused("cash cash has only KES 20.00 on 2026-12-11", () -> move(11, "cash", "rent", "20.01"));
        // There's 100 on the 5th, but taking 30 then would leave the 10th short.
        refused("has only KES 20.00 on 2026-12-10", () -> move(5, "cash", "rent", "30"));
        move(5, "cash", "rent", "20");
        assertEquals(kes("0"), ledger.balance("cash"));
        move(5, "bank", "rent", "5000"); // the bank account may be overdrawn
    }

    @Test
    void sendingTheSameRequestTwiceMovesMoneyOnce() {
        Entry first = ledger.transfer("order-77", DEC_1, "Order 77", "sales", "bank", kes("50"));
        Entry again = ledger.transfer("order-77", DEC_1, "Order 77", "sales", "bank", kes("50"));
        assertSame(first, again);
        assertEquals(kes("50"), ledger.balance("bank"));
        refused("used for something else, entry 1", () -> ledger.transfer("order-77", DEC_1, "Order 77", "sales", "bank", kes("51")));
    }

    @Test
    void reversingPutsEverythingBack() {
        Entry e = move(2, "sales", "bank", "70");
        refused("can't be reversed on 2026-12-01", () -> ledger.reverse(e.number(), DEC_1, "early"));
        Entry undo = ledger.reverse(e.number(), day(3), "Entered twice");
        assertEquals(1, undo.reverses().orElseThrow());
        assertEquals(kes("0"), ledger.balance("bank"));
        assertEquals(kes("70"), ledger.balance("bank", day(2)));
        refused("already reversed by entry 2", () -> ledger.reverse(1, day(4), "again"));
        refused("no entry 9", () -> ledger.reverse(9, day(4), "x"));
    }

    @Test
    void closedDaysStayClosed() {
        move(1, "sales", "bank", "70");
        ledger.closeThrough(day(31));
        refused("closed up to 2026-12-31", () -> move(31, "sales", "bank", "1"));
        refused("closed up to", () -> ledger.reverse(1, day(31), "x"));
        refused("already closed", () -> ledger.closeThrough(day(30)));
        move(32, "sales", "bank", "1");
        ledger.reverse(1, day(32), "Put right in the new month");
    }

    @Test
    void reports() {
        move(1, "capital", "bank", "1000");
        move(1, "loan", "bank", "500");
        move(5, "sales", "bank", "300");
        move(6, "bank", "rent", "120");
        move(35, "sales", "bank", "40");
        Reports.IncomeStatement december = ledger.incomeStatement(day(1), day(31), KES);
        assertEquals(kes("300"), december.totalIncome());
        assertEquals(kes("180"), december.profit());
        Reports.BalanceSheet sheet = ledger.balanceSheet(day(31), KES);
        assertEquals(kes("1680"), sheet.totalAssets());
        assertEquals(sheet.totalAssets(), sheet.totalLiabilitiesAndEquity());
        Reports.TrialBalance trial = ledger.trialBalance(day(31), KES);
        assertEquals(kes("1800"), trial.debits());
        assertEquals(trial.debits(), trial.credits());
        Reports.Statement s = ledger.statement("bank", day(5), day(31));
        assertEquals(List.of(kes("1500"), kes("1800"), kes("1680"), kes("1680")),
                List.of(s.opening(), s.movements().get(0).balance(), s.movements().get(1).balance(), s.closing()));
    }

    @Test
    void currenciesAreReportedApart() {
        ledger.open(new Account("usd", "Dollar account", AccountType.ASSET, Currency.getInstance("USD"), false));
        ledger.open(new Account("usd-capital", "Capital in dollars", AccountType.EQUITY, Currency.getInstance("USD"), false));
        ledger.transfer("", DEC_1, "Start", "usd-capital", "usd", Money.of("9", "USD"));
        move(1, "capital", "bank", "1000");
        assertEquals(kes("1000"), ledger.trialBalance(DEC_1, KES).debits());
        refused("is in USD, not KES", () -> move(1, "usd", "bank", "5"));
    }

    /** Whatever is posted, in whatever order, the books balance on every day. */
    @Test
    void randomBusinessAlwaysBalances() {
        long seed = System.nanoTime();
        Random r = new Random(seed);
        List<String> codes = ledger.accounts().stream().map(Account::code).toList();
        int posted = 0;
        for (int i = 0; i < 3000; i++) {
            String from = codes.get(r.nextInt(codes.size()));
            String to = codes.get(r.nextInt(codes.size()));
            try {
                if (i % 7 == 0 && posted > 0) {
                    ledger.reverse(1 + r.nextInt(posted), day(1 + r.nextInt(60)), "undo");
                } else {
                    ledger.transfer("", day(1 + r.nextInt(60)), "random", from, to, new Money(1 + r.nextInt(100_000), KES));
                }
                posted++;
            } catch (LedgerException e) {
                // some break a rule, which is part of the test
            }
        }
        assertEquals(posted, ledger.entries().size(), "seed " + seed);
        for (int d = 0; d <= 61; d++) {
            Reports.TrialBalance t = ledger.trialBalance(day(d), KES);
            Reports.BalanceSheet b = ledger.balanceSheet(day(d), KES);
            assertEquals(t.debits(), t.credits(), "seed " + seed);
            assertEquals(b.totalAssets(), b.totalLiabilitiesAndEquity(), "seed " + seed);
            assertTrue(!ledger.balance("cash", day(d)).isNegative(), "cash went below zero, seed " + seed);
        }
    }

    @Test
    void manyThreadsAtOnce() throws Exception {
        move(1, "capital", "cash", "100");
        List<Callable<Boolean>> jobs = new ArrayList<>();
        for (int i = 0; i < 400; i++) {
            String key = "job-" + i / 2; // each request is sent twice
            jobs.add(() -> {
                try {
                    ledger.transfer(key, DEC_1, "Pay", "cash", "rent", kes("1"));
                    return true;
                } catch (LedgerException e) {
                    return false;
                }
            });
        }
        int paid = 0;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Future<Boolean> f : pool.invokeAll(jobs)) {
                paid += f.get() ? 1 : 0;
            }
        }
        assertEquals(kes("0"), ledger.balance("cash"));
        assertEquals(kes("100"), ledger.balance("rent"));
        assertEquals(101, ledger.entries().size());
        assertEquals(200, paid, "both copies of each paid request hear that it was paid");
    }
}
