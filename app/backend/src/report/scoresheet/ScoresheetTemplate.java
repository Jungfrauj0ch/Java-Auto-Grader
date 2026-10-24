package report.scoresheet;

import java.util.*;
import csv.CsvCodec;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;

/** Immutable course scoresheet. Original cell values are kept separately from lookup keys. */
public final class ScoresheetTemplate {
    public static final int USERNAME = 1;
    public static final int NUMERATOR = 5;
    public static final int DENOMINATOR = 6;
    public static final List<String> HEADER = List.of("OrgDefinedId", "Username", "Last Name", "First Name",
            "Email", "Calculated Final Grade Numerator", "Calculated Final Grade Denominator",
            "End-of-Line Indicator");

    private final Path source;
    private final List<List<String>> rows;

    private ScoresheetTemplate(Path source, List<List<String>> rows) {
        this.source = source.toAbsolutePath().normalize();
        List<List<String>> copiedRows = new ArrayList<>();
        for (List<String> row : rows) {
            copiedRows.add(List.copyOf(row));
        }
        this.rows = List.copyOf(copiedRows);
    }

    // AI-assisted with Codex: validate the supplied schema without changing roster cells.
    public static ScoresheetTemplate load(Path source) throws IOException {
        List<List<String>> records = CsvCodec.read(source);
        if (records.isEmpty() || !records.get(0).equals(HEADER)) {
            throw new IOException("Scoresheet header must match these eight columns in order: "
                    + String.join(", ", HEADER));
        }
        if (records.size() == 1) {
            throw new IOException("Scoresheet contains no student rows: " + source);
        }
        Set<String> ids = new HashSet<>();
        Set<String> usernames = new HashSet<>();
        for (int i = 1; i < records.size(); i++) {
            List<String> row = records.get(i);
            int number = i + 1;
            if (row.size() != HEADER.size()) {
                throw rowError(number, "expected eight cells, found " + row.size());
            }
            String id = identifier(row.get(0));
            String user = usernameKey(row.get(USERNAME));
            if (id.isBlank() || user.isBlank()) {
                throw rowError(number, "OrgDefinedId and Username must identify a student");
            }
            if (!ids.add(id)) {
                throw rowError(number, "duplicate OrgDefinedId: " + row.get(0));
            }
            if (!usernames.add(user)) {
                throw rowError(number, "duplicate Username: " + row.get(USERNAME));
            }
            try {
                if (decimal(row.get(DENOMINATOR)).signum() <= 0) {
                    throw new NumberFormatException();
                }
            } catch (NumberFormatException e) {
                throw rowError(number, "Calculated Final Grade Denominator must be a positive decimal number");
            }
            if (!row.get(7).equals("#")) {
                throw rowError(number, "End-of-Line Indicator must be #");
            }
        }
        return new ScoresheetTemplate(source, records.subList(1, records.size()));
    }

    public Path source() { return source; }
    public List<List<String>> rows() { return rows; }

    /** Canonical template username; raw identity text is never modified. */
    static String usernameKey(String value) {
        return identifier(value).toLowerCase(Locale.ROOT);
    }

    /** Only the documented LMS term prefix is accepted, never arbitrary suffix matching. */
    static String submissionKey(String value) {
        return value.trim().toLowerCase(Locale.ROOT).replaceFirst("^\\d{4}-\\d{4}-", "");
    }

    static BigDecimal decimal(String value) {
        String text = value.trim();
        if (!text.matches("[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)")) {
            throw new NumberFormatException("Not a decimal number: " + value);
        }
        return new BigDecimal(text);
    }

    private static String identifier(String value) {
        String result = value.trim();
        return result.startsWith("#") ? result.substring(1).trim() : result;
    }

    private static IOException rowError(int number, String message) {
        return new IOException("Scoresheet row " + number + ": " + message);
    }
}
