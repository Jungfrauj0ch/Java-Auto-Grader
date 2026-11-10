package plagiarism;

import java.io.IOException;
import java.nio.file.*;

import config.AppConfig;
import filesystem.FileTree;

// AI-generated (Claude Code): runs a plagiarism check in a separate JVM for the Javelit interface.
/*
 * Runs one plagiarism check in a separate JVM for the Javelit interface.
 * Arguments: config file, arranged folder. The last line printed is "Report: <folder>".
 */
public final class PlagiarismJob {

    public static final String REPORT_PREFIX = "Report: ";

    private PlagiarismJob() {
    }

    // AI-generated (Claude Code): loads config, runs the check, writes the report and prints its folder.
    public static void main(String[] args) {
        try {
            if (args.length != 2) {
                throw new IllegalArgumentException("A plagiarism job requires config and arranged folder paths.");
            }
            AppConfig config = AppConfig.load(Path.of(args[0]));
            PlagiarismSettings settings = PlagiarismSettings.from(config);
            Path arranged = studentsFolder(Path.of(args[1]));

            SimilarityReport report = new SimilarityChecker(settings, config.testerSuffix())
                    .check(arranged, config.questions());
            for (String question : report.questions()) {
                System.out.println(question + ": " + report.compared().get(question) + " answer(s) compared, "
                        + report.skipped().get(question) + " missing or too short");
            }
            System.out.println("Flagged pairs: " + report.flaggedCount());

            Path folder = new HtmlReportWriter().write(report, settings.outputDir());
            System.out.println(REPORT_PREFIX + folder.toAbsolutePath());
        } catch (IOException | RuntimeException e) {
            System.err.println("Error: " + e.getMessage());
            System.exit(1);
        }
    }

    // AI-generated (Claude Code): accepts a run folder or its parent and picks the newest run.
    /**
     * The grading pipeline arranges into {@code <arranged.dir>/run-<id>/<username>}. Accept either that
     * outer folder (and pick its newest run) or a folder of students directly.
     */
    private static Path studentsFolder(Path arranged) throws IOException {
        if (!Files.isDirectory(arranged)) {
            throw new IOException("Arranged submissions folder not found: " + arranged.toAbsolutePath());
        }
        Path newestRun = null;
        long newestTime = Long.MIN_VALUE;
        for (Path child : FileTree.list(arranged)) {
            if (Files.isDirectory(child) && child.getFileName().toString().startsWith("run-")) {
                long modified = Files.getLastModifiedTime(child).toMillis();
                if (modified > newestTime) {
                    newestRun = child;
                    newestTime = modified;
                }
            }
        }
        return newestRun != null ? newestRun : arranged;
    }
}
