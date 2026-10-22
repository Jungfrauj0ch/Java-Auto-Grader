package execution;

import java.util.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.regex.*;
import java.util.stream.Stream;

import filesystem.FileTree;
import model.*;

/**
 * Adapts the execution module to the grading engine's result contract. Each
 * tester is compiled and run through ProcessRunner in an isolated scratch
 * folder.
 * javac pulls in only the student classes referenced by that tester.
 */
public class ProcessTestExecutor implements TestExecutor {
    private static final Pattern SUPERCLASS = Pattern.compile("class\\s+\\w+\\s+extends\\s+(\\w+)");
    private final ProcessRunner compileRunner;
    private final ProcessRunner testRunner;
    private final Duration compileTimeout;

    public ProcessTestExecutor(Duration runTimeout, Duration compileTimeout, int maxOutputBytes) {
        this.compileRunner = new ProcessRunner(compileTimeout, maxOutputBytes);
        this.testRunner = new ProcessRunner(runTimeout, maxOutputBytes);
        this.compileTimeout = compileTimeout;
    }

    @Override
    public model.ExecutionResult execute(String username, Path questionDir, Path testerFile) {
        checkCancellation();
        String testerName = testerFile.getFileName().toString().replaceFirst("\\.java$", "");
        long start = System.nanoTime();
        if (questionDir == null || !Files.isDirectory(questionDir)) {
            return model.ExecutionResult.notRun(username, testerName, ExecutionStatus.MISSING_SOURCE,
                    "Question folder not found: " + (questionDir == null ? "?" : questionDir.getFileName()));
        }

        Path workingDirectory = null;
        try {
            String required = requiredSource(testerFile);
            if (required != null && !Files.isRegularFile(questionDir.resolve(required + ".java"))) {
                return model.ExecutionResult.notRun(username, testerName, ExecutionStatus.MISSING_SOURCE,
                        required + ".java not found in " + questionDir.getFileName());
            }
            workingDirectory = Files.createTempDirectory("autograder-");
            prepareWorkingDirectory(questionDir, testerFile, workingDirectory);
            checkCancellation();
            execution.ExecutionResult compilation = compile(workingDirectory,
                    workingDirectory.resolve(testerFile.getFileName()));
            if (!compilation.succeeded()) {
                return compilationFailure(username, testerName, workingDirectory, start, compilation);
            }
            return run(username, testerName, workingDirectory, start);
        } catch (IOException e) {
            checkCancellation();
            return new model.ExecutionResult(username, testerName, ExecutionStatus.RUNTIME_ERROR, -1,
                    "", "Could not run tester: " + e.getMessage(), "", elapsed(start), false, List.of());
        } finally {
            deleteQuietly(workingDirectory);
        }
    }

    private model.ExecutionResult compilationFailure(String username, String testerName, Path workingDirectory,
            long start,
            execution.ExecutionResult compilation) {
        String diagnostics = compilation.stdout() + compilation.stderr();
        if (compilation.timedOut()) {
            diagnostics = "javac did not finish within " + compileTimeout.toMillis()
                    + "ms\n" + diagnostics;
        }
        return new model.ExecutionResult(username, testerName, ExecutionStatus.COMPILE_ERROR, -1,
                "", "", stripWorkingDirectory(diagnostics, workingDirectory), elapsed(start),
                compilation.outputTruncated(), List.of());
    }

    /** The student class the tester extends, e.g. Q1a for Q1aTester extends Q1a. */
    private static String requiredSource(Path testerFile) throws IOException {
        Matcher m = SUPERCLASS.matcher(Files.readString(testerFile, StandardCharsets.UTF_8));
        return m.find() ? m.group(1) : null;
    }

    private static void prepareWorkingDirectory(Path questionDir, Path testerFile, Path workingDirectory)
            throws IOException {
        try (Stream<Path> files = Files.list(questionDir)) {
            Iterator<Path> iterator = files.iterator();
            while (iterator.hasNext()) {
                Path file = iterator.next();
                if (!Files.isRegularFile(file)) {
                    continue;
                }
                checkCancellation();
                Files.copy(file, workingDirectory.resolve(file.getFileName()), StandardCopyOption.REPLACE_EXISTING);
            }
        }
        // Stale .class files the student compiled themselves must not shadow their
        // source.
        try (Stream<Path> files = Files.list(workingDirectory)) {
            Iterator<Path> iterator = files.iterator();
            while (iterator.hasNext()) {
                Path file = iterator.next();
                if (!file.getFileName().toString().endsWith(".class")) {
                    continue;
                }
                String base = file.getFileName().toString().replaceFirst("(\\$.*)?\\.class$", "");
                if (Files.exists(workingDirectory.resolve(base + ".java"))) {
                    Files.delete(file);
                }
            }
        }
        Files.copy(testerFile, workingDirectory.resolve(testerFile.getFileName()), StandardCopyOption.REPLACE_EXISTING);
    }

    private execution.ExecutionResult compile(Path workingDirectory, Path tester) {
        List<String> command = new ArrayList<>(List.of(
                javaTool("javac"),
                "-d", workingDirectory.toString(),
                "-cp", workingDirectory.toString(),
                "-sourcepath", workingDirectory.toString(),
                "-encoding", "UTF-8",
                "-proc:none", "-nowarn", "-Xlint:none"));
        command.add(tester.toString());
        return compileRunner.run(command, workingDirectory);
    }

    /**
     * Diagnostics name files relative to the question folder instead of the scratch
     * directory.
     */
    private static String stripWorkingDirectory(String diagnostics, Path workingDirectory) {
        return diagnostics.replace(workingDirectory.toString() + File.separator, "").trim();
    }

    private model.ExecutionResult run(String username, String testerName, Path workingDirectory, long start) {
        List<String> command = List.of(
                javaTool("java"),
                "-Djava.awt.headless=true", "-Dfile.encoding=UTF-8",
                "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                "-cp", workingDirectory.toString(), testerName);
        execution.ExecutionResult result = testRunner.run(command, workingDirectory);
        ExecutionStatus status;
        if (result.timedOut()) {
            status = ExecutionStatus.TIMEOUT;
        } else if (result.succeeded()) {
            status = ExecutionStatus.COMPLETED;
        } else {
            status = ExecutionStatus.RUNTIME_ERROR;
        }
        return new model.ExecutionResult(username, testerName, status, result.exitCode(),
                result.stdout(), result.stderr(), "", elapsed(start), result.outputTruncated(), List.of());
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
        // Cleanup still runs on cancellation; preserve the caller's interrupt after
        // releasing files.
        boolean interrupted = Thread.interrupted();
        try {
            for (int attempt = 0; attempt < 3 && Files.exists(dir); attempt++) {
                try {
                    FileTree.deleteRecursively(dir);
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
