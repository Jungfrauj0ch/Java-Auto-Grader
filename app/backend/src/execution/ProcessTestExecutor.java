package execution;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import model.ExecutionResult;
import model.ExecutionStatus;
import model.ProcessEvidence;

/**
 * Adapts the execution module to the grading engine's result contract. Each
 * tester is compiled and run through ProcessRunner in an isolated scratch folder.
 * javac pulls in only the student classes referenced by that tester.
 */
public class ProcessTestExecutor implements TestExecutor {
    private static final Pattern SUPERCLASS = Pattern.compile("class\\s+\\w+\\s+extends\\s+(\\w+)");
    private final ProcessRunner compileRunner;
    private final ProcessRunner testRunner;
    private final Duration compileTimeout;
    private final String maxHeap;

    public ProcessTestExecutor(Duration runTimeout, Duration compileTimeout, int maxOutputBytes) {
        this(runTimeout, compileTimeout, maxOutputBytes, "256m");
    }

    // AI-assisted with Codex: share teammate ProcessRunner while preserving the P5 result contract.
    public ProcessTestExecutor(Duration runTimeout, Duration compileTimeout,
            int maxOutputBytes, String maxHeap) {
        this.compileRunner = new ProcessRunner(compileTimeout, maxOutputBytes);
        this.testRunner = new ProcessRunner(runTimeout, maxOutputBytes);
        this.compileTimeout = compileTimeout;
        this.maxHeap = JavaHeapSize.validate(maxHeap);
    }

    @Override
    public ExecutionResult execute(String username, Path questionDir, Path testerFile) {
        return execute(username, questionDir, testerFile, evidence -> { });
    }

    // AI-assisted with Codex: phase observers also receive evidence before cancellation/failure is propagated.
    @Override
    public ExecutionResult execute(String username, Path questionDir, Path testerFile,
            Consumer<ProcessEvidence> observer) {
        Objects.requireNonNull(observer, "observer");
        checkCancellation();
        String testerName = testerFile.getFileName().toString().replaceFirst("\\.java$", "");
        long start = System.nanoTime();
        if (questionDir == null || !Files.isDirectory(questionDir)) {
            return ExecutionResult.notRun(username, testerName, ExecutionStatus.MISSING_SOURCE,
                    "Question folder not found: " + (questionDir == null ? "?" : questionDir.getFileName()));
        }

        Path sandbox = null;
        List<ProcessEvidence> evidence = new ArrayList<>();
        try {
            String required = requiredSource(testerFile);
            if (required != null && !Files.isRegularFile(questionDir.resolve(required + ".java"))) {
                return ExecutionResult.notRun(username, testerName, ExecutionStatus.MISSING_SOURCE,
                        required + ".java not found in " + questionDir.getFileName());
            }
            sandbox = Files.createTempDirectory("autograder-");
            prepareSandbox(questionDir, testerFile, sandbox);
            checkCancellation();
            execution.ExecutionResult compilation = compile(sandbox, sandbox.resolve(testerFile.getFileName()),
                    evidence, observer);
            if (!compilation.succeeded()) {
                String diagnostics = compilation.stdout() + compilation.stderr();
                if (compilation.timedOut()) {
                    diagnostics = "javac did not finish within " + compileTimeout.toMillis()
                            + "ms\n" + diagnostics;
                }
                return new ExecutionResult(username, testerName, ExecutionStatus.COMPILE_ERROR, -1,
                        "", "", withoutSandboxPath(diagnostics, sandbox), elapsed(start),
                        compilation.outputTruncated(), evidence);
            }
            return run(username, testerName, sandbox, start, evidence, observer);
        } catch (IOException e) {
            checkCancellation();
            return new ExecutionResult(username, testerName, ExecutionStatus.RUNTIME_ERROR, -1,
                    "", "Could not run tester: " + e.getMessage(), "", elapsed(start), false, evidence);
        } finally {
            deleteQuietly(sandbox);
        }
    }

    /** The student class the tester extends, e.g. Q1a for Q1aTester extends Q1a. */
    private static String requiredSource(Path testerFile) throws IOException {
        Matcher m = SUPERCLASS.matcher(Files.readString(testerFile, StandardCharsets.UTF_8));
        return m.find() ? m.group(1) : null;
    }

    private static void prepareSandbox(Path questionDir, Path testerFile, Path sandbox) throws IOException {
        try (Stream<Path> files = Files.list(questionDir)) {
            for (Path file : files.filter(Files::isRegularFile).collect(Collectors.toList())) {
                checkCancellation();
                Files.copy(file, sandbox.resolve(file.getFileName()), StandardCopyOption.REPLACE_EXISTING);
            }
        }
        // Stale .class files the student compiled themselves must not shadow their source.
        try (Stream<Path> files = Files.list(sandbox)) {
            for (Path classFile : files.filter(f -> f.toString().endsWith(".class")).collect(Collectors.toList())) {
                String base = classFile.getFileName().toString().replaceFirst("(\\$.*)?\\.class$", "");
                if (Files.exists(sandbox.resolve(base + ".java"))) {
                    Files.delete(classFile);
                }
            }
        }
        Files.copy(testerFile, sandbox.resolve(testerFile.getFileName()), StandardCopyOption.REPLACE_EXISTING);
    }

    // AI-assisted with Codex: external javac makes the compilation timeout enforceable.
    private execution.ExecutionResult compile(Path sandbox, Path tester,
            List<ProcessEvidence> evidence, Consumer<ProcessEvidence> observer) {
        List<String> command = new ArrayList<>(List.of(
                javaTool("javac"),
                "-d", sandbox.toString(),
                "-cp", sandbox.toString(),
                "-sourcepath", sandbox.toString(),
                "-encoding", "UTF-8",
                "-proc:none", "-nowarn", "-Xlint:none"));
        command.add(tester.toString());
        return compileRunner.run(command, sandbox,
                (outcome, result) -> observe(ProcessEvidence.COMPILATION, outcome, result, evidence, observer));
    }

    /** Diagnostics name files relative to the question folder instead of the scratch directory. */
    private static String withoutSandboxPath(String diagnostics, Path sandbox) {
        return diagnostics.replace(sandbox.toString() + File.separator, "").trim();
    }

    private ExecutionResult run(String username, String testerName, Path sandbox, long start,
            List<ProcessEvidence> evidence, Consumer<ProcessEvidence> observer) {
        List<String> command = List.of(
                javaTool("java"), "-Xmx" + maxHeap,
                "-Djava.awt.headless=true", "-Dfile.encoding=UTF-8",
                "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                "-cp", sandbox.toString(), testerName);
        execution.ExecutionResult result = testRunner.run(command, sandbox,
                (outcome, captured) -> observe(ProcessEvidence.EXECUTION, outcome, captured, evidence, observer));
        ExecutionStatus status = result.timedOut() ? ExecutionStatus.TIMEOUT
                : result.succeeded() ? ExecutionStatus.COMPLETED : ExecutionStatus.RUNTIME_ERROR;
        return new ExecutionResult(username, testerName, status, result.exitCode(),
                result.stdout(), result.stderr(), "", elapsed(start), result.outputTruncated(), evidence);
    }

    // AI-assisted with Codex: retain exact runner facts without changing grading-facing result fields.
    private static void observe(String phase, String outcome, execution.ExecutionResult result,
            List<ProcessEvidence> evidence, Consumer<ProcessEvidence> observer) {
        ProcessEvidence captured = new ProcessEvidence(phase, outcome, result.exitCode(), result.durationMs(),
                result.timedOut(), result.outputTruncated(), result.stdout(), result.stderr());
        evidence.add(captured);
        observer.accept(captured);
    }

    private static String javaTool(String tool) {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        Path executable = Path.of(System.getProperty("java.home"), "bin", tool + (windows ? ".exe" : ""));
        return Files.isExecutable(executable) ? executable.toString() : tool;
    }

    private static void checkCancellation() {
        if (Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Tester execution was cancelled");
        }
    }

    private static long elapsed(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    private static void deleteQuietly(Path dir) {
        if (dir == null) {
            return;
        }
        // Cleanup still runs on cancellation; preserve the caller's interrupt after releasing files.
        boolean interrupted = Thread.interrupted();
        try {
            for (int attempt = 0; attempt < 3 && Files.exists(dir); attempt++) {
                try (Stream<Path> paths = Files.walk(dir)) {
                    for (Path path : paths.sorted(Comparator.reverseOrder()).collect(Collectors.toList())) {
                        Files.deleteIfExists(path);
                    }
                } catch (IOException e) {
                    try {
                        Thread.sleep(200);
                    } catch (InterruptedException cancelled) {
                        interrupted = true;
                    }
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
