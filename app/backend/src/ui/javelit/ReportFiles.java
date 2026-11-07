package ui.javelit;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

import csv.CsvCodec;

/**
 * Saved scores and bounded text previews. Downloads always use the
 * complete file.
 * Legacy section removal preserves raw CSV values and
 * source files.
 */
public final class ReportFiles {
    private static final int BYTES_PER_KIBIBYTE = 1024;
    private static final int BYTES_PER_MEBIBYTE = BYTES_PER_KIBIBYTE * BYTES_PER_KIBIBYTE;
    private static final int TEXT_BUFFER_CHARACTERS = 4096;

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
    public static Report scores(Path run, int previewBytes) {
        requirePreviewLimit(previewBytes);
        Path file = run.resolve("scores.csv").toAbsolutePath().normalize();
        try {
            requireFile(file);
            boolean omitSections = hasSections(file);
            if (omitSections) {
                // Validate legacy CSV before offering a projected download.
                copyScores(file, OutputStream.nullOutputStream());
            }
            boolean exceedsPreviewLimit = Files.size(file) > previewBytes;
            String preview = "";
            if (!exceedsPreviewLimit) {
                if (omitSections) {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    copyScores(file, bytes);
                    preview = bytes.toString(StandardCharsets.UTF_8);
                } else {
                    preview = readBounded(file, previewBytes);
                }
            }
            String previewNotice = exceedsPreviewLimit
                    ? "Preview exceeds " + sizeLabel(previewBytes)
                            + ". Download the complete report to view all rows." : "";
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
    public static String readBounded(Path file, int previewBytes) throws IOException {
        requirePreviewLimit(previewBytes);
        requireFile(file);
        String limitMessage = "File exceeds the " + sizeLabel(previewBytes)
                + " display limit: " + file.getFileName();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            StringBuilder text = new StringBuilder();
            char[] buffer = new char[TEXT_BUFFER_CHARACTERS];
            int count;
            while ((count = reader.read(buffer, 0, Math.min(buffer.length, previewBytes + 1 - text.length()))) > 0) {
                text.append(buffer, 0, count);
                if (text.length() > previewBytes) {
                    throw new IOException(limitMessage);
                }
            }
            String preview = text.toString();
            if (preview.getBytes(StandardCharsets.UTF_8).length > previewBytes) {
                throw new IOException(limitMessage);
            }
            return preview;
        }
    }

    private static void requirePreviewLimit(int previewBytes) {
        if (previewBytes <= 0 || previewBytes == Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Report preview limit must be positive and below Integer.MAX_VALUE.");
        }
    }

    /** Describes the exact configured limit without rounding it down. */
    public static String sizeLabel(int bytes) {
        if (bytes >= BYTES_PER_MEBIBYTE && bytes % BYTES_PER_MEBIBYTE == 0) {
            return bytes / BYTES_PER_MEBIBYTE + " MiB";
        }
        if (bytes >= BYTES_PER_KIBIBYTE && bytes % BYTES_PER_KIBIBYTE == 0) {
            return bytes / BYTES_PER_KIBIBYTE + " KiB";
        }
        return bytes + " bytes";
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
