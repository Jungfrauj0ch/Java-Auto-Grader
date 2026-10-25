package grader;

import java.io.IOException;
import java.nio.file.Path;

import config.AppConfig;

/** Runs one Javelit upload in a separate JVM. */
public final class UploadedGradingJob {
    private UploadedGradingJob() {
    }

    // AI-assisted with Codex: connect uploaded files directly to the grading pipeline.
    public static void main(String[] args) {
        try {
            if (args.length != 4) {
                throw new IllegalArgumentException("An upload job requires config, submissions, testers and results paths.");
            }
            AppConfig config = AppConfig.load(Path.of(args[0]))
                    .with("submissions.dir", args[1])
                    .with("results.dir", args[3]);
            new GradingPipeline(config, Path.of(args[2])).run(new PipelineListener() {
                @Override
                public void stage(PipelineStage stage) {
                    System.out.println(stage.displayName());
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
        } catch (IOException | RuntimeException e) {
            System.err.println("Error: " + e.getMessage());
            System.exit(1);
        }
    }
}
