package execution;

import java.util.*;
import java.io.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.concurrent.CancellationException;

import filesystem.FileTree;
import compile.TesterFiles;
import model.*;
import marking.TesterInfo;

/*
 * Adapts the execution module to the grading engine's result contract. Each
 * tester is compiled and run through ProcessRunner in an isolated scratch
 * folder.
 * javac pulls in only the student classes referenced by that tester.
 */
public class ProcessTestExecutor implements TestExecutor {
    private final ProcessRunner compileRunner;
    private final ProcessRunner testRunner;
    private final Duration compileTimeout;

    public ProcessTestExecutor(Duration runTimeout, Duration compileTimeout) {
        this.compileRunner = new ProcessRunner(compileTimeout);
        this.testRunner = new ProcessRunner(runTimeout);
        this.compileTimeout = compileTimeout;
    }

    @Override
    public ExecutionResult execute(String username, Path questionDir, Path testerFile) {
        return executeWithAnswers(username, questionDir, testerFile, null, null);
    }

    @Override
    public ExecutionResult executeTester(String username, Path questionDir, TesterInfo tester,
            Collection<String> questionAnswers) {
        return executeWithAnswers(username, questionDir, tester.testerFile(), tester.answerFiles(), questionAnswers);
    }

    private ExecutionResult executeWithAnswers(String username, Path questionDir, Path testerFile,
            List<String> expectedAnswers, Collection<String> questionAnswers) {
        checkCancellation();
        String testerName = testerFile.getFileName().toString().replaceFirst("\\.java$", "");
        long start = System.nanoTime();
        if (questionDir == null || !Files.isDirectory(questionDir)) {
            return ExecutionResult.notRun(username, testerName, ExecutionStatus.MISSING_SOURCE,
                    "Question folder not found: " + (questionDir == null ? "?" : questionDir.getFileName()));
        }

        Path workingDirectory = null;
        List<ProcessEvidence> evidence = new ArrayList<>();
        try {
            List<String> answers = expectedAnswers != null ? expectedAnswers : TesterFiles.answerFiles(testerFile, List.of());
            for (String required : answers) {
                Path binary = questionDir.resolve(required.replaceFirst("\\.java$", ".class"));
                boolean hasLegacyBinary = expectedAnswers == null && Files.isRegularFile(binary);
                if (!Files.isRegularFile(questionDir.resolve(required)) && !hasLegacyBinary) {
                    return ExecutionResult.notRun(username, testerName, ExecutionStatus.MISSING_SOURCE,
                            required + " not found in " + questionDir.getFileName());
                }
            }
            workingDirectory = Files.createTempDirectory("autograder-");
            copyTestFiles(questionDir, testerFile,
                    questionAnswers != null ? questionAnswers : answers, workingDirectory);
            checkCancellation();
            ProcessRunner.Result compilation = compile(workingDirectory,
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

    private static void copyTestFiles(Path questionDir, Path testerFile,
            Collection<String> answerFiles, Path workingDirectory)
            throws IOException {
        Set<String> answers = new HashSet<>();
        for (String answer : answerFiles) {
            answers.add(answer.toLowerCase(Locale.ROOT));
        }
        List<Path> helpers = new ArrayList<>();
        Set<String> helperClasses = new HashSet<>();
        for (Path file : FileTree.list(testerFile.toAbsolutePath().getParent())) {
            checkCancellation();
            String name = file.getFileName().toString();
            if (Files.isRegularFile(file) && name.endsWith(".java")
                    && !answers.contains(name.toLowerCase(Locale.ROOT)) && !TesterFiles.inspect(file).runnable()) {
                helpers.add(file);
                helperClasses.add(name.substring(0, name.length() - 5).toLowerCase(Locale.ROOT));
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
                if (Files.exists(questionDir.resolve(className + ".java"))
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
        Files.copy(testerFile, workingDirectory.resolve(testerFile.getFileName()), StandardCopyOption.REPLACE_EXISTING);
    }

    private ProcessRunner.Result compile(Path workingDirectory, Path tester) {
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
                javaTool("java"),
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
