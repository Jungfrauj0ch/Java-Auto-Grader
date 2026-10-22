package rbac;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import csv.CsvCodec;

/**
 * Append-only CSV record of security-relevant events: sign-ins (successful and failed), denied
 * requests, exports, grading runs and user changes. Writes are serialised; a write failure is
 * reported to stderr but never breaks the request that caused it.
 */
public final class AuditLog {

    /** One logged event. */
    public record Event(Instant at, String actor, String action, String target, String outcome) {
    }

    private static final List<String> HEADER = List.of("time", "user", "action", "target", "outcome");

    private final Path file;
    private final Clock clock;

    public AuditLog(Path file, Clock clock) {
        this.file = file;
        this.clock = clock;
    }

    public Path file() {
        return file;
    }

    public synchronized void record(String actor, String action, String target, String outcome) {
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            StringBuilder text = new StringBuilder();
            if (!Files.exists(file) || Files.size(file) == 0) {
                text.append(CsvCodec.row(HEADER)).append("\r\n");
            }
            text.append(CsvCodec.row(List.of(Instant.now(clock).toString(), clean(actor), clean(action),
                    clean(target), clean(outcome)))).append("\r\n");
            Files.writeString(file, text, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            System.err.println("Audit log write failed (" + file + "): " + e.getMessage());
        }
    }

    /** The most recent events, newest first. Malformed lines are skipped. */
    public synchronized List<Event> recent(int limit) throws IOException {
        if (!Files.isRegularFile(file)) {
            return List.of();
        }
        List<List<String>> rows = CsvCodec.read(file);
        List<Event> events = new ArrayList<>();
        for (int i = rows.size() - 1; i >= 0 && events.size() < limit; i--) {
            List<String> row = rows.get(i);
            if (row.size() < 5 || row.get(0).equals("time")) {
                continue;
            }
            try {
                events.add(new Event(Instant.parse(row.get(0)), row.get(1), row.get(2), row.get(3), row.get(4)));
            } catch (RuntimeException ignored) {
                // skip a damaged line rather than hiding the rest of the log
            }
        }
        return events;
    }

    /** Keeps one event per line and strips control characters an attacker could use to forge lines. */
    private static String clean(String value) {
        if (value == null) {
            return "";
        }
        String flat = value.replaceAll("[\\p{Cntrl}]", " ").trim();
        return flat.length() > 300 ? flat.substring(0, 300) + "..." : flat;
    }
}
