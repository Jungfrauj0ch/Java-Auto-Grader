
package grader;

import java.util.*;
import grading.*;
import model.*;
import report.diagnostics.*;
import report.diagnostics.DiagnosticEntry.Severity;

import java.io.*;
import java.time.Instant;

final class DiagnosticCollector {

    private static final int MAX_TRACE_LENGTH = 131072;

    private final String attemptId = UUID.randomUUID().toString();
    private final Instant started = Instant.now();
    private final String source;
    private final List<DiagnosticEntry> entries = new ArrayList<>();

    private boolean sealed;

    DiagnosticCollector(String source) {
        this.source = source;
    }

    synchronized void add(DiagnosticEntry entry) {
        if (!sealed) {
            entries.add(entry);
        }
    }

    void message(String stage, String code, Severity severity, String message) {
        add(DiagnosticEntry.builder(stage, code, severity)
                .detail(message)
                .build());
    }

    void arranged(Submission submission) {
        String student = submission.getUsername();
        String sourceFile = submission.getSourceFile().getFileName().toString();
        List<Anomaly> anomalies = submission.getAnomalies();

        if (anomalies.isEmpty()) {
            add(DiagnosticEntry.builder("ARRANGING", "ARRANGEMENT_OK", Severity.INFO)
                    .student(student)
                    .source(sourceFile)
                    .detail("No arrangement anomalies")
                    .build());
            return;
        }

        for (Anomaly anomaly : anomalies) {
            add(DiagnosticEntry.builder(
                    "ARRANGING",
                    anomaly.type().name(),
                    anomaly.autoFixed() ? Severity.INFO : Severity.WARNING)
                    .student(student)
                    .source(sourceFile)
                    .detail(anomaly.detail())
                    .autoFixed(anomaly.autoFixed())
                    .build());
        }
    }

    void executed(ExecutionResult result, TesterInfo spec) {
        boolean completed = result.status() == ExecutionStatus.COMPLETED;

        DiagnosticEntry.Builder entry = DiagnosticEntry.builder(
                "TESTING",
                "EXECUTION_RESULT",
                completed ? Severity.INFO : Severity.ERROR)
                .student(result.username())
                .question(spec.question())
                .part(spec.part())
                .tester(spec.testerName())
                .executionStatus(result.status().name())
                .exitCode(result.exitCode())
                .durationMillis(result.durationMillis())
                .outputTruncated(result.outputTruncated())
                .detail(result.evidence().isEmpty()
                        ? "Captured tester result; individual phase metadata unavailable from this executor"
                        : "Captured tester result; original output is retained in the compiler and execution phase records");

        if (result.evidence().isEmpty()) {
            entry.evidence("stdout", result.stdout())
                    .evidence("stderr", result.stderr())
                    .evidence("compiler", result.compilerOutput());
        }

        add(entry.build());
    }

    void phase(String student, TesterInfo spec, ProcessEvidence evidence) {
        Severity severity = evidence.outcome().equals(ProcessEvidence.COMPLETED) ? Severity.INFO : Severity.ERROR;
        if (evidence.outcome().equals(ProcessEvidence.CANCELLED)) { severity = Severity.INFO; }
        if (severity == Severity.INFO && evidence.outputTruncated()) { severity = Severity.WARNING; }
        add(DiagnosticEntry.builder(evidence.phase(), evidence.phase() + "_" + evidence.outcome(), severity)
                .student(student).question(spec.question()).part(spec.part()).tester(spec.testerName())
                .executionStatus(evidence.outcome()).exitCode(evidence.exitCode()).durationMillis(evidence.durationMillis())
                .outputTruncated(evidence.outputTruncated()).detail(evidence.timedOut() ? "Process exceeded its time limit"
                        : evidence.outputTruncated() ? "Captured output reached the configured size limit" : "Captured process evidence")
                .evidence("stdout", evidence.stdout()).evidence("stderr", evidence.stderr()).build());
    }

    void graded(StudentResult result) {
        for (PartResult part : result.parts()) {
            add(
                DiagnosticEntry.builder("GRADING", "GRADING_RESULT", Severity.INFO)
                        .student(result.username())
                        .question(part.question())
                        .part(part.part())
                        .tester(part.testerName())
                        .gradeStatus(part.status().name())
                        .detail(String.join("\n", part.remarks()))
                        .build());
        }

        for (String flag : result.flags()) {
            add(
                DiagnosticEntry.builder("GRADING", "GRADING_REVIEW", Severity.WARNING)
                        .student(result.username())
                        .detail(flag)
                        .build());
        }

        for (String reason : result.penaltyReasons()) {
            add(
                DiagnosticEntry.builder("GRADING", "PENALTY_APPLIED", Severity.INFO)
                        .student(result.username())
                        .detail(reason)
                        .build());
        }
    }

    void failure(String stage, String student, String tester, Throwable failure) {
        StringWriter writer = new StringWriter();
        failure.printStackTrace(new PrintWriter(writer));

        String trace = writer.toString();
        boolean truncated = trace.length() > MAX_TRACE_LENGTH;

        if (truncated) {
            trace = trace.substring(0, MAX_TRACE_LENGTH)
                    + "\n... exception trace truncated";
        }

        add(DiagnosticEntry.builder(
                stage, "INFRASTRUCTURE_FAILURE", Severity.ERROR)
                .student(student)
                .tester(tester)
                .detail(failure.toString())
                .outputTruncated(truncated)
                .evidence("exception", trace)
                .build());
    }

    synchronized RunDiagnostics snapshot(
            String runId, RunDiagnostics.Outcome outcome) {

        RunDiagnostics.Coverage coverage = outcome == RunDiagnostics.Outcome.COMPLETED
                ? RunDiagnostics.Coverage.COMPLETE
                : RunDiagnostics.Coverage.PARTIAL;

        return new RunDiagnostics(
                attemptId,
                runId,
                outcome,
                coverage,
                started,
                Instant.now(),
                source,
                List.copyOf(entries));
    }

    synchronized void seal() {
        sealed = true;
    }
}
