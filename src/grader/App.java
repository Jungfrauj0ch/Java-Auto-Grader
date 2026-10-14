package grader;

import grader.arrange.ArrangementPipeline;
import grader.config.AppConfig;
import grader.model.Submission;
import grader.report.ArrangementReport;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

public class App {

    private static final String DEFAULT_CONFIG = "config/app.properties";

    public static void main(String[] args) {
        Path configFile = Path.of(args.length > 0 ? args[0] : DEFAULT_CONFIG);
        AppConfig config;
        try {
            config = AppConfig.load(configFile);
        } catch (IOException e) {
            System.err.println("Cannot read config file '" + configFile.toAbsolutePath() + "': " + e.getMessage());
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

    private static void run(AppConfig config) throws IOException {
        Path submissionsDir = config.submissionsDir();
        if (!Files.isDirectory(submissionsDir)) {
            throw new IOException("Submissions folder not found: " + submissionsDir.toAbsolutePath());
        }
        List<Path> archives = listArchives(submissionsDir);
        if (archives.isEmpty()) {
            System.out.println("No submissions found in " + submissionsDir.toAbsolutePath());
            return;
        }

        System.out.println("Arranging " + archives.size() + " submission(s) from " + submissionsDir + "\n");
        ArrangementPipeline pipeline = new ArrangementPipeline(config);
        ArrangementReport report = new ArrangementReport(System.out);
        List<Submission> results = new ArrayList<>();
        for (int i = 0; i < archives.size(); i++) {
            Submission submission = pipeline.process(archives.get(i));
            results.add(submission);
            report.printSubmission(i + 1, archives.size(), submission);
        }

        report.printSummary(results);
        report.writeCsv(results, config.reportFile());
        System.out.println("\nArranged submissions: " + config.arrangedDir().toAbsolutePath());
        System.out.println("Report saved to:      " + config.reportFile().toAbsolutePath());
    }

    private static List<Path> listArchives(Path dir) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(Files::isRegularFile).sorted().toList();
        }
    }
}
