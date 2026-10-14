import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import validation.ArrangementPipeline;
import compile.FileChecker;
import compile.TesterRunner;
import config.AppConfig;
import model.Submission;
import report.ArrangementReport;

public class Main {

    private static final String DEFAULT_CONFIG = "config/app.properties";

    public static void main(String[] args) {
        Path configFile = Paths.get(
                args.length > 0 ? args[0] : DEFAULT_CONFIG);

        AppConfig config;

        try {
            config = AppConfig.load(configFile);
        } catch (IOException e) {
            System.err.println(
                    "Cannot read config file '"
                            + configFile.toAbsolutePath()
                            + "': " + e.getMessage());
            System.exit(1);
            return;
        }

        try {
            run(config);
        } catch (IllegalStateException | IOException e) {
            System.err.println("Error: " + e.getMessage());
            System.exit(1);
        }
    }

    private static void run(AppConfig config)
            throws IOException {
        TesterRunner testerRunner = new TesterRunner(config);

        arrangeSubmissions(config);

        Path testers = FileChecker.findFolder(
                config.testerSearchDir(), config.testerFolderName());

        if (testers == null || !Files.isDirectory(testers)) {
            throw new IOException(
                    "Tester folder '" + config.testerFolderName()
                            + "' not found under "
                            + config.testerSearchDir().toAbsolutePath());
        }

        Path submissions = config.arrangedDir();

        if (!Files.isDirectory(submissions)) {
            throw new IOException(
                    "Arranged submissions folder not found: "
                            + submissions.toAbsolutePath());
        }

        List<TesterRunner.TesterResult> gradingResults = new ArrayList<>();
        try (Stream<Path> students = Files.list(submissions)) {
            for (Path student : students.filter(Files::isDirectory).sorted().collect(Collectors.toList())) {
                System.out.println(
                        "\n===== Grading "
                                + student.getFileName() + " =====");

                gradingResults.addAll(testerRunner.testStudent(
                        student.toAbsolutePath().toString(),
                        testers.toAbsolutePath().toString()));
            }
        }
        Path resultsFile = config.gradingResultsFile();
        writeGradingResults(gradingResults, resultsFile);
        System.out.println("\nGrading results saved to: " + resultsFile.toAbsolutePath());
    }

    private static void writeGradingResults(List<TesterRunner.TesterResult> results, Path file)
            throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        try (var writer = Files.newBufferedWriter(file)) {
            writer.write("tester,status,exitCode,durationMs,score,stdout,stderr\n");
            for (TesterRunner.TesterResult result : results) {
                writer.write(csv(result.tester()) + "," + csv(result.status()) + ","
                        + result.exitCode() + "," + result.durationMs() + ","
                        + csv(result.score()) + "," + csv(result.stdout()) + ","
                        + csv(result.stderr()) + "\n");
            }
        }
    }

    private static String csv(String value) {
        return "\"" + value.replace("\r", "").replace("\n", "\\n").replace("\"", "\"\"") + "\"";
    }

    private static void arrangeSubmissions(AppConfig config)
            throws IOException {

        Path submissionsDir = config.submissionsDir();

        if (!Files.isDirectory(submissionsDir)) {
            throw new IOException(
                    "Submissions folder not found: "
                            + submissionsDir.toAbsolutePath());
        }

        List<Path> archives = listArchives(submissionsDir);

        if (archives.isEmpty()) {
            System.out.println(
                    "No submission archives found in "
                            + submissionsDir.toAbsolutePath());
        } else {
            System.out.println(
                    "Arranging " + archives.size()
                            + " submission archive(s)...\n");
        }

        ArrangementPipeline pipeline = new ArrangementPipeline(config);

        ArrangementReport report = new ArrangementReport(System.out);

        List<Submission> results = new ArrayList<>();

        for (int i = 0; i < archives.size(); i++) {
            Submission submission = pipeline.process(archives.get(i));

            results.add(submission);

            report.printSubmission(
                    i + 1, archives.size(), submission);
        }

        List<Path> folders = listSubmissionFolders(submissionsDir, config.expectedFiles().keySet());
        for (Path folder : folders) {
            Submission submission = pipeline.processFolder(folder);
            results.add(submission);
            report.printSubmission(results.size(), archives.size() + folders.size(), submission);
        }

        report.printSummary(results);
        report.writeCsv(results, config.reportFile());

        System.out.println(
                "\nArranged submissions: "
                        + config.arrangedDir().toAbsolutePath());

        System.out.println(
                "Report saved to: "
                        + config.reportFile().toAbsolutePath());
    }

    private static List<Path> listSubmissionFolders(Path root, java.util.Set<String> questions)
            throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            return paths.filter(Files::isDirectory)
                    .filter(path -> !path.equals(root))
                    .filter(path -> hasQuestionFolder(path, questions))
                    .sorted()
                    .collect(Collectors.toList());
        }
    }

    private static boolean hasQuestionFolder(Path folder, java.util.Set<String> questions) {
        try (Stream<Path> children = Files.list(folder)) {
            return children.filter(Files::isDirectory).anyMatch(child -> questions.stream()
                    .anyMatch(question -> child.getFileName().toString().equalsIgnoreCase(question)));
        } catch (IOException e) {
            return false;
        }
    }

    // private static boolean hasZipFile(Path folder) {
    // try (Stream<Path> children = Files.list(folder)) {
    // return children.filter(Files::isRegularFile)
    // .anyMatch(child ->
    // child.getFileName().toString().toLowerCase().endsWith(".zip"));
    // } catch (IOException e) {
    // return false;
    // }
    // }

    private static List<Path> listArchives(Path dir)
            throws IOException {

        try (Stream<Path> files = Files.list(dir)) {
            return files
                    .filter(Files::isRegularFile)
                    .sorted()
                    .collect(Collectors.toList());
        }
    }
}
