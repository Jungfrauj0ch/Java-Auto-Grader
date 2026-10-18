package compile;

import config.AppConfig;
import execution.ExecutionResult;
import execution.ProcessRunner;
import filesystem.FileTree;
import grading.ScoreParser;
import grading.ScoreResult;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Copies each tester into a student's question folder, compiles it, and runs it. */
public class TesterRunner {
    private final ProcessRunner compileRunner;
    private final ProcessRunner testRunner;
    private final ScoreParser scoreParser = new ScoreParser();
    private final String maxHeap;
    private final String testerSuffix;

    public TesterRunner(AppConfig config) {
        int maxOutputBytes = config.maxOutputBytes();
        compileRunner = new ProcessRunner(
                Duration.ofSeconds(config.compileTimeoutSeconds()), maxOutputBytes);
        testRunner = new ProcessRunner(
                Duration.ofSeconds(config.testerTimeoutSeconds()), maxOutputBytes);
        maxHeap = config.testerMaxHeap();
        testerSuffix = config.testerSuffix();
    }

    public void testStudent(String studentPath, String testerPath) {
        Path studentFolder = Paths.get(studentPath);
        Path testerFolder = Paths.get(testerPath);
        File[] testers = testerFolder.toFile().listFiles(
                file -> file.getName().endsWith(testerSuffix));

        if (testers == null) {
            return;
        }

        for (File tester : testers) {
            Path questionFolder = studentFolder.resolve(questionName(tester));
            if (Files.isDirectory(questionFolder)) {
                runTest(questionFolder, tester.toPath());
            }
        }
    }

    private void runTest(Path questionFolder, Path tester) {
        Path copiedTester = questionFolder.resolve(tester.getFileName());
        Path temporaryClasses = null;

        try {
            temporaryClasses = Files.createTempDirectory("test-");
            Files.copy(tester, copiedTester, StandardCopyOption.REPLACE_EXISTING);
            copyDependencies(questionFolder, temporaryClasses);

            List<File> javaFiles = javaFiles(questionFolder);
            if (javaFiles.isEmpty()) {
                System.out.println("SKIPPED: no student Java files in " + questionFolder.getFileName());
                return;
            }

            System.out.println("\nTesting " + tester.getFileName());
            if (!compile(questionFolder, javaFiles, temporaryClasses)) {
                return;
            }

            runCompiledTester(questionFolder, tester, temporaryClasses);
        } catch (IOException e) {
            System.out.println("ERROR: " + e.getMessage());
        } finally {
            deleteQuietly(copiedTester);
            if (temporaryClasses != null) {
                deleteQuietly(temporaryClasses);
            }
        }
    }

    private boolean compile(Path questionFolder, List<File> javaFiles, Path classes) {
        List<String> command = new ArrayList<>(List.of(
                "javac", "-cp", classes.toString(), "-d", classes.toString()));
        javaFiles.stream().map(File::getName).forEach(command::add);

        ExecutionResult result = compileRunner.run(command, questionFolder);
        if (result.succeeded()) {
            System.out.println("COMPILE SUCCESS");
            return true;
        }

        System.out.println(result.timedOut() ? "COMPILE TIMEOUT" : "COMPILE FAILED");
        System.out.println(result.stderr());
        return false;
    }

    private void runCompiledTester(Path questionFolder, Path tester, Path classes) {
        String testerClass = tester.getFileName().toString().replace(".java", "");
        ExecutionResult result = testRunner.run(
                List.of("java", "-Xmx" + maxHeap, "-cp", classes.toString(), testerClass),
                questionFolder);

        if (result.timedOut()) {
            System.out.println("TEST TIMEOUT after " + result.durationMs() + " ms");
        }

        System.out.println("TESTER OUTPUT:");
        System.out.println(result.stdout());
        printScore(result);
    }

    private void printScore(ExecutionResult result) {
        ScoreResult score = scoreParser.parse(result);
        String partialNote = score.complete()
                ? ""
                : " (partial: only cases that finished before the program stopped)";
        System.out.println("SCORE: " + score.score() + partialNote);
    }

    private static String questionName(File tester) {
        // Q1aTester.java -> Q1
        return tester.getName().substring(0, 2);
    }

    private static List<File> javaFiles(Path questionFolder) {
        File[] files = questionFolder.toFile().listFiles(
                file -> file.getName().endsWith(".java"));
        return files == null ? List.of() : List.of(files);
    }

    private static void copyDependencies(Path questionFolder, Path classes) throws IOException {
        File[] files = questionFolder.toFile().listFiles();
        if (files == null) {
            return;
        }

        for (File file : files) {
            if (file.getName().endsWith(".class")) {
                Files.copy(file.toPath(), classes.resolve(file.getName()),
                        StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            FileTree.deleteRecursively(path);
        } catch (IOException ignored) {
            // Cleanup is best effort and must not hide the grading result.
        }
    }
}
