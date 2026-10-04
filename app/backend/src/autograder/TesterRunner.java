import java.io.*;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;

//  * Handles common issues such as:
//  * - Mac double-nested directories (e.g., Tester-files/Tester-files/Q1Tester.java)
//  * - macOS system files and folders (__MACOSX, .DS_Store)
//  *
//  * Only tester files (*Tester.java) are retained, and all other files are ignored.
//  * The output is a flattened zip suitable for the grading pipeline.

public class TesterRunner {

    private static final int TEST_TIMEOUT = 3;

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

        // System.out.println("KI" + copiedTester);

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

            // if (javaFiles == null || javaFiles.length == 0) {
            // return;
            // }

            System.out.println("\nTesting " + tester.getFileName());

            // Compile
            List<String> command = new ArrayList<>();

            command.add("javac");
            command.add("-cp");
            command.add(tmpClasses.toString());
            command.add("-d");
            command.add(tmpClasses.toString());

            for (File file : javaFiles) {
                command.add(file.getName());
            }

            Process compile = new ProcessBuilder(command)
                    .directory(questionFolder.toFile())
                    .redirectErrorStream(true)
                    .start();

            String compileOutput = readOutput(compile);
            compile.waitFor();

            if (compile.exitValue() != 0) {
                System.out.println("COMPILE FAILED");
                System.out.println(compileOutput);
                return;
            }

            System.out.println("COMPILE SUCCESS");

            // Run tester like Q1aTester
            String testerClass = tester.getFileName()
                    .toString()
                    .replace(".java", "");

            Process test = new ProcessBuilder(
                    "java",
                    "-cp",
                    tmpClasses.toString(),
                    testerClass)
                    // .directory(questionFolder.toFil)
                    // .redirectErrorStream(true)
                    .start();

            if (!test.waitFor(TEST_TIMEOUT, TimeUnit.SECONDS)) {

                System.out.println("TEST TIMEOUT");
                test.destroyForcibly();
                test.waitFor();

            } else {

                System.out.println("TESTER OUTPUT:");
                System.out.println(readOutput(test));
            }

        } catch (Exception e) {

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

        // for (File file : files) {

        // if (!file.getName().endsWith(".class")) {
        // continue;
        // }

        // String javaName = file.getName()
        // .replace(".class", ".java");

        // if (!Files.exists(questionFolder.resolve(javaName))) {

        // Files.copy(
        // file.toPath(),
        // classes.resolve(file.getName()),
        // StandardCopyOption.REPLACE_EXISTING);
        // }
        // }

        for (File file : files) {

            if (file.getName().endsWith(".class")) {
                Files.copy(
                        file.toPath(),
                        classes.resolve(file.getName()),
                        StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private static String readOutput(Process process)
            throws IOException {

        BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream()));

        StringBuilder output = new StringBuilder();
        String line;

        while ((line = reader.readLine()) != null) {
            output.append(line).append("\n");
        }

        return output.toString();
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