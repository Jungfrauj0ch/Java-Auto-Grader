package csv;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Raw CSV encoding and decoding. Cell values, including apostrophes and text
 * that resembles spreadsheet formulas, are preserved without transformation.
 *
 * AI assistance: OpenAI Codex assisted with this implementation and its tests.
 */
public final class CsvCodec {

    private enum State {
        FIELD_START, UNQUOTED, QUOTED, AFTER_QUOTE
    }

    private CsvCodec() {
    }

    /** Reads UTF-8 CSV; malformed CSV is reported with the source path. */
    // AI-assisted with Codex: UTF-8 input and readable malformed-file errors.
    public static List<List<String>> read(Path file) throws IOException {
        String text = Files.readString(file, StandardCharsets.UTF_8);
        try {
            return parse(text);
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid CSV in " + file + ": " + e.getMessage(), e);
        }
    }

    /**
     * Parses CSV with LF, CRLF or CR record endings and an optional initial BOM.
     * Quoted fields may contain record endings and doubled double quotes.
     * Empty input has no records; a blank line is one empty cell.
     *
     * @throws IllegalArgumentException if a quote occurs within an unquoted
     *                                  field, text follows a closing quote, or a
     *                                  quoted field is unfinished
     */
    // AI-assisted with Codex: strict CSV parsing while preserving raw cell values.
    public static List<List<String>> parse(String text) {
        Objects.requireNonNull(text, "text");
        List<List<String>> records = new ArrayList<>();
        List<String> record = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        State state = State.FIELD_START;
        int start = text.startsWith("\uFEFF") ? 1 : 0;

        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (state == State.QUOTED) {
                if (c == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        state = State.AFTER_QUOTE;
                    }
                } else {
                    field.append(c);
                }
                continue;
            }

            if (c == ',') {
                record.add(field.toString());
                field.setLength(0);
                state = State.FIELD_START;
            } else if (c == '\n' || c == '\r') {
                record.add(field.toString());
                records.add(List.copyOf(record));
                record = new ArrayList<>();
                field.setLength(0);
                state = State.FIELD_START;
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                    i++;
                }
            } else if (state == State.AFTER_QUOTE) {
                throw malformed(i, "only a comma or record ending may follow a closing quote");
            } else if (c == '"') {
                if (state != State.FIELD_START) {
                    throw malformed(i, "a quoted field must start with its opening quote");
                }
                state = State.QUOTED;
            } else {
                field.append(c);
                state = State.UNQUOTED;
            }
        }

        if (state == State.QUOTED) {
            throw malformed(text.length(), "quoted field has no closing quote");
        }
        if (state != State.FIELD_START || !record.isEmpty()) {
            record.add(field.toString());
            records.add(List.copyOf(record));
        }
        return List.copyOf(records);
    }

    /** Encodes a record without a terminating newline; null cells become empty. */
    // AI-assisted with Codex: raw CSV record encoding without spreadsheet guards.
    public static String row(List<String> values) {
        Objects.requireNonNull(values, "values");
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                line.append(',');
            }
            line.append(escape(values.get(i)));
        }
        return line.toString();
    }

    /** Quotes a cell only when CSV syntax requires it; null becomes empty. */
    // AI-assisted with Codex: CSV syntax escaping without changing cell contents.
    public static String escape(String value) {
        if (value == null) {
            return "";
        }
        boolean quoted = value.contains(",") || value.contains("\"")
                || value.contains("\n") || value.contains("\r");
        return quoted ? "\"" + value.replace("\"", "\"\"") + "\"" : value;
    }

    private static IllegalArgumentException malformed(int index, String reason) {
        return new IllegalArgumentException("Malformed CSV at character " + (index + 1) + ": " + reason);
    }
}
