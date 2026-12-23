package io.github.leonardccna.ledger;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HexFormat;
import java.util.List;
import java.util.OptionalLong;

/**
 * A journal in a text file, one event to a line. Each line starts with a hash of itself and the
 * line before it, so changing, removing or reordering anything already written shows up when the
 * file is next read.
 */
public final class FileJournal implements Journal {
    private static final String START = "0".repeat(64);

    private final Path path;
    private final FileChannel channel;
    private final List<Event> events = new ArrayList<>();
    private String lastHash = START;
    private boolean broken;

    private FileJournal(Path path, FileChannel channel) {
        this.path = path;
        this.channel = channel;
    }

    /** Opens the file, making it if it isn't there. Only one program can have it open. */
    public static FileJournal open(Path path) {
        try {
            FileChannel ch = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
            try {
                if (ch.tryLock() == null) {
                    throw new LedgerException(path + " is open in another program");
                }
                FileJournal j = new FileJournal(path, ch);
                j.load();
                return j;
            } catch (OverlappingFileLockException e) {
                ch.close();
                throw new LedgerException(path + " is already open in this program");
            } catch (RuntimeException | IOException e) {
                ch.close();
                throw e;
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void load() throws IOException {
        long size = channel.size();
        if (size > Integer.MAX_VALUE - 8) {
            throw new LedgerException(path + " is too large to open");
        }
        ByteBuffer buffer = ByteBuffer.allocate((int) size);
        while (buffer.hasRemaining() && channel.read(buffer) >= 0) {
            // keep reading
        }
        byte[] bytes = buffer.array();
        int start = 0;
        int number = 0;
        for (int i = 0; i < bytes.length; i++) {
            if (bytes[i] == '\n') {
                number++;
                String line = new String(bytes, start, i - start, StandardCharsets.UTF_8);
                try {
                    accept(line);
                } catch (LedgerException | IllegalArgumentException | java.time.DateTimeException | IndexOutOfBoundsException e) {
                    throw new LedgerException(path + " has been changed or damaged at line " + number);
                }
                start = i + 1;
            }
        }
        // Text after the last line end was being written when the computer stopped. Nobody was
        // told it had been saved, so it goes.
        channel.truncate(start);
        channel.position(start);
    }

    private void accept(String line) {
        String payload = line.substring(65);
        String hash = hash(lastHash, payload);
        if (!hash.equals(line.substring(0, 64)) || line.charAt(64) != '\t') {
            throw new LedgerException("hash");
        }
        events.add(decode(payload));
        lastHash = hash;
    }

    @Override
    public List<Event> read() {
        return List.copyOf(events);
    }

    /** The hash of the last line. Keep a copy somewhere else to prove later that nothing before it changed. */
    public String fingerprint() {
        return lastHash;
    }

    @Override
    public void append(Event event) {
        if (broken) {
            throw new LedgerException("an earlier write to " + path + " failed; open it again");
        }
        String payload = encode(event);
        String hash = hash(lastHash, payload);
        ByteBuffer bytes = StandardCharsets.UTF_8.encode(hash + "\t" + payload + "\n");
        try {
            while (bytes.hasRemaining()) {
                channel.write(bytes);
            }
            channel.force(false);
        } catch (IOException e) {
            broken = true; // half a line may be there; opening the file again cuts it off
            throw new UncheckedIOException(e);
        }
        lastHash = hash;
        events.add(event);
    }

    @Override
    public void close() {
        try {
            channel.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String hash(String previous, String payload) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            sha.update(previous.getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(sha.digest(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String encode(Event event) {
        return switch (event) {
            case Event.Opened(Account a) -> String.join("\t", "account", a.code(), a.type().name(), a.currency().getCurrencyCode(),
                    a.mayOverdraw() ? "overdraw" : "", escape(a.name()));
            case Event.Closed(LocalDate through) -> "close\t" + through;
            case Event.Posted(Entry e) -> {
                StringBuilder b = new StringBuilder(String.join("\t", "entry", String.valueOf(e.number()), e.date().toString(), escape(e.key()),
                        e.reverses().isPresent() ? String.valueOf(e.reverses().getAsLong()) : "", escape(e.description())));
                for (Line l : e.lines()) {
                    b.append('\t').append(l.account()).append(' ').append(l.side()).append(' ')
                            .append(l.amount().currency().getCurrencyCode()).append(' ').append(l.amount().minor());
                }
                yield b.toString();
            }
        };
    }

    static Event decode(String payload) {
        String[] f = payload.split("\t", -1);
        return switch (f[0]) {
            case "account" -> new Event.Opened(new Account(f[1], unescape(f[5]), AccountType.valueOf(f[2]), Currency.getInstance(f[3]), f[4].equals("overdraw")));
            case "close" -> new Event.Closed(LocalDate.parse(f[1]));
            case "entry" -> {
                List<Line> lines = new ArrayList<>();
                for (int i = 6; i < f.length; i++) {
                    String[] p = f[i].split(" ");
                    lines.add(new Line(p[0], Side.valueOf(p[1]), new Money(Long.parseLong(p[3]), Currency.getInstance(p[2]))));
                }
                yield new Event.Posted(new Entry(Long.parseLong(f[1]), LocalDate.parse(f[2]), unescape(f[5]), unescape(f[3]),
                        f[4].isEmpty() ? OptionalLong.empty() : OptionalLong.of(Long.parseLong(f[4])), lines));
            }
            default -> throw new LedgerException("unknown event");
        };
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r");
    }

    private static String unescape(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') {
                c = switch (s.charAt(++i)) {
                    case 't' -> '\t';
                    case 'n' -> '\n';
                    case 'r' -> '\r';
                    default -> '\\';
                };
            }
            b.append(c);
        }
        return b.toString();
    }
}
