package report.diagnostics;

import java.util.*;
import java.time.Instant;

/** AI-assisted with Codex: exercise snapshot isolation, ordering and unavailable-value semantics. */
public final class DiagnosticsModelTest {
    private static int checks;
    private static final Instant START = Instant.parse("2026-10-14T01:00:00Z");

    public static void main(String[] args) {
        Map<String, String> source = new HashMap<>();
        source.put("stderr", "original\r\n");
        DiagnosticEntry error = DiagnosticEntry.builder("TESTING", "RUNTIME_ERROR", DiagnosticEntry.Severity.ERROR)
                .student("student").part("Q1a").executionStatus("RUNTIME_ERROR").gradeStatus("RUNTIME_ERROR")
                .durationMillis(12L).exitCode(1).outputTruncated(false).evidence(source).build();
        source.put("stderr", "changed");
        check(error.evidence().get("stderr").equals("original\r\n"), "evidence copied exactly");
        rejects(() -> error.evidence().put("stdout", "x"), "evidence immutable");
        DiagnosticEntry fixed = DiagnosticEntry.builder("ARRANGING", "MISSING_HEADER", DiagnosticEntry.Severity.INFO)
                .student("student").autoFixed(true).detail("fixed\nheader").build();
        DiagnosticEntry warning = DiagnosticEntry.message("PREPARING", "ROSTER_MISSING", DiagnosticEntry.Severity.WARNING, "missing");
        check(warning.exitCode() == null && warning.durationMillis() == null && warning.autoFixed() == null
                && warning.outputTruncated() == null, "unknown is not zero or false");
        List<DiagnosticEntry> sourceEntries = new ArrayList<>(List.of(error, fixed, warning));
        RunDiagnostics report = new RunDiagnostics("attempt", null, RunDiagnostics.Outcome.COMPLETED,
                RunDiagnostics.Coverage.COMPLETE, START, START.plusSeconds(1), "source", sourceEntries);
        sourceEntries.clear();
        check(report.entries().equals(List.of(warning, fixed, error)), "snapshot sorted by lifecycle, independent of source");
        rejects(() -> report.entries().clear(), "entries immutable");
        check(report.affectedStudents().size() == 1, "distinct students exclude batch warning");
        check(report.severityCounts().get(DiagnosticEntry.Severity.ERROR) == 1L, "severity count");
        check(report.codeCounts().get("MISSING_HEADER") == 1L, "code count");
        check(report.withRunId("saved-2").runId().equals("saved-2") && report.runId().isEmpty(), "run identity rebinding immutable");
        check(report.withOutcome(RunDiagnostics.Outcome.CANCELLED, START.plusSeconds(2)).outcome()
                == RunDiagnostics.Outcome.CANCELLED, "terminal snapshot helper");
        check(error.toBuilder().detail("extra").build().evidence().equals(error.evidence()), "builder retains evidence");
        RunDiagnostics reordered = new RunDiagnostics("attempt", "", report.outcome(), report.coverage(), START,
                START.plusSeconds(1), "source", List.of(fixed, error, warning));
        check(reordered.equals(report), "worker completion order cannot change snapshot");
        DiagnosticEntry otherEvidence = error.toBuilder().evidence("stderr", "another").build();
        check(DiagnosticEntry.ordering().compare(error, otherEvidence) != 0, "ordering includes evidence content");
        rejects(() -> error.toBuilder().durationMillis(-1).build(), "negative duration rejected");
        rejects(() -> error.toBuilder().evidence("../outside", "x").build(), "unsafe channel rejected");
        rejects(() -> new RunDiagnostics("", "", report.outcome(), report.coverage(), START, START, "", List.of()), "blank attempt rejected");
        rejects(() -> new RunDiagnostics("a", "", report.outcome(), report.coverage(), START, null, "", List.of()), "terminal finish required");
        rejects(() -> new RunDiagnostics("a", "", report.outcome(), report.coverage(), START, START.minusSeconds(1), "", List.of()), "reversed time rejected");
        RunDiagnostics empty = new RunDiagnostics("a", "", RunDiagnostics.Outcome.RUNNING,
                RunDiagnostics.Coverage.UNAVAILABLE, START, null, "", List.of());
        boolean allSeverityCountsZero = true;
        for (var n : empty.severityCounts().values()) {
            if (!(n == 0)) {
                allSeverityCountsZero = false;
                break;
            }
        }
        check(empty.entries().isEmpty() && allSeverityCountsZero, "empty unavailable remains explicit");
        RunDiagnostics legacy = RunDiagnostics.unavailable("old-run", "legacy source");
        check(legacy.attemptId().isEmpty() && legacy.startedAt() == null && legacy.finishedAt() == null,
                "legacy report never fabricates attempt identity or exact timestamps");
        check(legacy.coverage() == RunDiagnostics.Coverage.UNAVAILABLE && legacy.runId().equals("old-run"), "legacy run remains identified");
        System.out.println("DiagnosticsModelTest: " + checks + " checks passed.");
    }

    private static void check(boolean valid, String message) { checks++; if (!valid) { throw new AssertionError(message); } }
    private static void rejects(Runnable action, String message) {
        try { action.run(); } catch (IllegalArgumentException | UnsupportedOperationException expected) { checks++; return; }
        throw new AssertionError(message);
    }
}
