package ui.gui;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import report.diagnostics.DiagnosticEntry;
import report.diagnostics.RunDiagnostics;

/** AI-assisted with Codex: verify filtering and evidence presentation headlessly, without claiming desktop coverage. */
public final class DiagnosticsViewModelTest {
    private static final String STUDENT = "2023-2024-amy.tan.2025";
    private static final Instant START = Instant.parse("2026-10-14T05:00:00Z");
    private static int checks;

    private DiagnosticsViewModelTest() { }

    public static void main(String[] args) {
        Path folder = Path.of(System.getProperty("java.io.tmpdir"), "diagnostics-view-" + UUID.randomUUID());
        String longEvidence = "=literal,\"quoted\"\r\n" + "e".repeat(100_000) + "\noriginal tail";
        DiagnosticEntry batch = DiagnosticEntry.message("PREPARING", "INPUT_WARNING",
                DiagnosticEntry.Severity.WARNING, "batch issue");
        DiagnosticEntry fixed = DiagnosticEntry.builder("ARRANGING", "AUTOFIX", DiagnosticEntry.Severity.INFO)
                .student(STUDENT).autoFixed(true).detail("nested folder moved").build();
        DiagnosticEntry unresolved = DiagnosticEntry.builder("ARRANGING", "MISSING_FILE", DiagnosticEntry.Severity.ERROR)
                .student("ben.lim.2025").autoFixed(false).detail("missing file").build();
        DiagnosticEntry process = DiagnosticEntry.builder("EXECUTION", "TIMEOUT", DiagnosticEntry.Severity.ERROR)
                .student(STUDENT).question("Q1").part("Q1a").tester("Q1aTester").exitCode(-1)
                .durationMillis(1500).outputTruncated(true).executionStatus("TIMEOUT")
                .evidence("stderr", longEvidence).evidence("stdout", "partial stdout").build();
        RunDiagnostics report = report(RunDiagnostics.Outcome.CANCELLED, RunDiagnostics.Coverage.COMPLETE,
                List.of(process, unresolved, batch, fixed));
        DiagnosticsViewModel model = new DiagnosticsViewModel(report, folder, "Most recent attempt report");

        var all = model.rows(null, null, DiagnosticsViewModel.Resolution.ALL);
        check(all.size() == 4 && all.get(0).entry().equals(batch), "default includes batch context and all students in report order");
        check(model.students().equals(List.of(STUDENT, "ben.lim.2025")), "student choices retain exact identifiers without batch sentinel");
        check(model.stages().equals(List.of("PREPARING", "ARRANGING", "EXECUTION")), "stage choices follow report stage order");
        check(model.rows(STUDENT, null, DiagnosticsViewModel.Resolution.ALL).size() == 2, "student filter shows only this exact identity");
        check(model.rows("amy.tan.2025", null, DiagnosticsViewModel.Resolution.ALL).isEmpty(), "filter does not guess archive prefix aliases");
        check(model.rows(null, "ARRANGING", DiagnosticsViewModel.Resolution.ALL).size() == 2, "stage filter includes multiple students");
        var selected = model.rows(STUDENT, "EXECUTION", DiagnosticsViewModel.Resolution.UNKNOWN);
        check(selected.size() == 1 && selected.get(0).entry().equals(process) && selected.get(0).number() == 4,
                "combined filters retain original report numbering");
        check(model.rows(STUDENT, "EXECUTION", DiagnosticsViewModel.Resolution.AUTO_FIXED).isEmpty(),
                "resolution filter cannot classify unknown as fixed");
        check(model.rows(null, null, DiagnosticsViewModel.Resolution.NOT_FIXED).get(0).entry().equals(unresolved),
                "false resolution remains distinct from unknown");
        check(model.rows(null, null, DiagnosticsViewModel.Resolution.UNKNOWN).size() == 2,
                "unknown resolution includes process and batch messages");
        check(DiagnosticsViewModel.resolution(fixed).equals("Auto-fixed")
                && DiagnosticsViewModel.resolution(unresolved).equals("Not auto-fixed")
                && DiagnosticsViewModel.resolution(process).contains("unavailable"), "resolution labels preserve all three states");
        String detail = model.details(selected.get(0));
        check(detail.contains("Record 4") && detail.contains("Exit code: -1") && detail.contains("Duration (ms): 1500"),
                "selected details retain numeric phase data");
        check(detail.contains(longEvidence) && detail.contains("partial stdout"), "detail preserves every captured byte of long evidence text");
        check(detail.contains("Captured output truncated: true") && detail.contains("Automatically fixed: Unavailable"),
                "capture truncation and unknown resolution remain visible");
        String absent = model.details(all.get(0));
        check(absent.contains("Exit code: Unavailable") && absent.contains("Duration (ms): Unavailable")
                && absent.contains("Captured output truncated: Unavailable"), "absent numeric metadata never becomes zero or false");
        check(model.context().contains("Most recent attempt report") && model.context().contains(folder.toAbsolutePath().toString())
                && model.context().contains("Outcome: CANCELLED") && model.context().contains("Coverage: COMPLETE"),
                "attempt context clearly distinguishes terminal outcome from evidence coverage");
        check(model.context().contains("4 diagnostic records") && model.context().contains("2 students referenced")
                && !model.context().contains("No warnings or errors were recorded."), "counts describe full report independent of filters");
        check(report.entries().size() == 4 && model.rows(null, null, DiagnosticsViewModel.Resolution.ALL).equals(all),
                "filtering and details cannot mutate report or default selection");
        boolean immutable = false;
        try { all.clear(); } catch (UnsupportedOperationException expected) { immutable = true; }
        check(immutable, "presentation rows are immutable");

        DiagnosticsViewModel clean = new DiagnosticsViewModel(report(RunDiagnostics.Outcome.COMPLETED,
                RunDiagnostics.Coverage.COMPLETE, List.of()), folder, "Selected saved run fixture");
        check(clean.context().contains("No warnings or errors were recorded."), "complete empty report is described accurately");
        DiagnosticsViewModel legacy = new DiagnosticsViewModel(RunDiagnostics.unavailable("old-run", "old-source"),
                folder, "Selected saved run old-run");
        check(legacy.context().contains("UNAVAILABLE") && legacy.context().contains("do not establish that this run was clean")
                && !legacy.context().contains("No warnings or errors were recorded."), "legacy report never appears clean");
        check(legacy.rows(null, null, DiagnosticsViewModel.Resolution.ALL).isEmpty(), "legacy absence is not fabricated into issue records");
        DiagnosticsViewModel partial = new DiagnosticsViewModel(report(RunDiagnostics.Outcome.FAILED,
                RunDiagnostics.Coverage.PARTIAL, List.of()), folder, "Most recent attempt report");
        check(partial.context().contains("Evidence is partial") && partial.context().contains("Outcome: FAILED")
                && !partial.context().contains("No warnings or errors were recorded."), "partial coverage does not imply clean failure");
        check(!Files.exists(folder), "read-only presentation creates no artifacts");
        Path saved = folder.resolve("saved-run");
        Path linked = folder.resolve(".attempts").resolve("linked-report");
        check(GraderGui.separateAttemptReport(saved, saved) == null,
                "normal success keeps only the selected run report and clears stale attempt context");
        check(GraderGui.separateAttemptReport(saved.resolve(".").toAbsolutePath(), saved) == null,
                "equivalent callback path does not create a second report choice");
        check(GraderGui.separateAttemptReport(linked, saved).equals(linked),
                "successful publication retains a separate post-publication operational report");
        check(GraderGui.separateAttemptReport(null, saved) == null,
                "success without a callback cannot retain a stale failed attempt");
        System.out.println("DiagnosticsViewModelTest: " + checks + " checks passed (headless presentation only).");
    }

    private static RunDiagnostics report(RunDiagnostics.Outcome outcome, RunDiagnostics.Coverage coverage,
            List<DiagnosticEntry> entries) {
        return new RunDiagnostics("attempt-fixture", "", outcome, coverage, START, START.plusSeconds(2), "fixture-source", entries);
    }

    private static void check(boolean passed, String message) {
        if (!passed) { throw new AssertionError(message); }
        checks++;
    }
}
