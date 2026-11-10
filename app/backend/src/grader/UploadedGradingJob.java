package grader;

import java.io.IOException;
import java.nio.file.Path;

import config.AppConfig;
import analytics.Statistics;
import marking.GradingRun;
import marking.StudentResult;
import java.util.Locale;

/* Runs one Javelit upload in a separate JVM. */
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
            ProgressFile progressFile = ProgressFile.fromSystemProperty();
            var result = new GradingPipeline(config, Path.of(args[2])).run(new PipelineListener() {
                private PipelineStage stage = PipelineStage.PREPARING;
                private int submissions;

                @Override
                public void stage(PipelineStage next) {
                    stage = next;
                    if (progressFile == null) {
                        return;
                    }
                    // Testing reports students; show the count from the start rather than a stage name.
                    if (next == PipelineStage.TESTING && submissions > 0) {
                        progressFile.write(0, submissions, "Grading students");
                    } else {
                        progressFile.write(0, 0, next.displayName());
                    }
                }

                // Counts submissions while arranging. While testing it counts tester runs, so students
                // are reported by graded() instead.
                @Override
                public void progress(int done, int total, String message) {
                    if (progressFile != null && stage == PipelineStage.ARRANGING) {
                        submissions = total;
                        progressFile.write(done, total, "Unpacking submissions");
                    }
                }

                @Override
                public void graded(StudentResult student, int done, int total) {
                    if (progressFile != null) {
                        progressFile.write(done, total, "Grading students");
                    }
                }

                @Override
                public void log(String message) {
                    System.out.println(message);
                }

                @Override
                public void warn(String message) {
                    System.out.println("Warning: " + message);
                }
            });

            printSummary(result.run(), result.settings().passPercent());
        } catch (IOException | RuntimeException e) {
            System.err.println("Error: " + e.getMessage());
            System.exit(1);
        }
    }

    /** Keep the backend log focused on the same summary shown in the dashboard. */
    private static void printSummary(GradingRun run, double benchmark) {
        var assessable = run.students().stream().filter(student -> student.maxTotal() > 0).toList();
        Statistics percentages = Statistics.of(assessable.stream().map(StudentResult::percent).toList());
        Statistics totals = Statistics.of(assessable.stream().map(StudentResult::total).toList());
        System.out.println("\nClass summary");
        System.out.println("Students: " + run.students().size());
        if (percentages.isEmpty()) {
            System.out.println("No available marks for a class summary.");
            return;
        }
        long passed = assessable.stream().filter(student -> student.percent() >= benchmark).count();
        System.out.printf(Locale.ROOT, "Class average: %.2f%%%n", percentages.mean());
        System.out.printf(Locale.ROOT, "Median: %.2f%%%n", percentages.median());
        System.out.printf(Locale.ROOT, "Minimum score: %.2f%n", totals.min());
        System.out.printf(Locale.ROOT, "Maximum score: %.2f%n", totals.max());
        System.out.printf(Locale.ROOT, "Meet benchmark: %d out of %d (at least %.1f%%)%n",
                passed, assessable.size(), benchmark);
    }
}
