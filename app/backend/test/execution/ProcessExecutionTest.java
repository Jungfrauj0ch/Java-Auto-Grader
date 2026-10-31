package execution;

import java.util.*;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.*;

import model.ExecutionStatus;
import model.ProcessEvidence;

/** AI-assisted with Codex: real subprocess checks for the shared execution adapter. */
public final class ProcessExecutionTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("child")) {
            child(args);
            return;
        }
        Path root = Files.createTempDirectory("execution-test-");
        try {
            runner(root);
            cancellation(root);
            executor(root);
            System.out.println("ALL " + checks + " EXECUTION CHECKS PASSED");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    private static void runner(Path root) throws Exception {
        check(!new ExecutionResult(0, "", "", false, 1).outputTruncated(),
                "original five-argument result constructor remains compatible");
        var regular = new ProcessRunner(Duration.ofSeconds(10)).run(command("streams"), root);
        check(regular.succeeded(), "regular subprocess completes");
        check(regular.stdout().equals("stdout:-1"), "stdout is captured and stdin is closed");
        check(regular.stderr().equals("stderr"), "stderr remains separate");
        check(!regular.outputTruncated(), "small output is complete");
        AtomicReference<String> noisyOutcome = new AtomicReference<>();
        AtomicReference<ExecutionResult> noisyEvidence = new AtomicReference<>();
        var noisy = new ProcessRunner(Duration.ofSeconds(10)).run(command("spam"), root, (outcome, evidence) -> {
            noisyOutcome.set(outcome);
            noisyEvidence.set(evidence);
        });
        check(noisy.succeeded(), "large output does not block the child");
        check(noisy.stdout().getBytes(StandardCharsets.UTF_8).length == 1_000_000
                        && noisy.stderr().getBytes(StandardCharsets.UTF_8).length == 1_000_000,
                "each stream is capped independently at one million captured bytes");
        check(noisy.stdout().equals("a".repeat(1_000_000)) && noisy.stderr().equals("b".repeat(1_000_000)),
                "bounded capture preserves the start of both streams");
        check(noisy.outputTruncated(), "discarded output is disclosed to grading");
        check(ProcessEvidence.COMPLETED.equals(noisyOutcome.get()) && noisyEvidence.get().outputTruncated(),
                "ordinary truncation reaches diagnostics as a completed process, not a cleanup failure");
        try {
            new ProcessRunner(Duration.ofSeconds(1)).run(
                    List.of(root.resolve("missing-executable").toString()), root);
            throw new AssertionError("launch infrastructure failure must abort rather than produce student marks");
        } catch (IllegalStateException expected) {
            check(expected.getMessage().contains("Could not launch"),
                    "launch infrastructure failure propagates with a clear message");
        }

        Path parentPid = root.resolve("timeout-parent.pid");
        Path childPid = root.resolve("timeout-child.pid");
        var timeout = new ProcessRunner(Duration.ofSeconds(2))
                .run(command("tree", parentPid.toString(), childPid.toString()), root);
        check(timeout.timedOut() && timeout.exitCode() == -1, "deadline stops a process tree");
        check(timeout.stdout().contains("Passed"), "timeout preserves completed partial output");
        check(stopped(parentPid) && stopped(childPid), "timeout waits until parent and child stop");

        Path orphanParent = root.resolve("short-parent.pid");
        Path orphanChild = root.resolve("short-child.pid");
        long start = System.nanoTime();
        var shortParent = new ProcessRunner(Duration.ofSeconds(5))
                .run(command("short-tree", orphanParent.toString(), orphanChild.toString()), root);
        check(shortParent.succeeded(), "short-lived parent can finish with inherited-output descendants");
        check(Duration.ofNanos(System.nanoTime() - start).toSeconds() < 10,
                "inherited-output descendant cannot cause an unbounded reader join");
        check(stopped(orphanParent) && stopped(orphanChild),
                "tracked descendants are stopped even after their parent exits normally");
    }

    private static void cancellation(Path root) throws Exception {
        Path parentPid = root.resolve("cancel-parent.pid");
        Path childPid = root.resolve("cancel-child.pid");
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicBoolean interruptPreserved = new AtomicBoolean();
        Thread worker = new Thread(() -> {
            try {
                new ProcessRunner(Duration.ofSeconds(45))
                        .run(command("tree", parentPid.toString(), childPid.toString()), root);
            } catch (Throwable e) {
                failure.set(e);
                interruptPreserved.set(Thread.currentThread().isInterrupted());
            }
        }, "cancel-process-test");
        worker.start();
        try {
            awaitFile(childPid);
        } finally {
            worker.interrupt();
            worker.join(10_000);
        }
        check(!worker.isAlive(), "cancellation returns promptly after cleanup");
        check(failure.get() instanceof CancellationException, "interruption propagates as cancellation");
        check(interruptPreserved.get(), "cancellation preserves caller interrupt status");
        check(stopped(parentPid) && stopped(childPid), "cancelled process tree is stopped before return");
    }

    private static void executor(Path root) throws Exception {
        Path question = Files.createDirectories(root.resolve("question"));
        Path tester = root.resolve("ProbeTester.java");
        Files.writeString(question.resolve("payload.txt"), "fixture-data", StandardCharsets.UTF_8);
        Files.writeString(question.resolve("Unrelated.java"), "this is deliberately invalid java");
        writeTester(tester, "System.out.println(java.nio.file.Files.readString(java.nio.file.Path.of(\"payload.txt\")));");
        ProcessTestExecutor executor = new ProcessTestExecutor(Duration.ofSeconds(3), Duration.ofSeconds(30));
        var normal = executor.execute("student", question, tester);
        check(normal.status() == ExecutionStatus.COMPLETED, "tester compiles independently of unrelated sources");
        check(normal.stdout().strip().equals("fixture-data"), "tester resolves data files inside its sandbox");
        check(!Files.exists(question.resolve("ProbeTester.java")) && !Files.exists(question.resolve("ProbeTester.class")),
                "executor leaves source question folder unchanged");

        writeTester(tester, "System.err.print(\"crash-detail\"); throw new RuntimeException(\"test crash\");");
        var crash = executor.execute("student", question, tester);
        check(crash.status() == ExecutionStatus.RUNTIME_ERROR && crash.stderr().contains("crash-detail"),
                "runtime failure keeps stderr and grading status");

        writeTester(tester, "missingName();");
        var bad = executor.execute("student", question, tester);
        check(bad.status() == ExecutionStatus.COMPILE_ERROR && bad.compilerOutput().contains("cannot find symbol"),
                "compile errors preserve javac diagnostics");
        check(!bad.compilerOutput().contains("autograder-"), "compiler diagnostics omit scratch path");

        writeTester(tester, "System.out.print(\"unexpected run\");");
        var compileTimeout = new ProcessTestExecutor(Duration.ofSeconds(3), Duration.ofNanos(1))
                .execute("student", question, tester);
        check(compileTimeout.status() == ExecutionStatus.COMPILE_ERROR
                        && compileTimeout.compilerOutput().contains("javac did not finish"),
                "external javac obeys the compile timeout");
        check(compileTimeout.stdout().isEmpty(), "tester never starts after compilation times out");

        writeTester(tester, "System.out.print(\"x\".repeat(20000)); System.err.print(\"y\".repeat(20000));");
        var largeOutput = executor.execute("student", question, tester);
        check(largeOutput.status() == ExecutionStatus.COMPLETED && !largeOutput.outputTruncated(),
                "adapter reports complete tester output");
        check(largeOutput.stdout().equals("x".repeat(20000)) && largeOutput.stderr().equals("y".repeat(20000)),
                "adapter retains all output from both streams");

        Path runtimePid = root.resolve("tester-timeout.pid");
        Path sandboxMarker = root.resolve("tester-sandbox.txt");
        writeTester(tester, marker(runtimePid, "Long.toString(ProcessHandle.current().pid())")
                + marker(sandboxMarker, "System.getProperty(\"user.dir\")")
                + "System.out.println(\"Passed\"); System.out.flush(); Thread.sleep(60000);");
        var timeout = new ProcessTestExecutor(Duration.ofSeconds(1), Duration.ofSeconds(30))
                .execute("student", question, tester);
        check(timeout.status() == ExecutionStatus.TIMEOUT && timeout.stdout().contains("Passed"),
                "adapter preserves timeout partial output for P5 grading");
        check(stopped(runtimePid), "tester process has stopped before execute returns");
        check(!Files.exists(Path.of(Files.readString(sandboxMarker))), "timeout removes isolated scratch folder");

        Path cancellationPid = root.resolve("tester-cancel.pid");
        writeTester(tester, marker(cancellationPid, "Long.toString(ProcessHandle.current().pid())")
                + "Thread.sleep(60000);");
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                new ProcessTestExecutor(Duration.ofSeconds(45), Duration.ofSeconds(30))
                        .execute("student", question, tester);
            } catch (Throwable e) {
                failure.set(e);
            }
        });
        worker.start();
        try {
            awaitFile(cancellationPid);
        } finally {
            worker.interrupt();
            worker.join(10_000);
        }
        check(!worker.isAlive() && failure.get() instanceof CancellationException,
                "adapter propagates batch cancellation instead of synthesizing a student result");
        check(stopped(cancellationPid), "adapter cancellation stops tester before returning");
    }

    private static void writeTester(Path tester, String body) throws Exception {
        Files.writeString(tester, "public class ProbeTester { public static void main(String[] args) throws Exception {"
                + body + "} }", StandardCharsets.UTF_8);
    }

    private static String marker(Path path, String expression) {
        return "java.nio.file.Files.writeString(java.nio.file.Path.of(\""
                + path.toString().replace("\\", "\\\\").replace("\"", "\\\"") + "\")," + expression + ");";
    }

    private static List<String> command(String... args) {
        String executable = System.getProperty("os.name").toLowerCase().contains("win") ? "java.exe" : "java";
        String classpath = String.join(File.pathSeparator, Arrays.stream(System.getProperty("java.class.path")
                .split(java.util.regex.Pattern.quote(File.pathSeparator)))
                .map(entry -> Path.of(entry).toAbsolutePath().toString()).toList());
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", executable).toString(),
                "-cp", classpath, ProcessExecutionTest.class.getName(), "child"));
        command.addAll(List.of(args));
        return command;
    }

    private static void child(String[] args) throws Exception {
        switch (args[1]) {
            case "streams" -> {
                System.out.print("stdout:" + System.in.read());
                System.err.print("stderr");
            }
            case "spam" -> {
                for (int i = 0; i < 512; i++) {
                    System.out.print("a".repeat(4096));
                    System.err.print("b".repeat(4096));
                }
            }
            case "tree", "short-tree" -> {
                Files.writeString(Path.of(args[2]), Long.toString(ProcessHandle.current().pid()));
                new ProcessBuilder(command("leaf", args[3])).inheritIO().start();
                awaitFile(Path.of(args[3]));
                System.out.println("Passed");
                System.out.flush();
                Thread.sleep(args[1].equals("short-tree") ? 100 : 60_000);
            }
            case "leaf" -> {
                Files.writeString(Path.of(args[2]), Long.toString(ProcessHandle.current().pid()));
                Thread.sleep(60_000);
            }
            default -> throw new IllegalArgumentException(args[1]);
        }
    }

    private static void awaitFile(Path file) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while ((!Files.exists(file) || Files.size(file) == 0) && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        if (!Files.exists(file) || Files.size(file) == 0) {
            throw new AssertionError("Child did not become ready: " + file);
        }
    }

    private static boolean stopped(Path pidFile) throws Exception {
        check(Files.exists(pidFile), "child PID was recorded: " + pidFile.getFileName());
        long pid = Long.parseLong(Files.readString(pidFile).trim());
        return ProcessHandle.of(pid).map(handle -> !handle.isAlive()).orElse(true);
    }

    private static void check(boolean ok, String message) {
        if (!ok) {
            throw new AssertionError(message);
        }
        checks++;
    }
}
