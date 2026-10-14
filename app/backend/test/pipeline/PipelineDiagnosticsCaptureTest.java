package pipeline;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import model.ExecutionResult;
import model.ExecutionStatus;
import report.diagnostics.RunDiagnostics;

/** AI-assisted with Codex: parallel collection preserves evidence independently of grading's display limits. */
public final class PipelineDiagnosticsCaptureTest {
    private static int checks;
    public static void main(String[] args) throws Exception {
        try (PipelineFixture f = new PipelineFixture()) {
            for (int i = 0; i < 12; i++) { f.student("student" + i); }
            Files.writeString(f.submissions.resolve("unsupported.txt"), "not a ZIP");
            Files.createDirectory(f.testers.resolve("copy"));
            Files.copy(f.testers.resolve("Q1aTester.java"), f.testers.resolve("copy/Q1aTester.java"));
            var config = f.config.with("roster.file", f.root.resolve("missing-roster.csv").toString());
            String stdout = "Test 1: sample\nPassed\n" + "x".repeat(70000);
            String stderr = "Important failure after long stdout\nsecond line";
            AtomicInteger calls = new AtomicInteger();
            var result = new GradingPipeline(config, null, (user, question, tester) -> {
                calls.incrementAndGet();
                return new ExecutionResult(user, "Q1aTester", ExecutionStatus.RUNTIME_ERROR, 37,
                        stdout, stderr, "", 1234, true);
            }, (run, report) -> Path.of("20261014-100000-2")).run(PipelineListener.NONE);
            var diagnostics = result.diagnostics();
            check(diagnostics.outcome() == RunDiagnostics.Outcome.COMPLETED, "batch completed despite student errors");
            check(diagnostics.runId().equals(result.run().runId()), "allocated run identity propagated");
            check(calls.get() == 12 && result.run().students().size() == 13, "unsupported file still represented");
            check(diagnostics.entries().stream().filter(e -> e.code().equals("EXECUTION_RESULT")).count() == 13,
                    "parallel result capture lost or duplicated records");
            check(diagnostics.entries().stream().filter(e -> e.code().equals("ROSTER_UNAVAILABLE")).count() == 1,
                    "typed roster warning retained once");
            check(diagnostics.entries().stream().filter(e -> e.code().equals("IDENTICAL_TESTER_COPY")).count() == 1,
                    "typed duplicate-tester warning retained once");
            check(diagnostics.entries().stream().anyMatch(e -> e.code().equals("UNSUPPORTED_ARCHIVE")), "unsupported anomaly");
            check(diagnostics.entries().stream().anyMatch(e -> Boolean.TRUE.equals(e.autoFixed())), "automatic corrections retained");
            var entry = diagnostics.entries().stream().filter(e -> e.student().equals("student0")
                    && e.code().equals("EXECUTION_RESULT")).findFirst().orElseThrow();
            check(entry.evidence().get("stdout").equals(stdout), "stdout bypasses grading display truncation");
            check(entry.evidence().get("stderr").equals(stderr), "stderr remains independently readable");
            check(entry.exitCode() == 37 && entry.durationMillis() == 1234 && entry.outputTruncated(), "execution metadata");
            check(entry.executionStatus().equals("RUNTIME_ERROR"), "execution status retained");
            check(diagnostics.entries().stream().anyMatch(e -> e.student().equals("student0")
                    && e.gradeStatus().equals("RUNTIME_ERROR")), "grading status retained separately");
            check(result.run().student("student0").orElseThrow().total() == 1, "existing partial credit unchanged");
            check(diagnostics.entries().stream().anyMatch(e -> e.code().equals("GRADING_REVIEW")), "grading review notes retained");
        }
        System.out.println("PipelineDiagnosticsCaptureTest: " + checks + " checks passed.");
    }
    private static void check(boolean condition, String message) {
        PipelineFixture.require(condition, message); checks++;
    }
}
