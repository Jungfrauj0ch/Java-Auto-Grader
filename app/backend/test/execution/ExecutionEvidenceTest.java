package execution;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import model.ExecutionStatus;
import model.ProcessEvidence;

/** AI-assisted with Codex: diagnostic evidence stays complete within runner caps and separate from grades. */
public final class ExecutionEvidenceTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        compatibility();
        Path root = Files.createTempDirectory("execution-evidence-");
        try {
            Path question = Files.createDirectory(root.resolve("question"));
            Path tester = root.resolve("EvidenceTester.java");
            successAndCompilerNotes(question, tester);
            compilationFailure(question, tester);
            separateRuntimeOutput(question, tester);
            timeouts(question, tester);
            cancellation(root, question, tester);
            launchFailure(root);
            System.out.println("ALL " + checks + " EXECUTION EVIDENCE CHECKS PASSED");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    private static void compatibility() {
        var legacy = new model.ExecutionResult("student", "Tester", ExecutionStatus.COMPLETED,
                0, null, null, null, 1, false);
        check(legacy.evidence().isEmpty(), "legacy constructor leaves evidence explicitly unavailable");
        check(legacy.stdout().isEmpty() && legacy.stderr().isEmpty() && legacy.compilerOutput().isEmpty(),
                "legacy null-output normalization is preserved");
        ProcessEvidence phase = new ProcessEvidence(ProcessEvidence.EXECUTION, 0, 3, false, false, "out", "err");
        List<ProcessEvidence> mutable = new ArrayList<>(List.of(phase));
        var result = new model.ExecutionResult("student", "Tester", ExecutionStatus.COMPLETED,
                0, "out", "err", "", 3, false, mutable);
        mutable.clear();
        check(result.evidence().equals(List.of(phase)), "result snapshots its evidence list");
        try {
            result.evidence().clear();
            throw new AssertionError("evidence list must be immutable");
        } catch (UnsupportedOperationException expected) {
            checks++;
        }
        TestExecutor originalInterface = (user, question, tester) -> result;
        List<ProcessEvidence> observed = new ArrayList<>();
        check(originalInterface.execute("student", null, null, observed::add) == result,
                "default observer overload preserves the functional interface and result instance");
        check(observed.equals(result.evidence()), "default overload forwards existing evidence once");
        observed.clear();
        TestExecutor legacyInterface = (user, question, tester) -> legacy;
        legacyInterface.execute("student", null, null, observed::add);
        check(observed.isEmpty(), "legacy executors do not fabricate unavailable process evidence");
    }

    private static void successAndCompilerNotes(Path question, Path tester) throws Exception {
        writeTester(tester, "java.util.List raw = new java.util.ArrayList(); raw.add(\"note\");"
                + "System.out.print(\"1.0\");");
        List<ProcessEvidence> observed = new ArrayList<>();
        var result = executor(200_000).execute("student", question, tester, observed::add);
        check(result.status() == ExecutionStatus.COMPLETED && result.stdout().equals("1.0"),
                "successful grading-facing result is unchanged");
        check(result.compilerOutput().isEmpty(), "successful compiler output does not alter grading-facing fields");
        check(result.evidence().equals(observed) && observed.size() == 2,
                "completed compilation and execution each notify exactly once");
        ProcessEvidence compilation = observed.get(0);
        ProcessEvidence execution = observed.get(1);
        check(compilation.phase().equals(ProcessEvidence.COMPILATION)
                        && execution.phase().equals(ProcessEvidence.EXECUTION), "phase order is preserved");
        check(compilation.outcome().equals(ProcessEvidence.COMPLETED) && compilation.exitCode() == 0,
                "successful compilation keeps exact process outcome and exit");
        check(!compilation.stderr().isBlank(), "javac notes emitted under the existing warning flags are retained");
        check(compilation.durationMillis() > 0 && execution.durationMillis() > 0,
                "compiler and tester have their own observed durations");
        check(execution.stdout().equals(result.stdout()) && execution.stderr().equals(result.stderr()),
                "runtime evidence keeps independent original channels");
        check(!compilation.timedOut() && !compilation.outputTruncated() && !execution.outputTruncated(),
                "small successful phase evidence is complete");
    }

    private static void compilationFailure(Path question, Path tester) throws Exception {
        writeTester(tester, "missingMethod();");
        List<ProcessEvidence> observed = new ArrayList<>();
        var result = executor(200_000).execute("student", question, tester, observed::add);
        check(result.status() == ExecutionStatus.COMPILE_ERROR && result.exitCode() == -1,
                "aggregate compile-error status and historical exit sentinel are unchanged");
        check(observed.size() == 1 && observed.equals(result.evidence()), "compile failure records no tester phase");
        ProcessEvidence compilation = observed.get(0);
        check(compilation.phase().equals(ProcessEvidence.COMPILATION)
                        && compilation.outcome().equals(ProcessEvidence.FAILED) && compilation.exitCode() == 1,
                "evidence retains javac's actual failing exit code");
        check(compilation.stderr().contains("cannot find symbol") && compilation.stdout().isEmpty(),
                "compiler diagnostics retain the stderr channel");
        check(!result.compilerOutput().contains("autograder-") && compilation.stderr().contains("autograder-"),
                "grading diagnostic path shortening does not rewrite raw process evidence");
        var capped = executor(80).execute("student", question, tester);
        check(capped.evidence().get(0).outputTruncated(), "compiler output truncation is retained as structured evidence");
        check(capped.evidence().get(0).stderr().getBytes(StandardCharsets.UTF_8).length <= 80,
                "compiler evidence obeys the existing runner output cap");
    }

    private static void separateRuntimeOutput(Path question, Path tester) throws Exception {
        writeTester(tester, "System.out.print(\"x\".repeat(80000)); System.out.flush();"
                + "System.err.println(\"error-after-long-stdout\"); throw new IllegalStateException(\"crash-detail\");");
        var result = executor(200_000).execute("student", question, tester);
        ProcessEvidence execution = result.evidence().get(1);
        check(result.status() == ExecutionStatus.RUNTIME_ERROR && execution.exitCode() != 0,
                "runtime failure still produces the expected grading-facing status");
        check(execution.outcome().equals(ProcessEvidence.FAILED), "nonzero execution is explicit in phase outcome");
        check(execution.stdout().length() == 80000, "evidence bypasses grading's separate 64K display cap");
        check(execution.stderr().contains("error-after-long-stdout") && execution.stderr().contains("crash-detail"),
                "long stdout cannot hide crash stderr in phase evidence");
        check(!execution.outputTruncated(), "uncapped evidence does not claim truncation");
        var capped = executor(1024).execute("student", question, tester);
        ProcessEvidence limited = capped.evidence().get(1);
        check(limited.outputTruncated() && capped.outputTruncated(), "runtime cap is reflected in both contracts");
        check(limited.stdout().length() == 1024 && limited.stderr().contains("crash-detail"),
                "stdout cap does not consume stderr's independent allowance");
    }

    private static void timeouts(Path question, Path tester) throws Exception {
        writeTester(tester, "System.out.println(\"Passed\"); System.out.flush();"
                + "System.err.println(\"partial-error\"); System.err.flush(); Thread.sleep(60000);");
        var result = new ProcessTestExecutor(Duration.ofSeconds(1), Duration.ofSeconds(30), 4096)
                .execute("student", question, tester);
        ProcessEvidence execution = result.evidence().get(1);
        check(result.status() == ExecutionStatus.TIMEOUT && execution.outcome().equals(ProcessEvidence.TIMEOUT),
                "tester timeout is explicit without changing grading status");
        check(execution.timedOut() && execution.exitCode() == -1 && execution.durationMillis() >= 900,
                "tester timeout keeps its process facts");
        check(execution.stdout().contains("Passed") && execution.stderr().contains("partial-error"),
                "timed-out tester preserves both partial channels");
        var compileTimeout = new ProcessTestExecutor(Duration.ofSeconds(1), Duration.ofNanos(1), 4096)
                .execute("student", question, tester);
        check(compileTimeout.evidence().size() == 1, "compilation timeout never produces tester evidence");
        ProcessEvidence compilation = compileTimeout.evidence().get(0);
        check(compilation.outcome().equals(ProcessEvidence.TIMEOUT) && compilation.timedOut(),
                "compilation timeout has structured evidence instead of only a diagnostic string");
        check(compileTimeout.status() == ExecutionStatus.COMPILE_ERROR
                        && compileTimeout.compilerOutput().contains("javac did not finish"),
                "legacy compilation-timeout grading behavior stays unchanged");
    }

    private static void cancellation(Path root, Path question, Path tester) throws Exception {
        Path marker = root.resolve("running.pid");
        String escaped = marker.toString().replace("\\", "\\\\").replace("\"", "\\\"");
        writeTester(tester, "System.out.println(\"cancel-out\"); System.out.flush();"
                + "System.err.println(\"cancel-err\"); System.err.flush();"
                + "java.nio.file.Files.writeString(java.nio.file.Path.of(\"" + escaped + "\"),"
                + "Long.toString(ProcessHandle.current().pid())); Thread.sleep(60000);");
        List<ProcessEvidence> observed = new CopyOnWriteArrayList<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicBoolean interruptPreserved = new AtomicBoolean();
        IllegalStateException observerFailure = new IllegalStateException("observer test failure");
        Thread worker = new Thread(() -> {
            try {
                new ProcessTestExecutor(Duration.ofSeconds(45), Duration.ofSeconds(30), 4096)
                        .execute("student", question, tester, evidence -> {
                            observed.add(evidence);
                            if (evidence.phase().equals(ProcessEvidence.EXECUTION)) { throw observerFailure; }
                        });
            } catch (Throwable e) {
                failure.set(e);
                interruptPreserved.set(Thread.currentThread().isInterrupted());
            }
        }, "cancel-evidence-test");
        worker.start();
        try {
            long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
            while ((!Files.exists(marker) || Files.size(marker) == 0) && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            check(Files.exists(marker) && Files.size(marker) > 0, "tester reaches cancellation fixture marker");
        } finally {
            worker.interrupt();
            worker.join(12_000);
        }
        check(!worker.isAlive() && failure.get() instanceof CancellationException,
                "observer error cannot mask the original cancellation");
        check(interruptPreserved.get(), "evidence observation preserves interrupt status");
        check(List.of(failure.get().getSuppressed()).contains(observerFailure), "observer failure remains suppressed evidence");
        check(observed.size() == 2, "cancelled run still reports each begun phase exactly once");
        ProcessEvidence execution = observed.get(1);
        check(execution.outcome().equals(ProcessEvidence.CANCELLED) && !execution.timedOut(),
                "cancelled evidence is never mislabelled as completed or timed out");
        check(execution.stdout().contains("cancel-out") && execution.stderr().contains("cancel-err"),
                "interrupted phase retains both captured channels");
        long pid = Long.parseLong(Files.readString(marker));
        check(ProcessHandle.of(pid).map(handle -> !handle.isAlive()).orElse(true),
                "evidence is observed only after normal cancellation cleanup stops the child");
    }

    private static void launchFailure(Path root) {
        List<String> outcomes = new ArrayList<>();
        List<ExecutionResult> observed = new ArrayList<>();
        IllegalArgumentException observerFailure = new IllegalArgumentException("observer failure");
        try {
            new ProcessRunner(Duration.ofSeconds(1), 4096).run(
                    List.of(root.resolve("absent-executable").toString()), root, (outcome, evidence) -> {
                        outcomes.add(outcome);
                        observed.add(evidence);
                        throw observerFailure;
                    });
            throw new AssertionError("launch failure must propagate");
        } catch (IllegalStateException expected) {
            check(expected.getMessage().contains("Could not launch"), "launch failure retains its original context");
            check(List.of(expected.getSuppressed()).contains(observerFailure), "observer failure cannot replace launch failure");
        }
        check(outcomes.equals(List.of(ProcessEvidence.NOT_STARTED)) && observed.size() == 1,
                "failed launch produces one explicitly unstarted phase snapshot");
        check(observed.get(0).exitCode() == -1 && !observed.get(0).timedOut(),
                "failed launch does not claim a timeout or normal exit");
    }

    private static ProcessTestExecutor executor(int outputCap) {
        return new ProcessTestExecutor(Duration.ofSeconds(3), Duration.ofSeconds(30), outputCap);
    }

    private static void writeTester(Path tester, String body) throws Exception {
        Files.writeString(tester, "public class EvidenceTester { public static void main(String[] args) throws Exception {"
                + body + "} }", StandardCharsets.UTF_8);
    }

    private static void check(boolean condition, String message) {
        if (!condition) { throw new AssertionError(message); }
        checks++;
    }
}
