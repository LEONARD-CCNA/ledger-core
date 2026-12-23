package io.github.leonardccna.ledger;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Currency;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.TreeMap;
import java.util.function.Predicate;

import io.github.leonardccna.ledger.Journal.Event;

/**
 * The accounts and everything that has happened to them.
 *
 * <p>These always hold, whoever calls it and from however many threads:
 * <ul>
 * <li>every entry's debits equal its credits;
 * <li>an entry is posted whole or not at all, and never changed afterwards;
 * <li>an account that may not be overdrawn never goes below zero, on any date;
 * <li>nothing is posted into a period that has been closed.
 * </ul>
 */
public final class Ledger implements AutoCloseable {
    private final Journal journal;
    private final Map<String, Account> accounts = new TreeMap<>();
    private final List<Entry> entries = new ArrayList<>();
    private final Map<String, Entry> byKey = new HashMap<>();
    private final Map<Long, Entry> reversalOf = new HashMap<>();
    /** For each account, debits minus credits on each day it moved. */
    private final Map<String, TreeMap<LocalDate, Long>> days = new HashMap<>();
    private LocalDate closedThrough = LocalDate.MIN;

    /** Opens a ledger, bringing back whatever the journal holds. */
    public Ledger(Journal journal) {
        this.journal = journal;
        for (Event e : journal.read()) {
            apply(e);
        }
    }

    public static Ledger inMemory() {
        return new Ledger(Journal.inMemory());
    }

    private void apply(Event event) {
        switch (event) {
            case Event.Opened(Account a) -> {
                accounts.put(a.code(), a);
                days.put(a.code(), new TreeMap<>());
            }
            case Event.Closed(LocalDate through) -> closedThrough = through;
            case Event.Posted(Entry e) -> {
                entries.add(e);
                if (!e.key().isEmpty()) {
                    byKey.put(e.key(), e);
                }
                e.reverses().ifPresent(n -> reversalOf.put(n, e));
                for (Line l : e.lines()) {
                    days.get(l.account()).merge(e.date(), l.signed(), Math::addExact);
                }
            }
        }
    }

    private void record(Event event) {
        journal.append(event); // first the disk, then memory, so memory never knows more than the disk
        apply(event);
    }

    // ---- accounts ----

    public synchronized Account open(Account account) {
        if (accounts.containsKey(account.code())) {
            throw new LedgerException("there's already an account " + account.code() + " (" + accounts.get(account.code()).name() + ")");
        }
        record(new Event.Opened(account));
        return account;
    }

    public synchronized Account account(String code) {
        Account a = accounts.get(code);
        if (a == null) {
            throw new LedgerException("there's no account " + code);
        }
        return a;
    }

    /** The chart of accounts, in order of code. */
    public synchronized List<Account> accounts() {
        return List.copyOf(accounts.values());
    }

    // ---- posting ----

    public Entry post(LocalDate date, String description, Line... lines) {
        return post("", date, description, List.of(lines));
    }

    /**
     * Posts an entry. If {@code key} isn't empty and an entry with that key is already there, that one is
     * returned and nothing is added. So after a lost connection, a caller can safely send the same request again.
     */
    public synchronized Entry post(String key, LocalDate date, String description, List<Line> lines) {
        Optional<Entry> before = repeated(key, date, lines);
        return before.isPresent() ? before.get() : add(key, date, description, OptionalLong.empty(), lines);
    }

    /** Moves money: credits {@code from} and debits {@code to}. */
    public Entry transfer(String key, LocalDate date, String description, String from, String to, Money amount) {
        return post(key, date, description, List.of(Line.debit(to, amount), Line.credit(from, amount)));
    }

    /** Undoes an entry with a new one that has the sides swapped. */
    public synchronized Entry reverse(long number, LocalDate date, String reason) {
        Entry e = entry(number);
        Entry already = reversalOf.get(number);
        if (already != null) {
            throw new LedgerException("entry " + number + " was already reversed by entry " + already.number());
        }
        if (date.isBefore(e.date())) {
            throw new LedgerException("entry " + number + " is dated " + e.date() + ", so it can't be reversed on " + date);
        }
        return add("", date, reason, OptionalLong.of(number), e.lines().stream().map(Line::reversed).toList());
    }

    private Optional<Entry> repeated(String key, LocalDate date, List<Line> lines) {
        Entry before = key.isEmpty() ? null : byKey.get(key);
        if (before != null && !(before.date().equals(date) && before.lines().equals(lines))) {
            throw new LedgerException("the key \"" + key + "\" was used for something else, entry " + before.number());
        }
        return Optional.ofNullable(before);
    }

    private Entry add(String key, LocalDate date, String description, OptionalLong reverses, List<Line> lines) {
        if (description.isBlank()) {
            throw new LedgerException("say what the entry is for");
        }
        if (!date.isAfter(closedThrough)) {
            throw new LedgerException("the books are closed up to " + closedThrough + "; use a later date");
        }
        if (lines.size() < 2) {
            throw new LedgerException("an entry needs at least two lines");
        }
        Money debits = null;
        Money credits = null;
        Map<String, Long> change = new LinkedHashMap<>();
        for (Line l : lines) {
            Account a = account(l.account());
            Money m = l.amount();
            if (!a.currency().equals(m.currency())) {
                throw new LedgerException(a.code() + " " + a.name() + " is in " + a.currency() + ", not " + m.currency());
            }
            Money zero = Money.zero(m.currency());
            debits = (debits == null ? zero : debits).plus(l.side() == Side.DEBIT ? m : zero);
            credits = (credits == null ? zero : credits).plus(l.side() == Side.CREDIT ? m : zero);
            change.merge(l.account(), l.signed(), Math::addExact);
        }
        if (!debits.equals(credits)) {
            throw new LedgerException("the entry doesn't balance: debits are " + debits + " and credits are " + credits);
        }
        change.forEach((code, by) -> check(account(code), date, by));
        Entry e = new Entry(entries.size() + 1L, date, description.strip(), key, reverses, lines);
        record(new Event.Posted(e));
        return e;
    }

    /** Makes sure a change leaves no day, from its date on, with a total too large or a forbidden overdraft. */
    private void check(Account a, LocalDate date, long by) {
        long balance = signedBalance(a.code(), date);
        checkDay(a, date, balance, by);
        for (Map.Entry<LocalDate, Long> later : days.get(a.code()).tailMap(date, false).entrySet()) {
            balance += later.getValue();
            checkDay(a, later.getKey(), balance, by);
        }
    }

    private static void checkDay(Account a, LocalDate day, long balance, long by) {
        Money after;
        try {
            after = a.balance(Math.addExact(balance, by));
        } catch (ArithmeticException e) {
            throw new LedgerException("the total in " + a.code() + " would be too large");
        }
        // An account that's already overdrawn may still be paid back a little at a time.
        if (!a.mayOverdraw() && after.isNegative() && after.compareTo(a.balance(balance)) < 0) {
            throw new LedgerException(a.code() + " " + a.name() + " has only " + a.balance(balance) + " on " + day);
        }
    }

    /** Locks every date up to and including this one. */
    public synchronized void closeThrough(LocalDate date) {
        if (!date.isAfter(closedThrough)) {
            throw new LedgerException("the books are already closed up to " + closedThrough);
        }
        record(new Event.Closed(date));
    }

    public synchronized Optional<LocalDate> closedThrough() {
        return closedThrough.equals(LocalDate.MIN) ? Optional.empty() : Optional.of(closedThrough);
    }

    // ---- looking things up ----

    public synchronized Entry entry(long number) {
        if (number < 1 || number > entries.size()) {
            throw new LedgerException("there's no entry " + number);
        }
        return entries.get((int) number - 1);
    }

    public synchronized List<Entry> entries() {
        return List.copyOf(entries);
    }

    private long signedBalance(String code, LocalDate asOf) {
        long sum = 0;
        for (long v : days.get(code).headMap(asOf, true).values()) {
            sum += v;
        }
        return sum;
    }

    /** The balance at the end of a day, positive on the account's usual side. */
    public synchronized Money balance(String code, LocalDate asOf) {
        return account(code).balance(signedBalance(code, asOf));
    }

    public Money balance(String code) {
        return balance(code, LocalDate.MAX);
    }

    // ---- reports ----

    /** The currencies in use, for asking for reports: each report covers one. */
    public synchronized Collection<Currency> currencies() {
        return accounts.values().stream().map(Account::currency).distinct().toList();
    }

    private List<Account> in(Currency currency, Predicate<Account> wanted) {
        return accounts.values().stream().filter(a -> a.currency().equals(currency)).filter(wanted).toList();
    }

    private static Money total(Currency currency, List<Reports.Amount> amounts) {
        return amounts.stream().map(Reports.Amount::balance).reduce(Money.zero(currency), Money::plus);
    }

    public synchronized Reports.TrialBalance trialBalance(LocalDate asOf, Currency currency) {
        List<Reports.TrialRow> rows = new ArrayList<>();
        Money zero = Money.zero(currency);
        Money debits = zero;
        Money credits = zero;
        for (Account a : in(currency, x -> true)) {
            Money net = new Money(signedBalance(a.code(), asOf), currency);
            if (net.isZero()) {
                continue;
            }
            Reports.TrialRow row = net.isPositive() ? new Reports.TrialRow(a, net, zero) : new Reports.TrialRow(a, zero, net.negated());
            rows.add(row);
            debits = debits.plus(row.debit());
            credits = credits.plus(row.credit());
        }
        return new Reports.TrialBalance(asOf, rows, debits, credits);
    }

    private List<Reports.Amount> movement(AccountType type, LocalDate from, LocalDate to, Currency currency) {
        List<Reports.Amount> out = new ArrayList<>();
        for (Account a : in(currency, x -> x.type() == type)) {
            long sum = days.get(a.code()).subMap(from, true, to, true).values().stream().mapToLong(Long::longValue).sum();
            if (sum != 0) {
                out.add(new Reports.Amount(a, a.balance(sum)));
            }
        }
        return out;
    }

    public synchronized Reports.IncomeStatement incomeStatement(LocalDate from, LocalDate to, Currency currency) {
        if (to.isBefore(from)) {
            throw new LedgerException(to + " is before " + from);
        }
        List<Reports.Amount> income = movement(AccountType.INCOME, from, to, currency);
        List<Reports.Amount> expenses = movement(AccountType.EXPENSE, from, to, currency);
        Money in = total(currency, income);
        Money out = total(currency, expenses);
        return new Reports.IncomeStatement(from, to, income, expenses, in, out, in.minus(out));
    }

    public synchronized Reports.BalanceSheet balanceSheet(LocalDate asOf, Currency currency) {
        List<Reports.Amount> assets = movement(AccountType.ASSET, LocalDate.MIN, asOf, currency);
        List<Reports.Amount> liabilities = movement(AccountType.LIABILITY, LocalDate.MIN, asOf, currency);
        List<Reports.Amount> equity = movement(AccountType.EQUITY, LocalDate.MIN, asOf, currency);
        Money profit = incomeStatement(LocalDate.MIN, asOf, currency).profit();
        return new Reports.BalanceSheet(asOf, assets, liabilities, equity, profit, total(currency, assets),
                total(currency, liabilities).plus(total(currency, equity)).plus(profit));
    }

    public synchronized Reports.Statement statement(String code, LocalDate from, LocalDate to) {
        Account a = account(code);
        long balance = from.equals(LocalDate.MIN) ? 0 : signedBalance(code, from.minusDays(1));
        Money opening = a.balance(balance);
        List<Reports.Movement> out = new ArrayList<>();
        // Entries can be posted out of order; a statement goes by date.
        List<Entry> sorted = entries.stream().filter(e -> !e.date().isBefore(from) && !e.date().isAfter(to))
                .sorted(java.util.Comparator.comparing(Entry::date).thenComparing(Entry::number)).toList();
        for (Entry e : sorted) {
            for (Line l : e.lines()) {
                if (l.account().equals(code)) {
                    balance += l.signed();
                    out.add(new Reports.Movement(e, l.side(), l.amount(), a.balance(balance)));
                }
            }
        }
        return new Reports.Statement(a, from, to, opening, out, a.balance(balance));
    }

    @Override
    public synchronized void close() {
        journal.close();
    }
}
