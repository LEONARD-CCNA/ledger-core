package io.github.leonardccna.ledger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MainTest {
    @TempDir
    Path dir;

    private String run(int expected, String... words) {
        var bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        String[] args = Stream.concat(Stream.of(dir.resolve("b.journal").toString()), Stream.of(words)).toArray(String[]::new);
        int code = Main.run(args, out, out);
        String text = bytes.toString(StandardCharsets.UTF_8);
        assertEquals(expected, code, text);
        return text;
    }

    @Test
    void theExampleMonth() {
        run(0, "run", "examples/month.txt");
        assertTrue(run(0, "income", "2026-12-01", "2026-12-31").endsWith("""
                Total expenses        42,100.00
                Loss                  -4,399.50
                """), run(0, "income"));
        String sheet = run(0, "balance-sheet");
        assertTrue(sheet.contains("Total assets                  75,600.50") && sheet.contains("Total liabilities and equity  75,600.50"), sheet);
        String statement = run(0, "statement", "1000", "2026-12-03", "2026-12-05");
        assertTrue(statement.contains("Opening balance") && statement.contains("2026-12-05  6") && statement.contains("9,850.50"), statement);
        assertTrue(run(0, "verify").startsWith("nothing has been changed: 10 entries"));
    }

    @Test
    void mistakes() {
        run(0, "account", "1", "asset", "KES", "Petty", "cash");
        run(0, "account", "2", "income", "kes", "Sales");
        assertTrue(run(1, "transfer", "2026-12-01", "x", "1", "2", "5").contains("1 Petty cash has only KES 0.00"));
        assertTrue(run(1, "transfer", "yesterday", "x", "2", "1", "5").contains("is not a date"));
        assertTrue(run(1, "post", "2026-12-01", "x", "1", "in", "5", "2", "cr", "5").contains("expected dr or cr"));
        assertTrue(run(1, "transfer", "2026-12-01").contains("needs different values"));
        assertTrue(run(1, "account", "3", "money", "KES", "x").contains("not a kind of account"));
        assertTrue(run(1, "dance").contains("unknown command"));
        run(0, "transfer", "2026-12-01", "Order 9", "2", "1", "5", "--key", "o9");
        run(0, "transfer", "2026-12-01", "Order 9", "2", "1", "5", "--key", "o9");
        assertTrue(run(0, "accounts").contains("Petty cash  asset   KES  5.00"), run(0, "accounts"));
    }

    @Test
    void splitsScriptLines() {
        assertEquals(List.of("post", "Two words", "a-b", ""), Main.split("  post \"Two words\" a-b \"\" # a note \"x\""));
    }
}
