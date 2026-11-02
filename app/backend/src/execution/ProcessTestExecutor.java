package execution;

import java.util.*;
import java.io.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;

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
    public model.ExecutionResult execute(String username, Path questionDir, Path testerFile) {
        return execute(username, questionDir, testerFile, evidence -> { });
    }

    // Observe each process before failures or cancellation propagate to the controller.
    @Override
    public model.ExecutionResult execute(String username, Path questionDir, Path testerFile,
            Consumer<ProcessEvidence> observer) {
        return executeWithAnswers(username, questionDir, testerFile, null, null, observer);
    }

    @Override
    public model.ExecutionResult executeTester(String username, Path questionDir, TesterInfo tester,
            Collection<String> questionAnswers,
            Consumer<ProcessEvidence> observer) {
        return executeWithAnswers(username, questionDir, tester.testerFile(), tester.answerFiles(), questionAnswers, observer);
    }

    private model.ExecutionResult executeWithAnswers(String username, Path questionDir, Path testerFile,
            List<String> expectedAnswers, Collection<String> questionAnswers, Consumer<ProcessEvidence> observer) {
        Objects.requireNonNull(observer, "observer");
        checkCancellation();
        String testerName = testerFile.getFileName().toString().replaceFirst("\\.java$", "");
        long start = System.nanoTime();
        if (questionDir == null || !Files.isDirectory(questionDir)) {
            return model.ExecutionResult.notRun(username, testerName, ExecutionStatus.MISSING_SOURCE,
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
                    return model.ExecutionResult.notRun(username, testerName, ExecutionStatus.MISSING_SOURCE,
                            required + " not found in " + questionDir.getFileName());
                }
            }
            workingDirectory = Files.createTempDirectory("autograder-");
            prepareWorkingDirectory(questionDir, testerFile,
                    questionAnswers != null ? questionAnswers : answers, workingDirectory);
            checkCancellation();
            execution.ExecutionResult compilation = compile(workingDirectory,
                    workingDirectory.resolve(testerFile.getFileName()), evidence, observer);
            if (!compilation.succeeded()) {
                return compilationFailure(username, testerName, workingDirectory, start, compilation, evidence);
            }
            return run(username, testerName, workingDirectory, start, evidence, observer);
        } catch (IOException e) {
            checkCancellation();
            return new model.ExecutionResult(username, testerName, ExecutionStatus.RUNTIME_ERROR, -1,
                    "", "Could not run tester: " + e.getMessage(), "", elapsed(start), false, evidence);
        } finally {
            deleteQuietly(workingDirectory);
        }
    }

    private model.ExecutionResult compilationFailure(String username, String testerName, Path workingDirectory,
            long start,
            execution.ExecutionResult compilation, List<ProcessEvidence> evidence) {
        String diagnostics = compilation.stdout() + compilation.stderr();
        if (compilation.timedOut()) {
            diagnostics = "javac did not finish within " + compileTimeout.toMillis()
                    + "ms\n" + diagnostics;
        }
        return new model.ExecutionResult(username, testerName, ExecutionStatus.COMPILE_ERROR, -1,
                "", "", stripWorkingDirectory(diagnostics, workingDirectory), elapsed(start),
                compilation.outputTruncated(), evidence);
    }

    private static void prepareWorkingDirectory(Path questionDir, Path testerFile,
            Collection<String> answerFiles, Path workingDirectory)
            throws IOException {
        for (Path file : FileTree.list(questionDir)) {
            if (!Files.isRegularFile(file)) {
                continue;
            }
            checkCancellation();
            Files.copy(file, workingDirectory.resolve(file.getFileName()), StandardCopyOption.REPLACE_EXISTING);
        }
        // Stale .class files the student compiled themselves must not shadow their
        // source.
        for (Path file : FileTree.list(workingDirectory)) {
            if (!file.getFileName().toString().endsWith(".class")) {
                continue;
            }
            String base = file.getFileName().toString().replaceFirst("(\\$.*)?\\.class$", "");
            if (Files.exists(workingDirectory.resolve(base + ".java"))) {
                Files.delete(file);
            }
        }
        Files.copy(testerFile, workingDirectory.resolve(testerFile.getFileName()), StandardCopyOption.REPLACE_EXISTING);
        // Compile official helpers with the tester. Answer files in the grading folder
        // must never replace the student's implementation.
        List<Path> siblings = FileTree.list(testerFile.toAbsolutePath().getParent());
        Set<String> answers = new HashSet<>();
        answerFiles.forEach(answer -> answers.add(answer.toLowerCase(Locale.ROOT)));
        for (Path sibling : siblings) {
            checkCancellation();
            String name = sibling.getFileName().toString();
            if (Files.isRegularFile(sibling) && name.endsWith(".java")
                    && !answers.contains(name.toLowerCase(Locale.ROOT)) && !TesterFiles.inspect(sibling).runnable()) {
                Files.copy(sibling, workingDirectory.resolve(name), StandardCopyOption.REPLACE_EXISTING);
                // An official helper must not be shadowed by a submitted binary.
                String stem = name.substring(0, name.length() - ".java".length());
                for (Path compiled : FileTree.list(workingDirectory)) {
                    String compiledName = compiled.getFileName().toString();
                    if (compiledName.equals(stem + ".class")
                            || (compiledName.startsWith(stem + "$") && compiledName.endsWith(".class"))) {
                        Files.delete(compiled);
                    }
                }
            }
        }
    }

    private execution.ExecutionResult compile(Path workingDirectory, Path tester,
            List<ProcessEvidence> evidence, Consumer<ProcessEvidence> observer) {
        List<String> command = new ArrayList<>(List.of(
                javaTool("javac"),
                "-d", workingDirectory.toString(),
                "-cp", workingDirectory.toString(),
                "-sourcepath", workingDirectory.toString(),
                "-encoding", "UTF-8",
                "-proc:none", "-nowarn", "-Xlint:none"));
        command.add(tester.toString());
        return compileRunner.run(command, workingDirectory,
                (outcome, result) -> observe(ProcessEvidence.COMPILATION, outcome, result, evidence, observer));
    }

    /*
     * Diagnostics name files relative to the question folder instead of the scratch
     * directory.
     */
    private static String stripWorkingDirectory(String diagnostics, Path workingDirectory) {
        return diagnostics.replace(workingDirectory.toString() + File.separator, "").trim();
    }

    private model.ExecutionResult run(String username, String testerName, Path workingDirectory, long start,
            List<ProcessEvidence> evidence, Consumer<ProcessEvidence> observer) {
        List<String> command = List.of(
                javaTool("java"),
                "-Djava.awt.headless=true", "-Dfile.encoding=UTF-8",
                "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                "-cp", workingDirectory.toString(), testerName);
        execution.ExecutionResult result = testRunner.run(command, workingDirectory,
                (outcome, captured) -> observe(ProcessEvidence.EXECUTION, outcome, captured, evidence, observer));
        ExecutionStatus status;
        if (result.timedOut()) {
            status = ExecutionStatus.TIMEOUT;
        } else if (result.succeeded()) {
            status = ExecutionStatus.COMPLETED;
        } else {
            status = ExecutionStatus.RUNTIME_ERROR;
        }
        return new model.ExecutionResult(username, testerName, status, result.exitCode(),
                result.stdout(), result.stderr(), "", elapsed(start), result.outputTruncated(), evidence);
    }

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
