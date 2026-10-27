package ui.javelit;

import csv.CsvCodec;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Saved scores and bounded text previews. Downloads always use the
 * complete file.
 * AI-assisted with Codex; legacy section removal preserves raw CSV values and
 * source files.
 */
public final class ReportFiles {
    public static final int PREVIEW_BYTES = 2 * 1024 * 1024;
    private ReportFiles() {
    }

    /**
     * A saved report with independent availability, preview and download metadata.
     */
    public record Report(String filename, Path file, String content,
            String error, String previewNotice, boolean omitSections) {
        public boolean available() {
            return error.isEmpty();
        }

        public boolean previewAvailable() {
            return available() && previewNotice.isEmpty();
        }
    }

    /** Describes the scores report, including an unavailable file or a bounded preview. */
    public static Report scores(Path run) {
        Path file = run.resolve("scores.csv").toAbsolutePath().normalize();
        try {
            requireFile(file);
            boolean omitSections = hasSections(file);
            if (omitSections) {
                // Validate legacy CSV before offering a projected download.
                copyScores(file, OutputStream.nullOutputStream());
            }
            boolean exceedsPreviewLimit = Files.size(file) > PREVIEW_BYTES;
            String preview = "";
            if (!exceedsPreviewLimit) {
                if (omitSections) {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    copyScores(file, bytes);
                    preview = bytes.toString(StandardCharsets.UTF_8);
                } else {
                    preview = readBounded(file);
                }
            }
            String previewNotice = exceedsPreviewLimit
                    ? "Preview exceeds 2 MiB. Download the complete report to view all rows." : "";
            return new Report("scores.csv", file, preview, "", previewNotice, omitSections);
        } catch (IOException | IllegalArgumentException e) {
            String message = Files.notExists(file)
                    ? "Expected scores.csv is missing from this saved run. Restore the report or grade again."
                    : "Could not read this report: " + e.getMessage();
            return new Report("scores.csv", file, "", message, "", false);
        }
    }

    /**
     * Reads a complete bounded preview; oversized files must be downloaded instead.
     */
    public static String readBounded(Path file) throws IOException {
        requireFile(file);
        try (InputStream input = Files.newInputStream(file)) {
            byte[] bytes = input.readNBytes(PREVIEW_BYTES + 1);
            if (bytes.length > PREVIEW_BYTES) {
                throw new IOException("File exceeds the 2 MiB display limit: " + file.getFileName());
            }
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    /**
     * Requires a readable regular file without following a symbolic-link report.
     */
    public static void requireFile(Path file) throws IOException {
        if (Files.isSymbolicLink(file) || !Files.isRegularFile(file) || !Files.isReadable(file)) {
            throw new IOException("Report is not a readable regular file: " + file.getFileName());
        }
    }

    private static boolean hasSections(Path file) throws IOException {
        try (PushbackReader reader = reader(file)) {
            String header = readRecord(reader);
            List<List<String>> rows = header == null ? List.of() : CsvCodec.parse(header);
            return !rows.isEmpty() && rows.get(0).contains("section");
        }
    }

    /**
     * Streams a legacy scoresheet with its section column omitted; never changes
     * the original.
     */
    public static void copyScores(Path file, OutputStream output) throws IOException {
        try (PushbackReader reader = reader(file)) {
            String first = readRecord(reader);
            if (first == null) {
                return;
            }
            List<List<String>> firstRows = CsvCodec.parse(first);
            if (firstRows.isEmpty()) {
                return;
            }
            List<String> header = firstRows.get(0);
            if (!header.contains("section")) {
                Files.copy(file, output);
                return;
            }
            Writer writer = new BufferedWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8));
            if (first.startsWith("\uFEFF")) {
                writer.write('\uFEFF');
            }
            String record = first;
            while (record != null) {
                List<String> row = CsvCodec.parse(record).get(0);
                if (row.size() != header.size()) {
                    throw new IOException("The saved scores have an inconsistent number of columns.");
                }
                List<String> projected = new ArrayList<>();
                for (int i = 0; i < header.size(); i++) {
                    if (!header.get(i).equals("section")) {
                        projected.add(row.get(i));
                    }
                }
                writer.write(CsvCodec.row(projected));
                writer.write("\r\n");
                record = readRecord(reader);
            }
            writer.flush();
        } catch (IllegalArgumentException e) {
            throw new IOException("The saved scores contain malformed CSV: " + e.getMessage(), e);
        }
    }

    private static PushbackReader reader(Path file) throws IOException {
        return new PushbackReader(Files.newBufferedReader(file, StandardCharsets.UTF_8), 1);
    }

    // Record boundaries are outside quoted fields; CsvCodec checks field syntax
    // afterward.
    private static String readRecord(PushbackReader reader) throws IOException {
        StringBuilder record = new StringBuilder();
        boolean quoted = false;
        int value;
        while ((value = reader.read()) != -1) {
            char c = (char) value;
            record.append(c);
            if (c == '"') {
                quoted = !quoted;
            }
            if (!quoted && (c == '\n' || c == '\r')) {
                if (c == '\r') {
                    int next = reader.read();
                    if (next == '\n') {
                        record.append('\n');
                    } else if (next != -1) {
                        reader.unread(next);
                    }
                }
                break;
            }
        }
        return record.length() == 0 ? null : record.toString();
    }

}
