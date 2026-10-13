package ui.cli;

import grading.GradeStatus;
import grading.GradingRun;
import grading.PartResult;
import grading.QuestionResult;
import grading.ResultStore;
import grading.StudentResult;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import report.diagnostics.DiagnosticEntry;
import report.diagnostics.DiagnosticsIO;
import report.diagnostics.RunDiagnostics;

/** AI-assisted with Codex: real saved bundles are inspected without invoking grading or changing artifacts. */
public final class DiagnosticsCliTest {
    private static final Instant START = Instant.parse("2026-10-14T04:00:00Z");
    private static final String STUDENT = "2023-2024-amy.tan.2025";
    private static int checks;

    private DiagnosticsCliTest() { }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("diagnostics-cli-");
        Path results = root.resolve("results");
        Path config = Files.writeString(root.resolve("app.properties"),
                "results.dir=" + results.toString().replace('\\', '/') + "\n", StandardCharsets.UTF_8);
        ResultStore store = new ResultStore(results);
        Path legacy = store.save(run("20261014-120001"));
        Path clean = store.save(run("20261014-120002"), null,
                report("20261014-120002", RunDiagnostics.Outcome.COMPLETED, List.of()));
        List<DiagnosticEntry> entries = List.of(
                DiagnosticEntry.message("PREPARING", "BATCH_NOTE", DiagnosticEntry.Severity.INFO, "batch context"),
                DiagnosticEntry.builder("ARRANGING", "FIX_APPLIED", DiagnosticEntry.Severity.WARNING)
                        .student(STUDENT).detail("fixed nested folder").autoFixed(true).build(),
                DiagnosticEntry.builder("EXECUTION", "TESTER_FAILED", DiagnosticEntry.Severity.ERROR)
                        .student(STUDENT).question("Q1").part("Q1a").tester("Q1aTester")
                        .executionStatus("RUNTIME_ERROR").gradeStatus("RUNTIME_ERROR").exitCode(7)
                        .durationMillis(1234).outputTruncated(true).detail("failure detail")
                        .evidence("stdout", "=literal stdout\n").evidence("stderr", "stderr tail\n").build(),
                DiagnosticEntry.builder("GRADING", "OTHER_STUDENT", DiagnosticEntry.Severity.INFO)
                        .student("ben.lim.2025").detail("other detail").build());
        Path full = store.save(run("20261014-120003"), null,
                report("20261014-120003", RunDiagnostics.Outcome.COMPLETED, entries));
        Path attempt = root.resolve("attempts").resolve("failed-attempt");
        DiagnosticsIO.write(report("", RunDiagnostics.Outcome.FAILED, entries), attempt);
        Path cancelled = root.resolve("attempts").resolve("cancelled-attempt");
        DiagnosticsIO.write(report("", RunDiagnostics.Outcome.CANCELLED, entries), cancelled);
        Map<String, String> before = snapshot(root);

        Result latest = invoke(config, "diagnostics");
        check(latest.code() == 0 && latest.err().isEmpty(), "latest report loads successfully");
        check(latest.out().contains("Saved run: 20261014-120003")
                && latest.out().contains(full.toAbsolutePath().toString()), "latest report names run and artifact folder");
        check(latest.out().contains("4 diagnostic records") && latest.out().contains("TESTER_FAILED")
                && latest.out().contains("Captured output truncated: true"), "summary includes counts and capture status");
        check(!latest.out().contains("=literal stdout") && latest.out().contains("evidence/000003-000001.txt"),
                "default references evidence without dumping streams");

        Result selected = invoke(config, "diagnostics", "--run", clean.getFileName().toString());
        check(selected.code() == 0 && selected.out().contains("Saved run: 20261014-120002"), "selected run id is honored");
        check(selected.out().contains("No warnings or errors were recorded.")
                && selected.out().contains("Coverage: COMPLETE"), "complete empty report is explicitly clean");
        Result old = invoke(config, "diagnostics", "--run", legacy.toString());
        check(old.code() == 0 && old.out().contains("Coverage: UNAVAILABLE")
                && old.out().contains("Missing records do not establish"), "legacy report honestly states missing capture");
        check(!old.out().contains("No warnings or errors were recorded."), "unavailable report is never described as clean");

        Result filtered = invoke(config, "diagnostics", "--student", STUDENT.toUpperCase(), "--details");
        check(filtered.code() == 0 && filtered.out().contains("FIX_APPLIED") && filtered.out().contains("TESTER_FAILED"),
                "exact case-insensitive student filter selects all their records");
        check(!filtered.out().contains("other detail") && !filtered.out().contains("batch context"),
                "student filter omits other students and batch record content");
        check(filtered.out().contains("=literal stdout\n") && filtered.out().contains("stderr tail\n")
                && filtered.out().contains("Exit code: 7") && filtered.out().contains("Duration (ms): 1234"),
                "details preserve original streams and numeric execution data");
        check(filtered.out().contains("evidence/000003-000001.txt")
                && !filtered.out().contains("evidence/000002-000001.txt"), "filter preserves original evidence filenames");
        Result noMatch = invoke(config, "diagnostics", "--student", "amy.tan.2025");
        check(noMatch.code() == 0 && noMatch.out().contains("No diagnostic records match")
                && !noMatch.out().contains("fixed nested folder"), "archive prefix is not silently removed for filtering");
        check(invoke(config, "diagnostics", "--student", "unknown").out().contains("does not establish"),
                "empty filtered result avoids false cleanliness claim");

        Path invalidConfig = root.resolve("nonexistent-config.properties");
        Result direct = invoke(invalidConfig, "diagnostics", "--attempt", attempt.toString(), "--details");
        check(direct.code() == 0 && direct.out().contains("Outcome: FAILED")
                && direct.out().contains("Saved run: None"), "direct failed attempt does not read config or grades");
        check(direct.out().contains("=literal stdout"), "direct attempt includes bounded evidence on request");
        check(invoke(invalidConfig, "diagnostics", "--attempt", cancelled.toString()).out().contains("Outcome: CANCELLED"),
                "cancelled attempt retains its context");
        check(invoke(invalidConfig, "diagnostics").code() == 1, "saved lookup still requires config");
        check(invoke(config, "diagnostics", "--run", "missing-run").code() == 1, "missing run is an operational error");
        Result missing = invoke(invalidConfig, "diagnostics", "--attempt", root.resolve("missing-attempt").toString());
        check(missing.code() == 1 && missing.out().isEmpty() && !missing.err().isBlank(), "missing attempt fails on stderr");
        check(invoke(config, "diagnostics", "--section", "G9").out().contains("--section only affects analytics"),
                "analytics filter cannot silently restrict diagnostics");

        for (String[] bad : List.of(new String[]{"report", "--details"},
                new String[]{"run", "--student", STUDENT}, new String[]{"menu", "--attempt", attempt.toString()},
                new String[]{"diagnostics", "--run", "id", "--attempt", attempt.toString()},
                new String[]{"diagnostics", "extra"}, new String[]{"diagnostics", "--student"},
                new String[]{"diagnostics", "--student", " "}, new String[]{"diagnostics", "--attempt", " "},
                new String[]{"diagnostics", "--template", "irrelevant.csv"})) {
            Result rejected = invoke(config, bad);
            check(rejected.code() == 2 && rejected.err().contains("Error:"), "usage rejected: " + Arrays.toString(bad));
        }
        check(Arrays.equals(LaunchArguments.forBatch(new String[]{"diagnostics"}), new String[]{"diagnostics"}),
                "legacy launcher recognizes standalone diagnostics command");
        check(Arrays.equals(LaunchArguments.forBatch(new String[]{"--attempt", attempt.toString(), "diagnostics"}),
                new String[]{"--attempt", attempt.toString(), "diagnostics"}), "launcher preserves direct-attempt command");
        var originalIn = System.in;
        try {
            System.setIn(new ByteArrayInputStream("11\n\n0\n".getBytes(StandardCharsets.UTF_8)));
            Result menu = invoke(config, "menu");
            check(menu.code() == 0 && menu.out().contains("View saved diagnostics") && menu.out().contains("TESTER_FAILED"),
                    "interactive menu opens the saved report");
        } finally { System.setIn(originalIn); }
        check(before.equals(snapshot(root)), "all read commands leave grades, diagnostics, inputs and file inventory unchanged");

        Path corrupt = root.resolve("corrupt");
        DiagnosticsIO.write(report("", RunDiagnostics.Outcome.FAILED, entries), corrupt);
        Files.writeString(corrupt.resolve(DiagnosticsIO.CSV_FILE), "corrupted\n", StandardCharsets.UTF_8);
        Result corrupted = invoke(invalidConfig, "diagnostics", "--attempt", corrupt.toString());
        check(corrupted.code() == 1 && !corrupted.err().isBlank() && corrupted.out().isEmpty(),
                "invalid artifact cannot become an empty clean report");
        System.out.println("DiagnosticsCliTest: " + checks + " checks passed.");
    }

    private static GradingRun run(String id) {
        return new GradingRun(id, LocalDateTime.of(2026, 10, 14, 12, 0), "fixture-source",
                List.of(student(STUDENT), student("ben.lim.2025")));
    }

    private static StudentResult student(String username) {
        PartResult part = new PartResult("Q1a", "Q1", "Q1aTester", 20, 10, GradeStatus.PARTIAL,
                List.of(), List.of(), "");
        return new StudentResult(username, "G1", List.of(new QuestionResult("Q1", 1, List.of(part))),
                0, List.of(), List.of());
    }

    private static RunDiagnostics report(String runId, RunDiagnostics.Outcome outcome, List<DiagnosticEntry> entries) {
        return new RunDiagnostics("attempt-fixture", runId, outcome, RunDiagnostics.Coverage.COMPLETE,
                START, START.plusSeconds(2), "fixture-source", entries);
    }

    private static Result invoke(Path config, String... arguments) {
        List<String> args = new ArrayList<>(List.of("--config", config.toString()));
        args.addAll(List.of(arguments));
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        try (PrintStream out = new PrintStream(stdout, true, StandardCharsets.UTF_8);
                PrintStream err = new PrintStream(stderr, true, StandardCharsets.UTF_8)) {
            int code = new GraderCli(out, err).execute(args.toArray(String[]::new));
            return new Result(code, stdout.toString(StandardCharsets.UTF_8), stderr.toString(StandardCharsets.UTF_8));
        }
    }

    private static Map<String, String> snapshot(Path root) throws Exception {
        Map<String, String> hashes = new TreeMap<>();
        try (var paths = Files.walk(root)) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                hashes.put(root.relativize(path).toString(), HexFormat.of().formatHex(
                        MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))));
            }
        }
        return hashes;
    }

    private record Result(int code, String out, String err) { }

    private static void check(boolean passed, String message) {
        if (!passed) { throw new AssertionError(message); }
        checks++;
    }
}
