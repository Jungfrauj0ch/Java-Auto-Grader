
package grader;

import java.util.*;
import marking.*;
import model.*;
import report.diagnostics.*;
import report.diagnostics.DiagnosticEntry.Severity;

import java.io.*;
import java.time.Instant;

final class DiagnosticCollector {

    private static final int MAX_STACK_TRACE_CHARACTERS = 131072;

    private final String attemptId = UUID.randomUUID().toString();
    private final Instant startedAt = Instant.now();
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
        add(DiagnosticEntry.message(stage, code, severity, message));
    }

    void arranged(Submission submission) {
        String student = submission.getUsername();
        String sourceFile = submission.getSourceFile().getFileName().toString();
        for (Anomaly anomaly : submission.getAnomalies()) {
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

    void executed(ExecutionResult result, TesterInfo tester) {
        boolean completed = result.status() == ExecutionStatus.COMPLETED;
        DiagnosticEntry.Builder entry = DiagnosticEntry.builder(
                "TESTING",
                "EXECUTION_RESULT",
                completed ? Severity.INFO : Severity.ERROR)
                .student(result.username())
                .tester(tester.testerName())
                .executionStatus(result.status().name())
                .exitCode(result.exitCode())
                .durationMillis(result.durationMillis())
                .outputTruncated(result.outputTruncated());

        if (result.evidence().isEmpty()) {
            entry.evidence("stdout", result.stdout())
                    .evidence("stderr", result.stderr())
                    .evidence("compiler", result.compilerOutput());
        }

        add(entry.build());
    }

    void phase(String student, TesterInfo tester, ProcessEvidence evidence) {
        boolean completed = evidence.outcome().equals(ProcessEvidence.COMPLETED);
        boolean cancelled = evidence.outcome().equals(ProcessEvidence.CANCELLED);
        Severity severity = Severity.ERROR;
        if (completed || cancelled) {
            severity = Severity.INFO;
        }
        if (severity == Severity.INFO && evidence.outputTruncated()) {
            severity = Severity.WARNING;
        }

        String description = "Captured process evidence";
        if (evidence.timedOut()) {
            description = "Process exceeded its time limit";
        } else if (evidence.outputTruncated()) {
            description = "Process output was not fully captured";
        }

        add(DiagnosticEntry.builder(evidence.phase(), evidence.phase() + "_" + evidence.outcome(), severity)
                .student(student)
                .question(tester.question())
                .part(tester.part())
                .tester(tester.testerName())
                .executionStatus(evidence.outcome())
                .exitCode(evidence.exitCode())
                .durationMillis(evidence.durationMillis())
                .outputTruncated(evidence.outputTruncated())
                .detail(description)
                .evidence("stdout", evidence.stdout())
                .evidence("stderr", evidence.stderr())
                .build());
    }

    void graded(StudentResult result) {
        for (PartResult part : result.parts()) {
            add(DiagnosticEntry.builder("GRADING", "GRADING_RESULT", Severity.INFO)
                    .student(result.username())
                    .question(part.question())
                    .part(part.part())
                    .tester(part.testerName())
                    .gradeStatus(part.status().name())
                    .detail(String.join("\n", part.remarks()))
                    .build());
        }

        for (String flag : result.flags()) {
            add(DiagnosticEntry.builder("GRADING", "GRADING_REVIEW", Severity.WARNING)
                    .student(result.username())
                    .detail(flag)
                    .build());
        }

        for (String reason : result.penaltyReasons()) {
            add(DiagnosticEntry.builder("GRADING", "PENALTY_APPLIED", Severity.INFO)
                    .student(result.username())
                    .detail(reason)
                    .build());
        }
    }

    void failure(String stage, String student, String tester, Throwable failure) {
        StringWriter writer = new StringWriter();
        failure.printStackTrace(new PrintWriter(writer));

        String trace = writer.toString();
        boolean truncated = trace.length() > MAX_STACK_TRACE_CHARACTERS;

        if (truncated) {
            trace = trace.substring(0, MAX_STACK_TRACE_CHARACTERS)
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
                startedAt,
                Instant.now(),
                source,
                List.copyOf(entries));
    }

    synchronized void seal() {
        sealed = true;
    }
}
