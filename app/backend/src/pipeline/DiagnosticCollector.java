package pipeline;

import grading.StudentResult;
import grading.TesterSpec;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import model.Anomaly;
import model.ExecutionResult;
import model.ExecutionStatus;
import model.Submission;
import report.diagnostics.DiagnosticEntry;
import report.diagnostics.DiagnosticEntry.Severity;
import report.diagnostics.RunDiagnostics;

/** AI-assisted with Codex: per-attempt, synchronized evidence capture independent of scoring and presentation. */
final class DiagnosticCollector {
    private final String attemptId = UUID.randomUUID().toString();
    private final Instant started = Instant.now();
    private final String source;
    private final List<DiagnosticEntry> entries = new ArrayList<>();
    private boolean sealed;

    DiagnosticCollector(String source) { this.source = source; }

    synchronized void add(DiagnosticEntry entry) { if (!sealed) { entries.add(entry); } }

    void message(String stage, String code, Severity severity, String message) {
        add(DiagnosticEntry.builder(stage, code, severity).detail(message).build());
    }

    void arranged(Submission submission) {
        String sourceFile = submission.getSourceFile().getFileName().toString();
        if (submission.getAnomalies().isEmpty()) {
            add(DiagnosticEntry.builder("ARRANGING", "ARRANGEMENT_OK", Severity.INFO)
                    .student(submission.getUsername()).source(sourceFile).detail("No arrangement anomalies").build());
        }
        for (Anomaly anomaly : submission.getAnomalies()) {
            add(DiagnosticEntry.builder("ARRANGING", anomaly.type().name(),
                    anomaly.autoFixed() ? Severity.INFO : Severity.WARNING)
                    .student(submission.getUsername()).source(sourceFile).detail(anomaly.detail())
                    .autoFixed(anomaly.autoFixed()).build());
        }
    }

    void executed(ExecutionResult result, TesterSpec spec) {
        add(DiagnosticEntry.builder("TESTING", "EXECUTION_RESULT",
                    result.status() == ExecutionStatus.COMPLETED ? Severity.INFO : Severity.ERROR)
                .student(result.username()).question(spec.question()).part(spec.part()).tester(spec.testerName())
                .executionStatus(result.status().name()).exitCode(result.exitCode())
                .durationMillis(result.durationMillis()).outputTruncated(result.outputTruncated())
                .detail("Captured tester result; phase metadata may be unavailable from a legacy executor")
                .evidence("stdout", result.stdout()).evidence("stderr", result.stderr())
                .evidence("compiler", result.compilerOutput()).build());
    }

    void graded(StudentResult result) {
        result.parts().forEach(part -> add(DiagnosticEntry.builder("GRADING", "GRADING_RESULT", Severity.INFO)
                .student(result.username()).question(part.question()).part(part.part()).tester(part.testerName())
                .gradeStatus(part.status().name()).detail(String.join("\n", part.remarks())).build()));
        // Retain the grading module's review language without deriving new reason codes from its text.
        result.flags().forEach(flag -> add(DiagnosticEntry.builder("GRADING", "GRADING_REVIEW", Severity.WARNING)
                .student(result.username()).detail(flag).build()));
        result.penaltyReasons().forEach(reason -> add(DiagnosticEntry.builder("GRADING", "PENALTY_APPLIED", Severity.INFO)
                .student(result.username()).detail(reason).build()));
    }

    void failure(String stage, String student, String tester, Throwable failure) {
        StringWriter text = new StringWriter();
        failure.printStackTrace(new PrintWriter(text));
        String trace = text.toString();
        boolean truncated = trace.length() > 131072;
        if (truncated) { trace = trace.substring(0, 131072) + "\n... exception trace truncated"; }
        add(DiagnosticEntry.builder(stage, "INFRASTRUCTURE_FAILURE", Severity.ERROR)
                .student(student).tester(tester).detail(failure.toString()).outputTruncated(truncated)
                .evidence("exception", trace).build());
    }

    synchronized RunDiagnostics snapshot(String runId, RunDiagnostics.Outcome outcome) {
        return new RunDiagnostics(attemptId, runId, outcome,
                outcome == RunDiagnostics.Outcome.COMPLETED ? RunDiagnostics.Coverage.COMPLETE : RunDiagnostics.Coverage.PARTIAL,
                started, Instant.now(), source, List.copyOf(entries));
    }

    synchronized void seal() { sealed = true; }
}
