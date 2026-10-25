package grader;

import java.io.IOException;
import java.nio.file.Path;

import config.AppConfig;

/** Runs one Javelit upload in a separate JVM. */
public final class UploadedGradingJob {
    private UploadedGradingJob() {
    }

    // Connect uploaded files directly to the grading pipeline.
    public static void main(String[] args) {
        try {
            if (args.length != 4) {
                throw new IllegalArgumentException("An upload job requires config, submissions, testers and results paths.");
            }
            Path runFolder = Path.of(args[3]).toAbsolutePath().getParent();
            AppConfig config = AppConfig.load(Path.of(args[0]))
                    .with(java.util.Map.of(
                            "submissions.dir", args[1],
                            "results.dir", args[3],
                            "work.dir", runFolder.resolve("work").toString(),
                            "arranged.dir", runFolder.resolve("arranged").toString()));
            var result = new GradingPipeline(config, Path.of(args[2])).run(new PipelineListener() {
                @Override
                public void log(String message) {
                    System.out.println(message);
                }

                @Override
                public void warn(String message) {
                    System.out.println("Warning: " + message);
                }
            });

            var summary = analytics.ClassAnalytics.compute(result.run().students(), null, result.settings().analytics());
            var totals = summary.totals();
            System.out.println("\nClass summary");
            System.out.println("Students: " + summary.size());
            System.out.printf(java.util.Locale.ROOT, "Mean: %.2f / %.2f (%.1f%%)%n",
                    totals.mean(), summary.maxTotal(), summary.percents().mean());
            System.out.printf(java.util.Locale.ROOT, "Median: %.2f / %.2f (%.1f%%)%n",
                    totals.median(), summary.maxTotal(), summary.percents().median());
            System.out.printf(java.util.Locale.ROOT, "Standard deviation: %.2f%n", totals.stdDev());
            System.out.printf(java.util.Locale.ROOT, "Range: %.2f - %.2f%n", totals.min(), totals.max());
            System.out.printf(java.util.Locale.ROOT, "Lower / upper quartile: %.2f / %.2f%n", totals.q1(), totals.q3());
            System.out.printf(java.util.Locale.ROOT, "Pass rate: %.1f%% (pass mark: %.1f%%)%n",
                    summary.passRate() * 100, summary.settings().passPercent());
            System.out.println("Needs review: " + summary.needingReview().size());

            System.out.println("\nQuestion averages");
            for (var question : summary.questions()) {
                System.out.printf(java.util.Locale.ROOT, "%s: %.2f / %.2f (%s)%n",
                        question.name(), question.stats().mean(), question.maxMarks(), question.difficulty());
            }
        } catch (IOException | RuntimeException e) {
            System.err.println("Error: " + e.getMessage());
            System.exit(1);
        }
    }
}
