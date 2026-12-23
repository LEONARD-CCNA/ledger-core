# ledger-core

A double-entry accounting engine in Java 21. Every movement of money is written twice, once where it came from and once where it went, and the two sides always match. It can be used as a library inside another program or from the command line, and it has no dependencies.

```text
$ ledger shop.journal trial-balance
Trial balance, to date, KES
                               Debit      Credit
1000  Cash box             16,970.50
1010  M-Pesa till          42,230.00
1200  Stock                16,400.00
3000  Owner's money                    80,000.00
4000  Sales                            37,700.50
5000  Cost of goods sold   25,600.00
5100  Rent                 15,000.00
5200  Transport             1,500.00
      Total               117,700.50  117,700.50
```

## Try it

You need a JDK, version 21 or newer, and [Maven](https://maven.apache.org).

```bash
mvn package
alias ledger='java -jar target/ledger-core.jar'

ledger shop.journal run examples/month.txt      # a small shop's December
ledger shop.journal income 2026-12-01 2026-12-31
ledger shop.journal balance-sheet
ledger shop.journal statement 1000              # every movement in the cash box
```

[examples/month.txt](examples/month.txt) is a list of the same commands you can type yourself:

```text
account 1010 asset KES "M-Pesa till"
transfer 2026-12-01 "December rent" 1010 5100 15,000
post     2026-12-03 "Stock, half on credit" 1200 dr 42,000 1010 cr 21,000 2000 cr 21,000
```

## As a library

```java
try (Ledger ledger = new Ledger(FileJournal.open(Path.of("wallets.journal")))) {
    Money amount = Money.of("250.00", "KES");

    // Sending the same key twice moves the money once, so a retry after a lost connection is safe.
    ledger.transfer("order-77", today, "Order 77", "wallet-achieng", "wallet-shop", amount);

    ledger.balance("wallet-achieng", today);
}
```

## What it guarantees

- **Debits equal credits** in every entry, or it's refused.
- **Amounts are exact.** Money is a whole number of cents, never a floating-point number. `1.005` is an error rather than a rounding, and so is a sum too big to hold.
- **History doesn't change.** A mistake is put right with a second entry that reverses the first. An entry can be reversed only once.
- **An account can be stopped from going below zero, on any date.** If there's 100 in the cash box on the 5th and 80 leaves on the 10th, an entry that takes 30 on the 5th is refused, because the 10th would come up short.
- **A closed period stays closed.** Nothing can be posted on or before the closing date.
- **It works from many threads.** The checks and the posting happen as one step, so two withdrawals can't both spend the last hundred shillings.

## The journal file

Everything is kept in one text file, one line for each event, and written to the disk before the call returns. The balances are worked out again from it on opening.

Each line begins with a SHA-256 hash of itself together with the hash before it. If anyone edits an amount, deletes a line or swaps two, the chain breaks:

```text
$ ledger shop.journal verify
nothing has been changed: 10 entries, fingerprint 383cf78f6ded0237
$ sed -i 's/Takings/Tokings/' shop.journal
$ ledger shop.journal verify
shop.journal has been changed or damaged at line 15
```

Someone who understands the format could rewrite the whole chain. To catch that too, note the fingerprint somewhere else at the end of each month: it can't stay the same if anything before it changed.

If the computer stops halfway through writing a line, that line is dropped the next time the file is opened. Nobody had been told it was saved.

## Layout

```text
Money, Account, Line, Entry   the values, each of which refuses to exist in a wrong state
Ledger                        the rules, balances and reports
Journal, FileJournal          where events are kept
Reports                       trial balance, income statement, balance sheet, statement
Main                          the command line
```

A report covers one currency. An entry can't mix two, so changing dollars into shillings takes one entry in each currency, through an exchange account. Balances are added up from daily totals and `statement` reads through every entry, which suits thousands of entries a month, not millions.

## Tests

```bash
mvn verify
```

One test posts 3,000 random entries and reversals, then checks that the books balance on every one of 62 days. Another sends 200 payments twice each from 400 threads into an account that can afford 100, and checks that exactly 100 go through. Another flips a bit in every byte of a journal file in turn and checks that each change is noticed.

## Licence

MIT
