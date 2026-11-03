package report.diagnostics;

import filesystem.FileTree;

import java.util.*;
import csv.CsvCodec;
import java.io.*;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.time.Instant;

/* Saves grading diagnostics and reloads them after checking their files and checksums. */
public final class DiagnosticsIO {
    public static final String SCHEMA_VERSION = "3";
    // Read older saved reports without generating this CSV for new reports.
    public static final String CSV_FILE = "diagnostics.csv";
    public static final String TEXT_FILE = "diagnostics.txt";
    public static final String METADATA_FILE = "diagnostics.properties";
    public static final String EVIDENCE_DIRECTORY = "evidence";
    public static final List<String> HEADER = List.of("entry", "stage", "code", "severity", "student", "question",
            "part", "tester", "source", "detail", "auto_fixed", "execution_status", "grade_status", "exit_code",
            "duration_ms", "output_truncated", "evidence");
    private static final Set<String> BASE_KEYS = Set.of("schema.version", "attempt.id", "run.id", "outcome",
            "coverage", "started.at", "finished.at", "source", "entry.count", "artifact.count");

    private DiagnosticsIO() { }

    @FunctionalInterface
    public interface WriteObserver { void fileWritten(Path file) throws IOException; }

    /* Creates new artifacts only; never overwrites files in a saved run or cleans a caller-owned folder. */
    public static void write(RunDiagnostics report, Path directory) throws IOException {
        write(report, directory, file -> { });
    }

    public static void write(RunDiagnostics report, Path directory, WriteObserver observer) throws IOException {
        Files.createDirectories(directory);
        Path root = directory.toRealPath();
        for (String name : List.of(CSV_FILE, TEXT_FILE, METADATA_FILE, EVIDENCE_DIRECTORY)) {
            if (Files.exists(root.resolve(name), LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Diagnostic artifact already exists: " + root.resolve(name));
            }
        }
        Map<String, byte[]> artifacts = new LinkedHashMap<>();
        List<String> rows = new ArrayList<>();
        rows.add(CsvCodec.row(HEADER));
        for (int i = 0; i < report.entries().size(); i++) {
            DiagnosticEntry entry = report.entries().get(i);
            List<String> references = new ArrayList<>();
            int channel = 0;
            for (var evidence : entry.evidence().entrySet()) {
                String relative = evidencePath(i + 1, ++channel);
                references.add(evidence.getKey() + ":" + relative);
                artifacts.put(relative, utf8(evidence.getValue()));
            }
            rows.add(guardedRow(List.of(Integer.toString(i + 1), entry.stage(), entry.code(), entry.severity().name(),
                    entry.student(), entry.question(), entry.part(), entry.tester(), entry.source(), entry.detail(),
                    optional(entry.autoFixed()), entry.executionStatus(), entry.gradeStatus(), optional(entry.exitCode()),
                    optional(entry.durationMillis()), optional(entry.outputTruncated()), String.join("\n", references))));
        }
        String records = String.join("\r\n", rows) + "\r\n";
        Map<String, String> meta = metadata(report, artifacts.size());
        meta.put("records", records);
        meta.put("records.sha256", hash(utf8(records)));
        int index = 0;
        for (var artifact : artifacts.entrySet()) {
            String prefix = "artifact." + (++index) + ".";
            meta.put(prefix + "path", artifact.getKey());
            meta.put(prefix + "bytes", Integer.toString(artifact.getValue().length));
            meta.put(prefix + "sha256", hash(artifact.getValue()));
            Path destination = root.resolve(artifact.getKey());
            if (artifact.getKey().startsWith(EVIDENCE_DIRECTORY + "/")) {
                Path evidenceDir = root.resolve(EVIDENCE_DIRECTORY);
                if (!Files.exists(evidenceDir, LinkOption.NOFOLLOW_LINKS)) { Files.createDirectory(evidenceDir); }
                requireOwnedPath(root, EVIDENCE_DIRECTORY, false);
            }
            Files.write(destination, artifact.getValue(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            observer.fileWritten(destination);
        }
        StringBuilder properties = new StringBuilder("# Grading diagnostics schema " + SCHEMA_VERSION + "\n");
        for (var entry : meta.entrySet()) {
            properties.append(entry.getKey()).append('=').append(propertyEscape(entry.getValue())).append('\n');
        }
        Path metadataFile = root.resolve(METADATA_FILE);
        Files.write(metadataFile, utf8(properties.toString()), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        observer.fileWritten(metadataFile);
    }

    /* Checks hashes, byte sizes, record counts and evidence ownership before returning a model. */
    public static RunDiagnostics read(Path directory) throws IOException {
        try {
            return readChecked(directory);
        } catch (IllegalArgumentException | NullPointerException | java.time.DateTimeException e) {
            throw new IOException("Invalid diagnostics in " + directory + ": " + e.getMessage(), e);
        }
    }

    public static void validate(Path directory) throws IOException { read(directory); }

    private static RunDiagnostics readChecked(Path directory) throws IOException {
        Path root = directory.toRealPath();
        Path metadataFile = requireOwnedPath(root, METADATA_FILE, true);
        Properties meta = new UniqueProperties();
        meta.load(new StringReader(Files.readString(metadataFile, StandardCharsets.UTF_8)));
        String schema = required(meta, "schema.version");
        if (!Set.of("1", "2", SCHEMA_VERSION).contains(schema)) {
            throw new IOException("Unsupported diagnostics schema in " + metadataFile);
        }
        boolean embeddedRecords = !schema.equals("1");
        boolean hasTextReport = schema.equals("1") || schema.equals("2");
        int entriesCount = count(meta, "entry.count");
        int artifactCount = count(meta, "artifact.count");
        int baseFields = BASE_KEYS.size() + (embeddedRecords ? 2 : 0);
        int requiredArtifacts = (embeddedRecords ? 0 : 1) + (hasTextReport ? 1 : 0);
        if (artifactCount < requiredArtifacts || meta.size() != baseFields + 3L * artifactCount) {
            throw new IOException("Diagnostic artifact manifest is incomplete or has unexpected fields: " + metadataFile);
        }
        Set<String> expectedKeys = new HashSet<>(BASE_KEYS);
        if (embeddedRecords) {
            expectedKeys.add("records");
            expectedKeys.add("records.sha256");
        }
        Map<String, Path> artifacts = new LinkedHashMap<>();
        for (int i = 1; i <= artifactCount; i++) {
            String prefix = "artifact." + i + ".";
            for (String suffix : List.of("path", "bytes", "sha256")) { expectedKeys.add(prefix + suffix); }
            String relative = required(meta, prefix + "path");
            boolean legacyCsv = !embeddedRecords && relative.equals(CSV_FILE);
            boolean legacyText = hasTextReport && relative.equals(TEXT_FILE);
            boolean evidence = relative.matches("evidence/[0-9]{6,}-[0-9]{6,}\\.txt");
            if (!legacyCsv && !legacyText && !evidence) {
                throw new IOException("Invalid diagnostic artifact path: " + relative);
            }
            Path file = requireOwnedPath(root, relative, true);
            if (artifacts.put(relative, file) != null) { throw new IOException("Duplicate diagnostic artifact: " + relative); }
            long expectedBytes = nonnegativeLong(required(meta, prefix + "bytes"), prefix + "bytes");
            String expectedHash = required(meta, prefix + "sha256");
            if (!expectedHash.matches("[0-9a-f]{64}") || Files.size(file) != expectedBytes
                    || !hash(Files.readAllBytes(file)).equals(expectedHash)) {
                throw new IOException("Diagnostic artifact size or hash mismatch: " + file);
            }
        }
        if (!meta.stringPropertyNames().equals(expectedKeys)) {
            throw new IOException("Unexpected diagnostic metadata fields: " + metadataFile);
        }
        if ((!embeddedRecords && !artifacts.containsKey(CSV_FILE)) || (hasTextReport && !artifacts.containsKey(TEXT_FILE))) {
            throw new IOException("Diagnostic records or text report are missing from the manifest");
        }
        List<List<String>> rows;
        if (embeddedRecords) {
            String records = required(meta, "records");
            if (!hash(utf8(records)).equals(required(meta, "records.sha256"))) {
                throw new IOException("Diagnostic record checksum mismatch: " + metadataFile);
            }
            rows = CsvCodec.parse(records);
        } else {
            rows = CsvCodec.read(artifacts.get(CSV_FILE));
        }
        if (rows.isEmpty() || !rows.get(0).equals(HEADER) || rows.size() - 1 != entriesCount) {
            throw new IOException("Diagnostic record header or count does not match its manifest");
        }
        Set<String> referenced = new HashSet<>();
        if (hasTextReport) {
            referenced.add(TEXT_FILE);
        }
        if (!embeddedRecords) {
            referenced.add(CSV_FILE);
        }
        List<DiagnosticEntry> entries = new ArrayList<>();
        for (int row = 1; row < rows.size(); row++) {
            List<String> cells = new ArrayList<>();
            for (String cell : rows.get(row)) {
                cells.add(unguard(cell));
            }
            if (cells.size() != HEADER.size() || !cells.get(0).equals(Integer.toString(row))) {
                throw new IOException("Invalid diagnostic record " + row);
            }
            Map<String, String> evidence = readEvidence(row, cells.get(16), artifacts, referenced);
            entries.add(new DiagnosticEntry(cells.get(1), cells.get(2), DiagnosticEntry.Severity.valueOf(cells.get(3)),
                    cells.get(4), cells.get(5), cells.get(6), cells.get(7), cells.get(8), cells.get(9),
                    nullableBoolean(cells.get(10)), cells.get(11), cells.get(12), nullableInteger(cells.get(13)),
                    nullableLong(cells.get(14)), nullableBoolean(cells.get(15)), evidence));
        }
        if (!referenced.equals(artifacts.keySet())) {
            throw new IOException("Unassociated diagnostic evidence exists in the manifest");
        }
        validateEvidenceDirectory(root, referenced);
        RunDiagnostics report = new RunDiagnostics(required(meta, "attempt.id"), required(meta, "run.id"),
                RunDiagnostics.Outcome.valueOf(required(meta, "outcome")),
                RunDiagnostics.Coverage.valueOf(required(meta, "coverage")), instant(meta, "started.at"),
                instant(meta, "finished.at"), required(meta, "source"), entries);
        if (!report.entries().equals(entries)) { throw new IOException("Diagnostic records are not in canonical order"); }
        if (hasTextReport) {
            String savedText = Files.readString(artifacts.get(TEXT_FILE), StandardCharsets.UTF_8);
            // Older reports included this availability label as well as the explanatory sentence.
            savedText = savedText.replace("\nCoverage: " + report.coverage().name() + "\n", "\n");
            if (!savedText.equals(DiagnosticsFormatter.format(report))) {
                throw new IOException("Diagnostic text report does not match its structured records");
            }
        }
        return report;
    }

    /** Each record can reference several evidence channels, such as stdout and stderr. */
    private static Map<String, String> readEvidence(int recordNumber, String references,
            Map<String, Path> artifacts, Set<String> referenced) throws IOException {
        Map<String, String> evidence = new LinkedHashMap<>();
        if (references.isEmpty()) {
            return evidence;
        }
        String previousChannel = "";
        String[] channels = references.split("\n", -1);
        for (int index = 0; index < channels.length; index++) {
            String reference = channels[index];
            int colon = reference.indexOf(':');
            if (colon <= 0) {
                throw new IOException("Invalid evidence reference on diagnostic " + recordNumber);
            }
            String channel = reference.substring(0, colon);
            String relativePath = reference.substring(colon + 1);
            if (!channel.matches("[A-Za-z][A-Za-z0-9_.-]*") || channel.compareTo(previousChannel) <= 0
                    || !relativePath.equals(evidencePath(recordNumber, index + 1))
                    || !artifacts.containsKey(relativePath) || !referenced.add(relativePath)) {
                throw new IOException("Invalid evidence association for diagnostic " + recordNumber + ": " + reference);
            }
            previousChannel = channel;
            evidence.put(channel, Files.readString(artifacts.get(relativePath), StandardCharsets.UTF_8));
        }
        return evidence;
    }

    static String evidencePath(int entry, int channel) {
        return String.format(Locale.ROOT, "evidence/%06d-%06d.txt", entry, channel);
    }

    private static Map<String, String> metadata(RunDiagnostics report, int artifacts) {
        Map<String, String> result = new LinkedHashMap<>();
        result.put("schema.version", SCHEMA_VERSION);
        result.put("attempt.id", report.attemptId());
        result.put("run.id", report.runId());
        result.put("outcome", report.outcome().name());
        result.put("coverage", report.coverage().name());
        result.put("started.at", optional(report.startedAt()));
        result.put("finished.at", optional(report.finishedAt()));
        result.put("source", report.source());
        result.put("entry.count", Integer.toString(report.entries().size()));
        result.put("artifact.count", Integer.toString(artifacts));
        return result;
    }

    /* Reject aliases and traversal even when a junction/symlink points back inside the report. */
    private static Path requireOwnedPath(Path root, String relative, boolean file) throws IOException {
        Path candidate = root.resolve(relative).normalize();
        if (!candidate.startsWith(root) || candidate.equals(root)) { throw new IOException("Unsafe diagnostic path: " + relative); }
        Path current = root;
        for (Path segment : root.relativize(candidate)) {
            current = current.resolve(segment);
            if (Files.isSymbolicLink(current) || !current.toRealPath().equals(current)) {
                throw new IOException("Diagnostic artifact path uses an alias: " + current);
            }
        }
        if (file ? !Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)
                : !Files.isDirectory(candidate, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Missing diagnostic " + (file ? "file: " : "directory: ") + candidate);
        }
        return candidate;
    }

    private static void validateEvidenceDirectory(Path root, Set<String> referenced) throws IOException {
        Path directory = root.resolve(EVIDENCE_DIRECTORY);
        Set<String> expected = new HashSet<>(referenced);
        expected.remove(CSV_FILE); expected.remove(TEXT_FILE);
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            if (!expected.isEmpty()) { throw new IOException("Diagnostic evidence directory is missing"); }
            return;
        }
        requireOwnedPath(root, EVIDENCE_DIRECTORY, false);
        Set<String> actual = new HashSet<>();
        var files = FileTree.list(directory);
        for (Path file : files) {
            String relative = EVIDENCE_DIRECTORY + "/" + file.getFileName();
            requireOwnedPath(root, relative, true);
            actual.add(relative);
        }

        if (!actual.equals(expected)) { throw new IOException("Unexpected or missing diagnostic evidence files"); }
    }

    private static String guardedRow(List<String> cells) {
        List<String> guarded = new ArrayList<>();
        for (String value : cells) {
            guarded.add(needsGuard(value) ? "'" + value : value);
        }
        return CsvCodec.row(guarded);
    }

    private static boolean needsGuard(String value) {
        if (value.isEmpty()) { return false; }
        char first = value.charAt(0);
        return "'=+-@".indexOf(first) >= 0 || Character.isWhitespace(first);
    }

    private static String unguard(String value) {
        return value.startsWith("'") && needsGuard(value.substring(1)) ? value.substring(1) : value;
    }

    private static String optional(Object value) { return value == null ? "" : value.toString(); }
    private static String required(Properties meta, String key) throws IOException {
        String value = meta.getProperty(key);
        if (value == null) { throw new IOException("Missing diagnostic metadata field: " + key); }
        return value;
    }
    private static int count(Properties meta, String key) throws IOException {
        long value = nonnegativeLong(required(meta, key), key);
        if (value > Integer.MAX_VALUE) { throw new IOException("Diagnostic count is too large: " + key); }
        return (int) value;
    }
    private static long nonnegativeLong(String value, String field) throws IOException {
        try {
            long number = Long.parseLong(value);
            if (number >= 0) { return number; }
        } catch (NumberFormatException ignored) { }
        throw new IOException("Invalid nonnegative diagnostic value for " + field + ": " + value);
    }
    private static Instant instant(Properties meta, String field) throws IOException {
        String value = required(meta, field);
        return value.isEmpty() ? null : Instant.parse(value);
    }
    private static Boolean nullableBoolean(String value) throws IOException {
        return switch (value) {
            case "" -> null;
            case "true" -> true;
            case "false" -> false;
            default -> throw new IOException("Invalid diagnostic boolean: " + value);
        };
    }
    private static Integer nullableInteger(String value) { return value.isEmpty() ? null : Integer.valueOf(value); }
    private static Long nullableLong(String value) { return value.isEmpty() ? null : Long.valueOf(value); }
    private static byte[] utf8(String text) throws IOException {
        var buffer = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(text));
        byte[] bytes = new byte[buffer.remaining()];
        buffer.get(bytes);
        return bytes;
    }
    private static String hash(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
    private static String propertyEscape(String value) {
        StringBuilder escaped = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            switch (ch) {
                case '\\' -> escaped.append("\\\\");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                case '\f' -> escaped.append("\\f");
                case ' ', '=', ':', '#', '!' -> escaped.append('\\').append(ch);
                default -> escaped.append(ch);
            }
        }
        return escaped.toString();
    }

    private static final class UniqueProperties extends Properties {
        private static final long serialVersionUID = 1L;
        @Override public Object put(Object key, Object value) {
            if (containsKey(key)) { throw new IllegalArgumentException("Duplicate diagnostic metadata field: " + key); }
            return super.put(key, value);
        }
    }
}
