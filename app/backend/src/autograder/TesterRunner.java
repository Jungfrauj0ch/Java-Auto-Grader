import java.io.*;
import java.nio.file.*;

public class TesterRunner {

    private static final Path CLASSES = Paths.get("classes");

    public static void testStudent(String studentPath, String testerPath) {

        File studentFolder = new File(studentPath);
        File testerFolder = new File(testerPath);

        for (File question : studentFolder.listFiles()) {

            if (!question.isDirectory())
                continue;

            for (File file : question.listFiles()) {

                if (!file.getName().endsWith(".java"))
                    continue;

                if (file.getName().contains("Tester"))
                    continue;

                runTest(
                        question.toPath(),
                        file.getName(),
                        testerFolder.toPath());
            }
        }
    }

    private static void runTest(
            Path questionFolder,
            String studentFile,
            Path testerFolder) {

        String className = studentFile.replace(".java", "");

        // Find matching tester
        Path tester = testerFolder.resolve(className + "Tester.java");

        // No tester means this is probably a helper class
        if (!Files.exists(tester))
            return;

        Path copiedTester = questionFolder.resolve(tester.getFileName());

        try {

            Files.createDirectories(CLASSES);

            // Copy tester into student's question folder
            Files.copy(
                    tester,
                    copiedTester,
                    StandardCopyOption.REPLACE_EXISTING);

            // Copy existing .class dependencies
            for (File file : questionFolder.toFile().listFiles()) {

                if (file.getName().endsWith(".class")) {

                    Files.copy(
                            file.toPath(),
                            CLASSES.resolve(file.getName()),
                            StandardCopyOption.REPLACE_EXISTING);
                }
            }

            System.out.println("\nTesting " + studentFile);

            // Get all Java files in the question folder
            File[] javaFiles = questionFolder.toFile().listFiles(
                    file -> file.getName().endsWith(".java"));

            // Compile into classes/
            String[] command = new String[javaFiles.length + 3];

            command[0] = "javac";
            command[1] = "-d";
            command[2] = CLASSES.toAbsolutePath().toString();

            for (int i = 0; i < javaFiles.length; i++) {
                command[i + 3] = javaFiles[i].getName();
            }

            Process compile = new ProcessBuilder(command)
                    .directory(questionFolder.toFile())
                    .redirectErrorStream(true)
                    .start();

            String compileOutput = read(compile);

            if (compile.waitFor() != 0) {
                System.out.println("COMPILE FAILED");
                System.out.println(compileOutput);
                return;
            }

            System.out.println("COMPILE SUCCESS");

            // Run tester
            Process test = new ProcessBuilder(
                    "java",
                    "-cp",
                    CLASSES.toAbsolutePath().toString(),
                    className + "Tester")
                    .redirectErrorStream(true)
                    .start();

            System.out.println("TESTER OUTPUT:");
            System.out.println(read(test));

            test.waitFor();

        } catch (Exception e) {
            e.printStackTrace();

        } finally {

            // Remove temporary tester
            try {
                Files.deleteIfExists(copiedTester);
            } catch (IOException ignored) {
            }
        }
    }

    private static String read(Process process) throws IOException {

        BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream()));

        StringBuilder output = new StringBuilder();
        String line;

        while ((line = reader.readLine()) != null) {
            output.append(line).append("\n");
        }

        return output.toString();
    }
}