package grading;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import csv.CsvCodec;

/**
 * Legacy grading CSV format: raw CSV syntax plus reversible spreadsheet guards.
 * AI assistance: OpenAI Codex assisted with separating the raw codec while
 * preserving the existing grading export format.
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

    // AI-assisted with Codex: retain legacy spreadsheet guards over the raw codec.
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

    // AI-assisted with Codex: preserve the saved-run formula-guard decoding layer.
    private static List<List<String>> unescapeRows(List<List<String>> rows) {
        return rows.stream().map(row -> row.stream().map(Csv::unescapeFormula).toList()).toList();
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
