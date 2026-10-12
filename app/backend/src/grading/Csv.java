package grading;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Minimal RFC 4180 CSV reading and writing: quoted fields, embedded commas, quotes and newlines. */
final class Csv {

    private static final String FORMULA_CHARS = "=+-@";

    private Csv() {
    }

    static String row(Object... values) {
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            if (i > 0) {
                line.append(',');
            }
            line.append(escape(values[i] == null ? "" : String.valueOf(values[i])));
        }
        return line.toString();
    }

    static String row(List<String> values) {
        return row(values.toArray());
    }

    static String escape(String value) {
        // A leading apostrophe stops spreadsheet apps evaluating "=..." text from student output as a formula.
        String safe = needsFormulaGuard(value) ? "'" + value : value;
        boolean quote = !safe.equals(value) || value.contains(",") || value.contains("\"")
                || value.contains("\n") || value.contains("\r");
        return quote ? "\"" + safe.replace("\"", "\"\"") + "\"" : value;
    }

    /** Reverses the guard added by {@link #escape}. */
    static String unescapeFormula(String value) {
        return value.length() > 1 && value.charAt(0) == '\''
                && (FORMULA_CHARS.indexOf(value.charAt(1)) >= 0 || value.charAt(1) == '\'')
                ? value.substring(1) : value;
    }

    private static boolean needsFormulaGuard(String value) {
        if (value.isEmpty()) {
            return false;
        }
        char first = value.charAt(0);
        return first == '\'' || (FORMULA_CHARS.indexOf(first) >= 0 && !looksNumeric(value));
    }

    static List<List<String>> read(Path file) throws IOException {
        return parse(Files.readString(file, StandardCharsets.UTF_8));
    }

    static List<List<String>> parse(String text) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        boolean any = false;

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < text.length() && text.charAt(i + 1) == '"') {
                    field.append('"');
                    i++;
                } else if (c == '"') {
                    quoted = false;
                } else {
                    field.append(c);
                }
                continue;
            }
            switch (c) {
                case '"' -> {
                    quoted = true;
                    any = true;
                }
                case ',' -> {
                    row.add(unescapeFormula(field.toString()));
                    field.setLength(0);
                    any = true;
                }
                case '\r' -> {
                    // line endings are handled at the following \n
                }
                case '\n' -> {
                    row.add(unescapeFormula(field.toString()));
                    rows.add(row);
                    row = new ArrayList<>();
                    field.setLength(0);
                    any = false;
                }
                default -> {
                    field.append(c);
                    any = true;
                }
            }
        }
        if (any || field.length() > 0) {
            row.add(unescapeFormula(field.toString()));
            rows.add(row);
        }
        return rows;
    }

    private static boolean looksNumeric(String value) {
        try {
            Double.parseDouble(value);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
