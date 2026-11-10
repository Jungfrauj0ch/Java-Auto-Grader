package execution;

import java.io.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CancellationException;

import compile.TesterCompiler;
import compile.TesterFiles;
import filesystem.FileTree;
import marking.TesterInfo;
import model.*;

/**
 * Adapts the execution module to the grading engine's result contract. Each
 * tester is compiled and run through ProcessRunner in an isolated scratch
 * folder.
 * javac pulls in only the student classes referenced by that tester.
 */
public class ProcessTestExecutor implements TestExecutor {
    private static final int CLEANUP_ATTEMPTS = 3;
    private static final long CLEANUP_RETRY_MILLIS = 200;
    private final TesterCompiler compiler;
    private final ProcessRunner testRunner;
    private final Duration compileTimeout;

    public ProcessTestExecutor(Duration runTimeout, Duration compileTimeout) {
        this.compiler = new TesterCompiler(compileTimeout);
        this.testRunner = new ProcessRunner(runTimeout);
        this.compileTimeout = compileTimeout;
    }

    @Override
    public ExecutionResult executeTester(String username, Path questionDir, TesterInfo tester,
            Collection<String> questionAnswers) {
        checkCancellation();
        Path testerFile = tester.testerFile();
        String testerName = testerFile.getFileName().toString().replaceFirst("\\.java$", "");
        long start = System.nanoTime();
        if (questionDir == null || !Files.isDirectory(questionDir)) {
            return ExecutionResult.notRun(username, testerName, ExecutionStatus.MISSING_SOURCE,
                    "Question folder not found: " + (questionDir == null ? "?" : questionDir.getFileName()));
        }

        Path workingDirectory = null;
        List<ProcessEvidence> evidence = new ArrayList<>();
        try {
            for (String required : tester.answerFiles()) {
                if (!Files.isRegularFile(questionDir.resolve(required))) {
                    return ExecutionResult.notRun(username, testerName, ExecutionStatus.MISSING_SOURCE,
                            required + " not found in " + questionDir.getFileName());
                }
            }
            // Unique per invocation: concurrent students cannot overwrite each
            // other's source files or compiled classes. A folder is not a security sandbox.
            workingDirectory = Files.createTempDirectory("autograder-");
            copyTestFiles(questionDir, testerFile, questionAnswers, workingDirectory);
            checkCancellation();
            ProcessRunner.Result compilation = compiler.compile(workingDirectory,
                    workingDirectory.resolve(testerFile.getFileName()));
            evidence.add(compilation.evidence(ProcessEvidence.COMPILATION));
            if (!compilation.succeeded()) {
                return compilationFailure(username, testerName, workingDirectory, start, compilation, evidence);
            }
            return run(username, testerName, workingDirectory, start, evidence);
        } catch (IOException e) {
            checkCancellation();
            return new ExecutionResult(username, testerName, ExecutionStatus.RUNTIME_ERROR, -1,
                    "", "Could not run tester: " + e.getMessage(), "", elapsed(start), false, evidence);
        } finally {
            deleteQuietly(workingDirectory);
        }
    }

    // AI-generated (OpenAI Codex): combines compiler streams with timeout and truncation details in the error result.
    private ExecutionResult compilationFailure(String username, String testerName, Path workingDirectory,
            long start,
            ProcessRunner.Result compilation, List<ProcessEvidence> evidence) {
        String diagnostics = compilation.stdout() + compilation.stderr();
        if (compilation.timedOut()) {
            diagnostics = "javac did not finish within " + compileTimeout.toMillis()
                    + "ms\n" + diagnostics;
        }
        return new ExecutionResult(username, testerName, ExecutionStatus.COMPILE_ERROR, -1,
                "", "", stripWorkingDirectory(diagnostics, workingDirectory), elapsed(start),
                compilation.outputTruncated(), evidence);
    }

    // AI-generated (OpenAI Codex): stages the selected tester and helpers while preventing stale student binaries
    // from overriding source files or official helpers.
    private static void copyTestFiles(Path questionDir, Path testerFile,
            Collection<String> answerFiles, Path workingDirectory)
            throws IOException {
        Set<String> answers = new HashSet<>();
        for (String answer : answerFiles) {
            answers.add(answer.toLowerCase(Locale.ROOT));
        }
        List<Path> helpers = new ArrayList<>();
        List<Path> resources = new ArrayList<>();
        Set<String> helperClasses = new HashSet<>();
        for (Path file : FileTree.list(testerFile.toAbsolutePath().getParent())) {
            checkCancellation();
            String name = file.getFileName().toString();
            if (Files.isRegularFile(file) && name.endsWith(".java")
                    && !answers.contains(name.toLowerCase(Locale.ROOT)) && !TesterFiles.inspect(file).runnable()) {
                helpers.add(file);
                helperClasses.add(name.substring(0, name.length() - 5).toLowerCase(Locale.ROOT));
            }
            if (Files.isRegularFile(file) && !name.endsWith(".java") && !name.endsWith(".class")) {
                resources.add(file);
            }
        }

        // Copy into a temporary folder. Old student binaries must not override source or official helpers.
        for (Path file : FileTree.list(questionDir)) {
            checkCancellation();
            if (!Files.isRegularFile(file)) {
                continue;
            }
            String name = file.getFileName().toString();
            if (name.endsWith(".class")) {
                String className = name.replaceFirst("(\\$.*)?\\.class$", "");
                // Only submitted source is marked: a student-written class with its .java missing must
                // fail to compile rather than run from a .class the student compiled earlier.
                if (Files.exists(questionDir.resolve(className + ".java"))
                        || answers.contains((className + ".java").toLowerCase(Locale.ROOT))
                        || helperClasses.contains(className.toLowerCase(Locale.ROOT))) {
                    continue;
                }
            }
            Files.copy(file, workingDirectory.resolve(file.getFileName()), StandardCopyOption.REPLACE_EXISTING);
        }
        // Official helpers may replace helper copies, while student answer files stay in place.
        for (Path helper : helpers) {
            checkCancellation();
            Files.copy(helper, workingDirectory.resolve(helper.getFileName()), StandardCopyOption.REPLACE_EXISTING);
        }
        // Official fixture data takes priority over same-named files in a submission.
        for (Path resource : resources) {
            checkCancellation();
            Files.copy(resource, workingDirectory.resolve(resource.getFileName()), StandardCopyOption.REPLACE_EXISTING);
        }
        Files.copy(testerFile, workingDirectory.resolve(testerFile.getFileName()), StandardCopyOption.REPLACE_EXISTING);
    }

    /*
     * Diagnostics name files relative to the question folder instead of the scratch
     * directory.
     */
    private static String stripWorkingDirectory(String diagnostics, Path workingDirectory) {
        return diagnostics.replace(workingDirectory.toString() + File.separator, "").trim();
    }

    private ExecutionResult run(String username, String testerName, Path workingDirectory, long start,
            List<ProcessEvidence> evidence) {
        // Output capture reads UTF-8, so set both streams explicitly for Windows.
        List<String> command = List.of(
                JavaToolchain.executable("java"),
                "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                "-cp", ".", testerName);
        ProcessRunner.Result result = testRunner.run(command, workingDirectory);
        evidence.add(result.evidence(ProcessEvidence.EXECUTION));
        ExecutionStatus status;
        if (result.timedOut()) {
            status = ExecutionStatus.TIMEOUT;
        } else if (result.succeeded()) {
            status = ExecutionStatus.COMPLETED;
        } else {
            status = ExecutionStatus.RUNTIME_ERROR;
        }
        return new ExecutionResult(username, testerName, status, result.exitCode(),
                result.stdout(), result.stderr(), "", elapsed(start), result.outputTruncated(), evidence);
    }

    private static void checkCancellation() {
        if (Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Tester execution was cancelled");
        }
    }

    private static long elapsed(long startNanos) {
        return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    private static void deleteQuietly(Path dir) {
        if (dir == null) {
            return;
        }
        // Cleanup still runs on cancellation; preserve the caller's interrupt after
        // releasing files.
        boolean interrupted = Thread.interrupted();
        try {
            for (int attempt = 0; attempt < CLEANUP_ATTEMPTS && Files.exists(dir); attempt++) {
                try {
                    FileTree.deleteRecursively(dir);
                } catch (IOException e) {
                    try {
                        Thread.sleep(CLEANUP_RETRY_MILLIS);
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
