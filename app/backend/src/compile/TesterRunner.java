package compile;

import config.AppConfig;
import execution.ExecutionResult;
import execution.ProcessRunner;
import grading.ScoreParser;
import grading.ScoreResult;

import java.io.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Copies each tester into the student's question folder, compiles it with the
 * student's code, and runs it with a time limit via ProcessRunner.
 */

public class TesterRunner {

    public record TesterResult(String tester, String status, int exitCode,
            long durationMs, String stdout, String stderr, String score) {
    }

    private final ProcessRunner compileRunner;
    private final ProcessRunner testRunner;
    private final ScoreParser scoreParser = new ScoreParser();
    private final String maxHeap;
    private final String testerSuffix;

    public TesterRunner(AppConfig config) {
        int maxOutputBytes = config.maxOutputBytes();
        this.compileRunner = new ProcessRunner(Duration.ofSeconds(config.compileTimeoutSeconds()), maxOutputBytes);
        this.testRunner = new ProcessRunner(Duration.ofSeconds(config.testerTimeoutSeconds()), maxOutputBytes);
        this.maxHeap = config.testerMaxHeap();
        this.testerSuffix = config.testerSuffix();
    }

    public List<TesterResult> testStudent(String studentPath, String testerPath) {
        List<TesterResult> results = new ArrayList<>();

        Path studentFolder = Paths.get(studentPath);
        Path testerFolder = Paths.get(testerPath);

        File[] testers = testerFolder.toFile().listFiles(
                file -> file.getName().endsWith(testerSuffix));

        if (testers == null) {
            return results;
        }

        for (File tester : testers) {

            String testerName = tester.getName();

            // Q1aTester.java -> Q1
            String questionName = testerName.substring(0, 2);

            Path questionFolder = studentFolder.resolve(questionName);

            if (!Files.isDirectory(questionFolder)) {
                continue;
            }

            results.add(runTest(questionFolder, tester.toPath(), studentFolder.getFileName().toString()));
        }
        return results;
    }

    private TesterResult runTest(Path questionFolder, Path tester, String student) {

        Path tmpClasses = null;
        Path copiedTester = questionFolder.resolve(tester.getFileName());

        try {
            tmpClasses = Files.createTempDirectory("test-");

            // Copy tester into student's question folder
            Files.copy(
                    tester,
                    copiedTester,
                    StandardCopyOption.REPLACE_EXISTING);

            // Copy compiled dependencies
            copyDependencies(questionFolder, tmpClasses);

            File[] javaFiles = questionFolder.toFile().listFiles(
                    file -> file.getName().endsWith(".java"));

            if (javaFiles == null || javaFiles.length == 0) {
                System.out.println("SKIPPED: no student Java files in " + questionFolder.getFileName());
                return new TesterResult(student + "/" + tester.getFileName(), "SKIPPED", -1, 0, "",
                        "No student Java files", "");
            }

            System.out.println("\nTesting " + tester.getFileName());

            List<String> compileCommand = new ArrayList<>(List.of(
                    "javac", "-cp", tmpClasses.toString(), "-d", tmpClasses.toString()));

            for (File file : javaFiles) {
                compileCommand.add(file.getName());
            }

            ExecutionResult compile = compileRunner.run(compileCommand, questionFolder);

            if (!compile.succeeded()) {
                System.out.println(compile.timedOut() ? "COMPILE TIMEOUT" : "COMPILE FAILED");
                System.out.println(compile.stderr());
                return new TesterResult(student + "/" + tester.getFileName(),
                        compile.timedOut() ? "COMPILE TIMEOUT" : "COMPILE FAILED", compile.exitCode(),
                        compile.durationMs(), compile.stdout(), compile.stderr(), "");
            }

            System.out.println("COMPILE SUCCESS");

            // Run tester like Q1aTester
            String testerClass = tester.getFileName()
                    .toString()
                    .replace(".java", "");

            ExecutionResult test = testRunner.run(
                    List.of("java", "-Xmx" + maxHeap, "-cp", tmpClasses.toString(), testerClass),
                    questionFolder);

            if (test.timedOut()) {
                System.out.println("TEST TIMEOUT after " + test.durationMs() + " ms");
            }

            System.out.println("TESTER OUTPUT:");
            System.out.println(test.stdout());

            ScoreResult score = scoreParser.parse(test);
            System.out.println("SCORE: " + score.score()
                    + (score.complete() ? "" : " (partial: only cases that finished before the program stopped)"));

            return new TesterResult(student + "/" + tester.getFileName(),
                    test.timedOut() ? "TEST TIMEOUT" : test.succeeded() ? "PASS" : "TEST FAILED",
                    test.exitCode(), test.durationMs(), test.stdout(), test.stderr(), Double.toString(score.score()));

        } catch (IOException e) {

            System.out.println("ERROR: " + e.getMessage());
            return new TesterResult(student + "/" + tester.getFileName(), "ERROR", -1, 0, "", e.getMessage(), "");

        } finally {

            try {
                Files.deleteIfExists(copiedTester);
            } catch (IOException ignored) {
            }

            if (tmpClasses != null) {
                deleteFolder(tmpClasses);
            }
        }
    }

    private static void copyDependencies(
            Path questionFolder,
            Path classes) throws IOException {

        File[] files = questionFolder.toFile().listFiles();

        if (files == null) {
            return;
        }

        for (File file : files) {

            if (file.getName().endsWith(".class")) {
                Files.copy(
                        file.toPath(),
                        classes.resolve(file.getName()),
                        StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private static void deleteFolder(Path folder) {

        for (File file : folder.toFile().listFiles()) {

            if (file.isDirectory()) {
                deleteFolder(file.toPath());
            } else {
                file.delete();
            }
        }

        folder.toFile().delete();
    }

}
