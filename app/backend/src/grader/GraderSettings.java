package grader;

import java.util.*;
import java.nio.file.Path;
import java.time.Duration;

import analytics.ClassAnalytics;
import config.AppConfig;

/**
 * Settings for the grading, execution and analytics stages, read from the same
 * properties file as the arrangement settings. Every key has a default so older
 * config files keep working.
 *
 * <pre>
 * results.dir=output/results            where graded runs are saved
 * compile.timeout.seconds=30
 * execution.threads=4                   students graded in parallel
 * analytics.pass.percent=50
 * </pre>
 */
public record GraderSettings(
        Path resultsDir,
        Duration runTimeout,
        Duration compileTimeout,
        int threads,
        ClassAnalytics.Settings analytics) {

    public static GraderSettings from(AppConfig config) {
        String configuredPassPercent = config.optional("analytics.pass.percent", "50");
        double passPercent = Double.NaN;
        try {
            passPercent = Double.parseDouble(configuredPassPercent);
        } catch (NumberFormatException ignored) {
            // Invalid and out-of-range values share the message below.
        }
        if (!(passPercent >= 0 && passPercent <= 100)) {
            throw new IllegalStateException("Config value analytics.pass.percent=" + configuredPassPercent
                    + " must be a percentage 0-100");
        }
        return new GraderSettings(
                Path.of(config.optional("results.dir", "output/results")),
                Duration.ofSeconds(config.testerTimeoutSeconds()),
                Duration.ofSeconds(config.compileTimeoutSeconds()),
                config.positiveInt("execution.threads", Math.min(4, Runtime.getRuntime().availableProcessors())),
                new ClassAnalytics.Settings(passPercent));
    }
}
