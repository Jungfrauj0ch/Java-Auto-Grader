package report.diagnostics;

import java.util.*;
import csv.CsvCodec;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Instant;

/** AI-assisted with Codex: exact evidence, honest summaries and adversarial saved-artifact checks. */
public final class DiagnosticsIOTest {
    private static int checks;
    private static final Instant START = Instant.parse("2026-10-14T02:03:04.123456Z");

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("diagnostics-io-test-");
        try {
            roundTrip(root.resolve("roundtrip"));
            deterministic(root.resolve("deterministic"));
            cleanAndLegacy(root.resolve("clean"));
            missingAndCorrupt(root.resolve("corrupt"));
            unsafeAssociations(root.resolve("associations"));
            writingFailures(root.resolve("failure"));
            System.out.println("DiagnosticsIOTest: " + checks + " checks passed.");
        } finally {
            try (var files = Files.walk(root)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) { Files.deleteIfExists(file); }
            }
        }
    }

    private static RunDiagnostics sample() {
        DiagnosticEntry error = DiagnosticEntry.builder("EXECUTION", "RUNTIME_ERROR", DiagnosticEntry.Severity.ERROR)
                .student("../../Zo\u00eb\u674e").question("Q1").part("Q1a").tester("Q1aTester")
                .source("C:\\original\\student.zip").detail("=1+1\r\nsecond, \"quoted\"\rold\nline")
                .autoFixed(false).executionStatus("RUNTIME_ERROR").gradeStatus("RUNTIME_ERROR")
                .exitCode(-1).durationMillis(123L).outputTruncated(true)
                .evidence("stdout", "x".repeat(70000) + "\r\nend")
                .evidence("stderr", "\u674e: original error\n\"quoted\"\r\n").evidence("compiler", "").build();
        DiagnosticEntry fixed = DiagnosticEntry.builder("ARRANGING", "MISSING_HEADER", DiagnosticEntry.Severity.INFO)
                .student("../../Zo\u00eb\u674e").autoFixed(true).detail("'literal\t@formula").build();
        DiagnosticEntry warning = DiagnosticEntry.message("PREPARING", "ROSTER_MISSING", DiagnosticEntry.Severity.WARNING,
                "  \t=SUM(A1)\nno roster");
        return new RunDiagnostics("attempt:1\nsecond", "run-2", RunDiagnostics.Outcome.COMPLETED,
                RunDiagnostics.Coverage.COMPLETE, START, START.plusMillis(125), " source:=#!\\\r\n\u674e ",
                List.of(error, warning, fixed));
    }

    private static void roundTrip(Path dir) throws Exception {
        RunDiagnostics report = sample();
        List<Path> writes = new ArrayList<>();
        DiagnosticsIO.write(report, dir, writes::add);
        RunDiagnostics loaded = DiagnosticsIO.read(dir);
        check(loaded.equals(report), "all fields and original bounded evidence round trip");
        check(writes.get(writes.size() - 1).getFileName().toString().equals(DiagnosticsIO.METADATA_FILE), "manifest written last");
        check(writes.size() == 5, "every text/evidence/metadata artifact observed");
        check(!Files.exists(dir.resolve(DiagnosticsIO.CSV_FILE)), "new reports do not generate diagnostics.csv");
        check(loaded.entries().get(2).evidence().get("stdout").length() > 65536, "diagnostic output bypasses grading 64KiB cap");
        check(loaded.entries().get(2).evidence().get("stderr").equals(report.entries().get(2).evidence().get("stderr")),
                "large stdout never consumes stderr evidence");
        Properties metadata = new Properties();
        try (Reader reader = Files.newBufferedReader(dir.resolve(DiagnosticsIO.METADATA_FILE), StandardCharsets.UTF_8)) {
            metadata.load(reader);
        }
        List<List<String>> csv = CsvCodec.parse(metadata.getProperty("records"));
        check(csv.get(3).get(9).startsWith("'=1+1"), "formula-looking detail is spreadsheet guarded");
        check(csv.get(2).get(9).startsWith("''literal"), "original apostrophe gets a reversible guard");
        check(csv.get(1).get(9).startsWith("'  \t="), "leading whitespace formula is guarded");
        check(csv.get(3).get(13).equals("'-1"), "numeric-looking negative field remains reversibly encoded");
        try (var evidence = Files.list(dir.resolve("evidence"))) {
            check(evidence.allMatch(p -> p.getFileName().toString().matches("[0-9]{6}-[0-9]{6}\\.txt")), "student names never form evidence paths");
        }
        String summary = Files.readString(dir.resolve(DiagnosticsIO.TEXT_FILE));
        check(summary.contains("3 diagnostic records: 1 error, 1 warning, 1 informational; 1 students referenced"), "counts refer to records and distinct student identities");
        check(summary.contains("Automatic fixes recorded: 1"), "automatic fixes counted separately");
        check(summary.contains("same problem"), "record counts are not advertised as unique root causes");
        String details = DiagnosticsFormatter.entryDetails(loaded.entries().get(2));
        check(details.contains(loaded.entries().get(2).evidence().get("stderr")), "selected view includes exact stderr contents");
        check(details.contains("Captured output truncated: true"), "selected view labels capture bounds");
        check(DiagnosticsFormatter.entryDetails(loaded.entries().get(0)).contains("Exit code: Unavailable"), "unavailable metadata not rendered zero");
        String filtered = DiagnosticsFormatter.format(loaded, e -> e.severity() == DiagnosticEntry.Severity.ERROR);
        check(filtered.contains("[3] ERROR") && filtered.contains("evidence/000003-000001.txt")
                && !filtered.contains("[1] WARNING"), "filtered report retains original entry and evidence numbering");
        check(filtered.contains("Showing 1 of 3 diagnostic records"), "filtered display does not mislabel full counts");
        DiagnosticsIO.validate(dir);
        check(true, "validation succeeds for complete report");
    }

    private static void deterministic(Path root) throws Exception {
        RunDiagnostics one = sample();
        List<DiagnosticEntry> reverse = new ArrayList<>(one.entries());
        java.util.Collections.reverse(reverse);
        RunDiagnostics two = new RunDiagnostics(one.attemptId(), one.runId(), one.outcome(), one.coverage(), one.startedAt(),
                one.finishedAt(), one.source(), reverse);
        Path first = root.resolve("one"), second = root.resolve("two");
        DiagnosticsIO.write(one, first);
        DiagnosticsIO.write(two, second);
        try (var paths = Files.walk(first)) {
            for (Path file : paths.filter(Files::isRegularFile).toList()) {
                check(Files.mismatch(file, second.resolve(first.relativize(file))) == -1, "stable bytes across worker order: " + file.getFileName());
            }
        }
    }

    private static void cleanAndLegacy(Path root) throws Exception {
        RunDiagnostics clean = new RunDiagnostics("clean", "run", RunDiagnostics.Outcome.COMPLETED,
                RunDiagnostics.Coverage.COMPLETE, START, START, "", List.of());
        DiagnosticsIO.write(clean, root.resolve("complete"));
        check(DiagnosticsIO.read(root.resolve("complete")).equals(clean), "empty complete report round trip");
        check(DiagnosticsFormatter.format(clean).contains("No warnings or errors were recorded."), "clean report explicitly says no recorded problems");
        check(DiagnosticsFormatter.format(clean).contains("No diagnostic records were captured."), "empty record set explicit");
        RunDiagnostics unavailable = RunDiagnostics.unavailable("old", "legacy");
        DiagnosticsIO.write(unavailable, root.resolve("unavailable"));
        check(DiagnosticsIO.read(root.resolve("unavailable")).equals(unavailable), "legacy unavailable fields round trip without invented timestamps");
        check(!DiagnosticsFormatter.format(unavailable).contains("No warnings or errors"), "unavailable never described as clean");
        check(DiagnosticsFormatter.format(clean.withCoverage(RunDiagnostics.Coverage.PARTIAL)).contains("Evidence is partial"), "partial evidence explicit");
        Path legacy = root.resolve("legacy-schema");
        DiagnosticsIO.write(sample(), legacy);
        makeLegacyReport(legacy);
        check(DiagnosticsIO.read(legacy).equals(sample()), "older CSV-based diagnostic reports remain readable");
    }

    private static void missingAndCorrupt(Path root) throws Exception {
        int number = 0;
        for (String file : List.of(DiagnosticsIO.TEXT_FILE, DiagnosticsIO.METADATA_FILE,
                "evidence/000003-000003.txt")) {
            Path dir = root.resolve("missing-" + number++);
            DiagnosticsIO.write(sample(), dir);
            Files.delete(dir.resolve(file));
            rejects(() -> DiagnosticsIO.read(dir), "missing artifact rejected: " + file);
        }
        Path bytes = root.resolve("bytes");
        DiagnosticsIO.write(sample(), bytes);
        Files.writeString(bytes.resolve("evidence/000003-000003.txt"), "tampered");
        rejects(() -> DiagnosticsIO.read(bytes), "modified evidence bytes rejected");
        for (Map.Entry<String, String> edit : Map.of("schema.version", "99", "entry.count", "900", "finished.at", "not-an-instant",
                "coverage", "UNKNOWN", "artifact.count", "2147483647", "records.sha256", "invalid").entrySet()) {
            Path dir = root.resolve("meta-" + edit.getKey());
            DiagnosticsIO.write(sample(), dir);
            editMeta(dir, meta -> meta.setProperty(edit.getKey(), edit.getValue()));
            rejects(() -> DiagnosticsIO.read(dir), "invalid metadata rejected: " + edit.getKey());
        }
        Path duplicate = root.resolve("duplicate");
        DiagnosticsIO.write(sample(), duplicate);
        Files.writeString(duplicate.resolve(DiagnosticsIO.METADATA_FILE), "schema.version=1\n", StandardOpenOption.APPEND);
        rejects(() -> DiagnosticsIO.read(duplicate), "duplicate manifest keys rejected");
        Path summary = root.resolve("summary");
        DiagnosticsIO.write(sample(), summary);
        Files.writeString(summary.resolve(DiagnosticsIO.TEXT_FILE), "all clean");
        rehash(summary, DiagnosticsIO.TEXT_FILE);
        rejects(() -> DiagnosticsIO.read(summary), "summary mismatch rejected even with matching hash");
        Path bool = root.resolve("boolean");
        DiagnosticsIO.write(sample(), bool);
        editRecords(bool, rows -> rows.get(3).set(15, "unknown"));
        rejects(() -> DiagnosticsIO.read(bool), "invalid boolean rejected instead of false");
    }

    private static void unsafeAssociations(Path root) throws Exception {
        Path traversal = root.resolve("traversal");
        DiagnosticsIO.write(sample(), traversal);
        editMeta(traversal, meta -> meta.setProperty("artifact.3.path", "../outside.txt"));
        rejects(() -> DiagnosticsIO.read(traversal), "manifest traversal rejected");
        Path swapped = root.resolve("swapped");
        DiagnosticsIO.write(sample(), swapped);
        editRecords(swapped, rows -> rows.get(3).set(16, rows.get(3).get(16).replace("000003-000001", "000003-000002")));
        rejects(() -> DiagnosticsIO.read(swapped), "channel/file reassignment rejected even with valid artifact hashes");
        Path omitted = root.resolve("unassociated");
        DiagnosticsIO.write(sample(), omitted);
        editRecords(omitted, rows -> rows.get(3).set(16, ""));
        rejects(() -> DiagnosticsIO.read(omitted), "unassociated evidence rejected");
        Path extra = root.resolve("extra");
        DiagnosticsIO.write(sample(), extra);
        Files.writeString(extra.resolve("evidence/extra.txt"), "unlisted");
        rejects(() -> DiagnosticsIO.read(extra), "unlisted evidence file rejected");
        Path link = root.resolve("symlink");
        DiagnosticsIO.write(sample(), link);
        Path original = link.resolve("evidence/000003-000003.txt");
        Path target = root.resolve("outside-evidence.txt");
        Files.move(original, target);
        try {
            Files.createSymbolicLink(original, target);
            rejects(() -> DiagnosticsIO.read(link), "symlink evidence rejected despite matching contents");
        } catch (UnsupportedOperationException | java.nio.file.FileSystemException unavailable) {
            Files.move(target, original);
            System.out.println("DiagnosticsIOTest: symlink creation unavailable; lexical path/association checks still exercised.");
        }
    }

    private static void writingFailures(Path root) throws Exception {
        Path existing = root.resolve("existing");
        DiagnosticsIO.write(sample(), existing);
        byte[] before = Files.readAllBytes(existing.resolve(DiagnosticsIO.METADATA_FILE));
        rejects(() -> DiagnosticsIO.write(sample().withRunId("different"), existing), "writer refuses existing report");
        check(Arrays.equals(before, Files.readAllBytes(existing.resolve(DiagnosticsIO.METADATA_FILE))), "overwrite refusal preserves source bytes");
        IOException failure = new IOException("observer failure");
        Path partial = root.resolve("partial");
        try {
            DiagnosticsIO.write(sample(), partial, file -> { if (file.getFileName().toString().equals(DiagnosticsIO.TEXT_FILE)) { throw failure; } });
            throw new AssertionError("expected observer failure");
        } catch (IOException actual) { check(actual == failure, "original publication failure propagated"); }
        rejects(() -> DiagnosticsIO.read(partial), "incomplete write has no readable manifest");
    }

    private static void editRecords(Path directory, java.util.function.Consumer<List<List<String>>> edit) throws Exception {
        Path file = directory.resolve(DiagnosticsIO.METADATA_FILE);
        Properties metadata = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            metadata.load(reader);
        }
        List<List<String>> rows = new ArrayList<>();
        for (List<String> row : CsvCodec.parse(metadata.getProperty("records"))) {
            rows.add(new ArrayList<>(row));
        }
        edit.accept(rows);
        List<String> lines = new ArrayList<>();
        for (List<String> row : rows) {
            lines.add(CsvCodec.row(row));
        }
        String records = String.join("\r\n", lines) + "\r\n";
        metadata.setProperty("records", records);
        metadata.setProperty("records.sha256", HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(records.getBytes(StandardCharsets.UTF_8))));
        try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            metadata.store(writer, "Edited records fixture");
        }
    }

    public static void makeLegacyReport(Path directory) throws IOException {
        Path file = directory.resolve(DiagnosticsIO.METADATA_FILE);
        Properties metadata = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            metadata.load(reader);
        }
        byte[] records = ((String) metadata.remove("records")).getBytes(StandardCharsets.UTF_8);
        metadata.remove("records.sha256");
        Files.write(directory.resolve(DiagnosticsIO.CSV_FILE), records);
        int index = Integer.parseInt(metadata.getProperty("artifact.count")) + 1;
        metadata.setProperty("schema.version", "1");
        metadata.setProperty("artifact.count", Integer.toString(index));
        metadata.setProperty("artifact." + index + ".path", DiagnosticsIO.CSV_FILE);
        metadata.setProperty("artifact." + index + ".bytes", Integer.toString(records.length));
        try {
            metadata.setProperty("artifact." + index + ".sha256", HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(records)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
        try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            metadata.store(writer, "Legacy diagnostic fixture");
        }
    }

    private static void rehash(Path directory, String relative) throws Exception {
        byte[] bytes = Files.readAllBytes(directory.resolve(relative));
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        editMeta(directory, meta -> {
            for (String key : meta.stringPropertyNames()) {
                if (key.endsWith(".path") && meta.getProperty(key).equals(relative)) {
                    String prefix = key.substring(0, key.length() - 4);
                    meta.setProperty(prefix + "bytes", Integer.toString(bytes.length));
                    meta.setProperty(prefix + "sha256", hash);
                    return;
                }
            }
            throw new AssertionError("artifact not in manifest");
        });
    }

    private static void editMeta(Path directory, java.util.function.Consumer<Properties> edit) throws IOException {
        Properties meta = new Properties();
        Path path = directory.resolve(DiagnosticsIO.METADATA_FILE);
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) { meta.load(reader); }
        edit.accept(meta);
        try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) { meta.store(writer, "edited fixture"); }
    }
    private static void check(boolean valid, String message) { checks++; if (!valid) { throw new AssertionError(message); } }
    @FunctionalInterface private interface Attempt { void run() throws Exception; }
    private static void rejects(Attempt action, String message) throws Exception {
        try { action.run(); } catch (IOException expected) { checks++; return; }
        throw new AssertionError(message);
    }
}
