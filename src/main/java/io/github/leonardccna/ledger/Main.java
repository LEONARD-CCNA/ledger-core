package io.github.leonardccna.ledger;

import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;

/** The command line. */
public final class Main {
    private static final String USAGE = """
            Usage: ledger <file> <command>

              account <code> <kind> <currency> <name> [--overdraw]    open an account
              accounts                                                list them, with balances
              post <date> <description> <account> dr|cr <amount> ...  post an entry
              transfer <date> <description> <from> <to> <amount> [--key <reference>]
              reverse <entry> <date> <reason>                         undo an entry
              statement <account> [from] [to]                         one account's movements
              trial-balance [date]
              income [from] [to]
              balance-sheet [date]
              close <date>                                            lock everything up to a date
              verify                                                  check that nobody has edited the file
              run <script>                                            run commands from a file, one to a line

            Kinds of account: asset, liability, equity, income, expense. Dates look like 2026-12-23.
            An asset can't go below zero unless it's opened with --overdraw.""";

    private final Ledger ledger;
    private final FileJournal journal;
    private final PrintStream out;

    private Main(FileJournal journal, PrintStream out) {
        this.journal = journal;
        this.ledger = new Ledger(journal);
        this.out = out;
    }

    public static void main(String[] args) {
        PrintStream out = new PrintStream(System.out, true, StandardCharsets.UTF_8);
        System.exit(run(args, out, System.err));
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length < 2) {
            err.println(USAGE);
            return 2;
        }
        try (FileJournal journal = FileJournal.open(Path.of(args[0]))) {
            new Main(journal, out).command(List.of(args).subList(1, args.length));
            return 0;
        } catch (LedgerException e) {
            err.println(e.getMessage());
        } catch (UncheckedIOException e) {
            err.println("could not use " + args[0] + ": " + e.getCause().getMessage());
        }
        return 1;
    }

    private void command(List<String> words) {
        List<String> a = new ArrayList<>(words);
        String key = "";
        int k = a.indexOf("--key");
        if (k >= 0) {
            if (k + 1 >= a.size()) {
                throw new LedgerException("--key needs a reference after it");
            }
            key = a.remove(k + 1);
            a.remove(k);
        }
        boolean overdraw = a.remove("--overdraw");
        String name = a.removeFirst();
        int n = a.size();
        switch (name) {
            case "account" -> {
                need(n >= 4);
                String title = String.join(" ", a.subList(3, n));
                AccountType type = AccountType.parse(a.get(1));
                // You can't take out more than you have, so only assets stop at zero.
                Account x = ledger.open(new Account(a.get(0), title, type, currency(a.get(2)), overdraw || type != AccountType.ASSET));
                out.println("opened " + x.code() + " " + x.name());
            }
            case "accounts" -> {
                List<String[]> rows = new ArrayList<>();
                for (Account x : ledger.accounts()) {
                    rows.add(new String[] {x.code(), x.name(), x.type().name().toLowerCase(java.util.Locale.ROOT), x.currency().toString(), ledger.balance(x.code()).amount()});
                }
                table(rows, 4);
            }
            case "post" -> {
                need(n >= 8 && (n - 2) % 3 == 0);
                List<Line> lines = new ArrayList<>();
                for (int i = 2; i < n; i += 3) {
                    Side side = switch (a.get(i + 1)) {
                        case "dr" -> Side.DEBIT;
                        case "cr" -> Side.CREDIT;
                        default -> throw new LedgerException("expected dr or cr after " + a.get(i) + ", not " + a.get(i + 1));
                    };
                    lines.add(new Line(a.get(i), side, Money.parse(a.get(i + 2), ledger.account(a.get(i)).currency())));
                }
                posted(ledger.post(key, date(a.get(0)), a.get(1), lines));
            }
            case "transfer" -> {
                need(n == 5);
                Money amount = Money.parse(a.get(4), ledger.account(a.get(2)).currency());
                posted(ledger.transfer(key, date(a.get(0)), a.get(1), a.get(2), a.get(3), amount));
            }
            case "reverse" -> {
                need(n >= 3);
                posted(ledger.reverse(number(a.get(0)), date(a.get(1)), String.join(" ", a.subList(2, n))));
            }
            case "statement" -> {
                need(n >= 1 && n <= 3);
                statement(ledger.statement(a.get(0), n > 1 ? date(a.get(1)) : LocalDate.MIN, n > 2 ? date(a.get(2)) : LocalDate.MAX));
            }
            case "trial-balance" -> {
                need(n <= 1);
                ledger.currencies().forEach(c -> trialBalance(ledger.trialBalance(n > 0 ? date(a.get(0)) : LocalDate.MAX, c)));
            }
            case "income" -> {
                need(n <= 2);
                ledger.currencies().forEach(c ->
                        income(ledger.incomeStatement(n > 0 ? date(a.get(0)) : LocalDate.MIN, n > 1 ? date(a.get(1)) : LocalDate.MAX, c)));
            }
            case "balance-sheet" -> {
                need(n <= 1);
                ledger.currencies().forEach(c -> balanceSheet(ledger.balanceSheet(n > 0 ? date(a.get(0)) : LocalDate.MAX, c)));
            }
            case "close" -> {
                need(n == 1);
                ledger.closeThrough(date(a.get(0)));
                out.println("closed up to " + a.get(0));
            }
            case "verify" -> // opening the file has already checked every line
                    out.println("nothing has been changed: " + ledger.entries().size() + " entries, fingerprint " + journal.fingerprint().substring(0, 16));
            case "run" -> {
                need(n == 1);
                script(Path.of(a.get(0)));
            }
            default -> throw new LedgerException("unknown command " + name + "\n\n" + USAGE);
        }
    }

    private void script(Path file) {
        List<String> lines;
        try {
            lines = Files.readAllLines(file);
        } catch (IOException e) {
            throw new LedgerException("could not read " + file);
        }
        for (int i = 0; i < lines.size(); i++) {
            List<String> words = split(lines.get(i));
            if (words.isEmpty()) {
                continue;
            }
            try {
                command(words);
            } catch (LedgerException e) {
                throw new LedgerException(file + ", line " + (i + 1) + ": " + e.getMessage());
            }
        }
    }

    /** Splits a line into words. "Double quotes" keep words together, and # starts a note. */
    static List<String> split(String line) {
        List<String> out = new ArrayList<>();
        var m = java.util.regex.Pattern.compile("\"([^\"]*)\"|#.*|[^\\s\"#]+").matcher(line);
        while (m.find()) {
            if (m.group(1) != null) {
                out.add(m.group(1));
            } else if (!m.group().startsWith("#")) {
                out.add(m.group());
            }
        }
        return out;
    }

    private static void need(boolean ok) {
        if (!ok) {
            throw new LedgerException("that command needs different values\n\n" + USAGE);
        }
    }

    private static LocalDate date(String s) {
        try {
            return LocalDate.parse(s);
        } catch (DateTimeParseException e) {
            throw new LedgerException("\"" + s + "\" is not a date; write it like 2026-12-23");
        }
    }

    private static long number(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            throw new LedgerException("\"" + s + "\" is not an entry number");
        }
    }

    private static Currency currency(String s) {
        try {
            return Currency.getInstance(s.toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new LedgerException("\"" + s + "\" is not a currency code; use one like KES");
        }
    }

    private void posted(Entry e) {
        out.println("entry " + e.number() + ": " + e.total() + "  " + e.description());
    }

    /** Prints rows in columns, the last {@code numbersFrom} onwards lined up on the right. */
    private void table(List<String[]> rows, int numbersFrom) {
        if (rows.isEmpty()) {
            out.println("nothing to show");
            return;
        }
        int[] width = new int[rows.getFirst().length];
        for (String[] r : rows) {
            for (int i = 0; i < r.length; i++) {
                width[i] = Math.max(width[i], r[i].length());
            }
        }
        for (String[] r : rows) {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < r.length; i++) {
                String pad = " ".repeat(width[i] - r[i].length());
                b.append(i == 0 ? "" : "  ").append(i >= numbersFrom ? pad + r[i] : r[i] + pad);
            }
            out.println(b.toString().stripTrailing());
        }
    }

    private static String when(LocalDate from, LocalDate to) {
        String end = to.equals(LocalDate.MAX) ? "" : " to " + to;
        return from.equals(LocalDate.MIN) ? (end.isEmpty() ? "to date" : "up" + end) : "from " + from + end;
    }

    private static String blankIfZero(Money m) {
        return m.isZero() ? "" : m.amount();
    }

    private void trialBalance(Reports.TrialBalance t) {
        out.println("Trial balance, " + when(LocalDate.MIN, t.asOf()) + ", " + t.debits().currency());
        List<String[]> rows = new ArrayList<>();
        rows.add(new String[] {"", "", "Debit", "Credit"});
        t.rows().forEach(r -> rows.add(new String[] {r.account().code(), r.account().name(), blankIfZero(r.debit()), blankIfZero(r.credit())}));
        rows.add(new String[] {"", "Total", t.debits().amount(), t.credits().amount()});
        table(rows, 2);
    }

    private static void add(List<String[]> rows, String title, List<Reports.Amount> amounts, String totalName, Money total) {
        rows.add(new String[] {title, ""});
        amounts.forEach(a -> rows.add(new String[] {"  " + a.account().name(), a.balance().amount()}));
        if (totalName != null) {
            rows.add(new String[] {totalName, total.amount()});
        }
    }

    private void income(Reports.IncomeStatement s) {
        out.println("Income statement, " + when(s.from(), s.to()) + ", " + s.profit().currency());
        List<String[]> rows = new ArrayList<>();
        add(rows, "Income", s.income(), "Total income", s.totalIncome());
        add(rows, "Expenses", s.expenses(), "Total expenses", s.totalExpenses());
        rows.add(new String[] {s.profit().isNegative() ? "Loss" : "Profit", s.profit().amount()});
        table(rows, 1);
    }

    private void balanceSheet(Reports.BalanceSheet s) {
        out.println("Balance sheet, " + when(LocalDate.MIN, s.asOf()) + ", " + s.totalAssets().currency());
        List<String[]> rows = new ArrayList<>();
        add(rows, "Assets", s.assets(), "Total assets", s.totalAssets());
        add(rows, "Liabilities", s.liabilities(), null, null);
        add(rows, "Equity", s.equity(), null, null);
        rows.add(new String[] {"  Profit to date", s.profitToDate().amount()});
        rows.add(new String[] {"Total liabilities and equity", s.totalLiabilitiesAndEquity().amount()});
        table(rows, 1);
    }

    private void statement(Reports.Statement s) {
        out.println(s.account().code() + " " + s.account().name() + ", " + when(s.from(), s.to()) + ", " + s.account().currency());
        List<String[]> rows = new ArrayList<>();
        rows.add(new String[] {"Date", "Entry", "", "Debit", "Credit", "Balance"});
        rows.add(new String[] {"", "", "Opening balance", "", "", s.opening().amount()});
        for (Reports.Movement m : s.movements()) {
            boolean debit = m.side() == Side.DEBIT;
            rows.add(new String[] {m.entry().date().toString(), String.valueOf(m.entry().number()), m.entry().description(),
                debit ? m.amount().amount() : "", debit ? "" : m.amount().amount(), m.balance().amount()});
        }
        rows.add(new String[] {"", "", "Closing balance", "", "", s.closing().amount()});
        table(rows, 3);
    }
}
