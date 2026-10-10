// package autograder;

// import java.io.File;
// import java.nio.file.Path;
// import java.nio.file.Paths;

// public class Main {

//     public static void main(String[] args) {

//         // File submissions = new File(
//         // "Java-Auto-Grader-OOP\\data\\unzipped-student-sub");

//         // File testers = new File(
//         // "Java-Auto-Grader-OOP\\data\\Tester-Files");

//         Path submissions = Paths.get("data", "unzipped-student-sub");
//         Path testers = Paths.get("data", "Tester-Files");

//         testers = FileChecker.findTesterFolder(Paths.get("data"));

//         if (testers == null) {
//             System.out.println("Tester-Files folder not found.");
//             return;
//         }

//         for (File student : submissions.toFile().listFiles()) {

//             if (!student.isDirectory())
//                 continue;

//             System.out.println("\n===== " + student.getName() + " =====");

//             TesterRunner.testStudent(
//                     student.getPath(),
//                     testers.toFile().getPath());
//         }
//     }
// }

package autograder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import arrange.ArrangementPipeline;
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

        // Step 1: Arrange student submission archives.
        arrangeSubmissions(config);

        // Step 2: Locate the tester files.
        Path dataDir = Paths.get("data");
        Path testers = FileChecker.findTesterFolder(dataDir);

        if (testers == null || !Files.isDirectory(testers)) {
            throw new IOException(
                    "Tester-Files folder not found in: "
                            + dataDir.toAbsolutePath());
        }

        // Step 3: Run testers against arranged submissions.
        Path submissions = config.arrangedDir();

        if (!Files.isDirectory(submissions)) {
            throw new IOException(
                    "Arranged submissions folder not found: "
                            + submissions.toAbsolutePath());
        }

        File[] students = submissions.toFile().listFiles();

        if (students == null) {
            throw new IOException(
                    "Cannot read submissions folder: "
                            + submissions.toAbsolutePath());
        }

        for (File student : students) {
            if (!student.isDirectory()) {
                continue;
            }

            System.out.println(
                    "\n===== Grading "
                            + student.getName() + " =====");

            TesterRunner.testStudent(
                    student.getAbsolutePath(),
                    testers.toAbsolutePath().toString());
        }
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
            return;
        }

        System.out.println(
                "Arranging " + archives.size()
                        + " submission(s)...\n");

        ArrangementPipeline pipeline = new ArrangementPipeline(config);

        ArrangementReport report = new ArrangementReport(System.out);

        List<Submission> results = new ArrayList<>();

        for (int i = 0; i < archives.size(); i++) {
            Submission submission = pipeline.process(archives.get(i));

            results.add(submission);

            report.printSubmission(
                    i + 1, archives.size(), submission);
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
