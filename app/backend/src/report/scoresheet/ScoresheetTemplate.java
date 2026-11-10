package report.scoresheet;

import java.util.*;
import csv.CsvCodec;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;

/* Immutable course scoresheet. Original cell values are kept separately from lookup keys. */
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

    // Validate the supplied schema without changing student details.
    public static ScoresheetTemplate load(Path source) throws IOException {
        return validate(CsvCodec.read(source), source);
    }

    // AI-generated (Claude Code): checks uploaded CSV text with the same rules as load(), so the
    // interface can reject a template as soon as it is uploaded.
    /** Same checks as {@link #load(Path)}, for CSV text that is not on disk yet; {@code name} is shown in errors. */
    public static ScoresheetTemplate parse(String text, String name) throws IOException {
        try {
            return validate(CsvCodec.parse(text), Path.of(name));
        } catch (IllegalArgumentException e) {
            throw new IOException("The template is not valid CSV: " + e.getMessage(), e);
        }
    }

    /** Rows whose Calculated Final Grade Numerator already holds a value. */
    public int prefilledMarks() {
        int count = 0;
        for (List<String> row : rows) {
            if (!row.get(NUMERATOR).isBlank()) {
                count++;
            }
        }
        return count;
    }

    /** The distinct Calculated Final Grade Denominator values, as written, in first-seen order. */
    public List<String> denominators() {
        Set<String> values = new LinkedHashSet<>();
        for (List<String> row : rows) {
            values.add(row.get(DENOMINATOR).trim());
        }
        return List.copyOf(values);
    }

    // AI-generated (Claude Code): shared template rules; trailing blank rows are dropped and each
    // failure names the row and the fix.
    private static ScoresheetTemplate validate(List<List<String>> parsed, Path source) throws IOException {
        List<List<String>> records = new ArrayList<>(parsed);
        // Spreadsheet programs often save empty rows after the data; they carry no student.
        while (records.size() > 1 && blank(records.get(records.size() - 1))) {
            records.remove(records.size() - 1);
        }
        if (records.isEmpty() || !records.get(0).equals(HEADER)) {
            throw new IOException(headerProblem(records.isEmpty() ? List.of() : records.get(0)));
        }
        if (records.size() == 1) {
            throw new IOException("Scoresheet contains no student rows: " + source.getFileName());
        }
        Set<String> ids = new HashSet<>();
        Set<String> usernames = new HashSet<>();
        for (int i = 1; i < records.size(); i++) {
            List<String> row = records.get(i);
            int number = i + 1;
            if (blank(row)) {
                throw rowError(number, "row is empty; delete blank rows between students");
            }
            if (row.size() != HEADER.size()) {
                throw rowError(number, "expected eight cells, found " + row.size()
                        + "; check for extra or missing commas");
            }
            String id = identifier(row.get(0));
            String user = usernameKey(row.get(USERNAME));
            if (id.isBlank() || user.isBlank()) {
                throw rowError(number, "OrgDefinedId and Username must both be filled in");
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
                throw rowError(number, "Calculated Final Grade Denominator must be a positive number, but was '"
                        + row.get(DENOMINATOR) + "'");
            }
            String numerator = row.get(NUMERATOR);
            if (!numerator.isBlank()) {
                try {
                    decimal(numerator);
                } catch (NumberFormatException e) {
                    throw rowError(number, "Calculated Final Grade Numerator must be blank or a number, but was '"
                            + numerator + "'");
                }
            }
            if (!row.get(7).equals("#")) {
                throw rowError(number, "End-of-Line Indicator must be exactly #, but was '" + row.get(7) + "'");
            }
        }
        return new ScoresheetTemplate(source, records.subList(1, records.size()));
    }

    public Path source() { return source; }
    public List<List<String>> rows() { return rows; }

    /* Canonical template username; raw identity text is never modified. */
    static String usernameKey(String value) {
        return identifier(value).toLowerCase(Locale.ROOT);
    }

    /* Only the documented LMS term prefix is accepted, never arbitrary suffix matching. */
    static String submissionKey(String value) {
        return marking.StudentDetails.accountName(value);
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

    private static boolean blank(List<String> row) {
        for (String cell : row) {
            if (!cell.isBlank()) {
                return false;
            }
        }
        return true;
    }

    // AI-generated (Claude Code): explains a wrong header, recognising the grader's own scores.csv and
    // naming the first column that differs.
    private static String headerProblem(List<String> header) {
        String expected = " The header must be exactly these eight columns, in order: " + String.join(", ", HEADER) + ".";
        if (header.size() > HEADER.size() && header.subList(0, HEADER.size() - 1).equals(HEADER.subList(0, HEADER.size() - 1))) {
            return "This is the grader's scores.csv, not a course template. "
                    + "Upload the grade export from eLearn (Brightspace) instead." + expected;
        }
        for (int i = 0; i < HEADER.size(); i++) {
            String found = i < header.size() ? header.get(i) : null;
            if (found == null) {
                return "The header has only " + header.size() + " column(s); column " + (i + 1) + " should be '"
                        + HEADER.get(i) + "'." + expected;
            }
            if (!found.equals(HEADER.get(i))) {
                return "Header column " + (i + 1) + " should be '" + HEADER.get(i) + "' but is '" + found + "'."
                        + expected;
            }
        }
        return "The header has " + header.size() + " columns instead of eight." + expected;
    }

    private static IOException rowError(int number, String message) {
        return new IOException("Scoresheet row " + number + ": " + message);
    }
}
