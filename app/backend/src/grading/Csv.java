package grading;

import java.util.*;
import java.io.IOException;
import java.nio.file.Path;

import csv.CsvCodec;

/**
 * Legacy grading CSV format: raw CSV syntax plus reversible spreadsheet guards.
 * Raw CSV syntax with the spreadsheet guards used by saved grading results.
 */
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

    // Keep spreadsheet formula protection around the shared CSV codec.
    static String escape(String value) {
        // A leading apostrophe stops spreadsheet apps evaluating "=..." text from student output as a formula.
        String safe = needsFormulaGuard(value) ? "'" + value : value;
        // Guarded cells were always quoted in saved runs; retain their exact encoding.
        return !safe.equals(value) ? "\"" + safe.replace("\"", "\"\"") + "\"" : CsvCodec.escape(value);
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
        return unescapeRows(CsvCodec.read(file));
    }

    static List<List<String>> parse(String text) {
        return unescapeRows(CsvCodec.parse(text));
    }

    // Remove the guards added when reading saved grading exports.
    private static List<List<String>> unescapeRows(List<List<String>> rows) {
        List<List<String>> result = new ArrayList<>(rows.size());
        for (List<String> row : rows) {
            List<String> unescaped = new ArrayList<>(row.size());
            for (String value : row) {
                unescaped.add(unescapeFormula(value));
            }
            result.add(List.copyOf(unescaped));
        }
        return List.copyOf(result);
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
