package compile;

import execution.ExecutionResult;
import execution.ProcessRunner;
import java.io.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
//  * Handles common issues such as:
//  * - Mac double-nested directories (e.g., Tester-files/Tester-files/Q1Tester.java)
//  * - macOS system files and folders (__MACOSX, .DS_Store)
//  *
//  * Only tester files (*Tester.java) are retained, and all other files are ignored.

/**
 * Copies each tester into the student's question folder, compiles it with the
 * student's code, and runs it with a time limit via ProcessRunner.
 */


public class TesterRunner {

    private static final Duration TEST_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration COMPILE_TIMEOUT = Duration.ofSeconds(30);
    private static final int MAX_OUTPUT_BYTES = 1_000_000;
    private static final String MAX_HEAP = "256m";

    private static final ProcessRunner COMPILE_RUNNER = new ProcessRunner(COMPILE_TIMEOUT, MAX_OUTPUT_BYTES);
    private static final ProcessRunner TEST_RUNNER = new ProcessRunner(TEST_TIMEOUT, MAX_OUTPUT_BYTES);

    public static void testStudent(String studentPath, String testerPath) {

        Path studentFolder = Paths.get(studentPath);
        Path testerFolder = Paths.get(testerPath);

        File[] testers = testerFolder.toFile().listFiles(
                file -> file.getName().endsWith("Tester.java"));

        if (testers == null) {
            return;
        }

        for (File tester : testers) {

            String testerName = tester.getName();

            // Q1aTester.java -> Q1
            String questionName = testerName.substring(0, 2);

            Path questionFolder = studentFolder.resolve(questionName);

            if (!Files.isDirectory(questionFolder)) {
                continue;
            }

            runTest(questionFolder, tester.toPath());
        }
    }

    private static void runTest(Path questionFolder, Path tester) {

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
                return;
            }

            System.out.println("\nTesting " + tester.getFileName());

            List<String> compileCommand = new ArrayList<>(List.of(
                    "javac", "-cp", tmpClasses.toString(), "-d", tmpClasses.toString()));

            for (File file : javaFiles) {
                compileCommand.add(file.getName());
            }

            ExecutionResult compile = COMPILE_RUNNER.run(compileCommand, questionFolder);

            if (!compile.succeeded()) {
                System.out.println(compile.timedOut() ? "COMPILE TIMEOUT" : "COMPILE FAILED");
                System.out.println(compile.stderr());
                return;
            }

            System.out.println("COMPILE SUCCESS");

            // Run tester like Q1aTester
            String testerClass = tester.getFileName()
                    .toString()
                    .replace(".java", "");

            ExecutionResult test = TEST_RUNNER.run(
                    List.of("java", "-Xmx" + MAX_HEAP, "-cp", tmpClasses.toString(), testerClass),
                    questionFolder);

            if (test.timedOut()) {
                System.out.println("TEST TIMEOUT after " + test.durationMs() + " ms");
            }

            System.out.println("TESTER OUTPUT:");
            System.out.println(test.stdout());

        } catch (IOException e) {

            System.out.println("ERROR: " + e.getMessage());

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
