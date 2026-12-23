package io.github.leonardccna.ledger;

import java.time.LocalDate;
import java.util.List;

/** The shapes reports come in. {@link Ledger} fills them. */
public final class Reports {
    private Reports() {}

    /** One account and what's in it. */
    public record Amount(Account account, Money balance) {}

    /** Every account's balance on the side it falls. The two totals are always equal. */
    public record TrialBalance(LocalDate asOf, List<TrialRow> rows, Money debits, Money credits) {}

    public record TrialRow(Account account, Money debit, Money credit) {}

    /** What came in and went out between two dates. */
    public record IncomeStatement(LocalDate from, LocalDate to, List<Amount> income, List<Amount> expenses,
                                  Money totalIncome, Money totalExpenses, Money profit) {}

    /** What's owned and owed on a date. Assets equal liabilities plus equity plus profit so far. */
    public record BalanceSheet(LocalDate asOf, List<Amount> assets, List<Amount> liabilities, List<Amount> equity,
                               Money profitToDate, Money totalAssets, Money totalLiabilitiesAndEquity) {}

    /** One account's movements, with the balance after each. */
    public record Statement(Account account, LocalDate from, LocalDate to, Money opening, List<Movement> movements, Money closing) {}

    public record Movement(Entry entry, Side side, Money amount, Money balance) {}
}
