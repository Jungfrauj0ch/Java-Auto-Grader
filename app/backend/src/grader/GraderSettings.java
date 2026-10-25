package grader;

import java.util.*;
import java.nio.file.Path;
import java.time.Duration;

import analytics.ClassAnalytics;
import config.AppConfig;

/*
 * Settings for the grading, execution and analytics stages, read from the same
 * properties file as the arrangement settings. Every key has a default so older
 * config files keep working.
 *
 *
 * results.dir=output/results            where graded runs are saved
 * compile.timeout.seconds=30
 * execution.threads=4                   students graded in parallel
 * tester.max.output.bytes=524288        cap per captured stream; legacy execution.max.output.kb fallback
 * analytics.histogram.bins=10
 * analytics.pass.percent=50
 *
 */
public record GraderSettings(
        Path resultsDir,
        Duration runTimeout,
        Duration compileTimeout,
        int threads,
        int maxOutputBytes,
        ClassAnalytics.Settings analytics) {


    public static GraderSettings from(AppConfig config) {
        return new GraderSettings(
                Path.of(config.optional("results.dir", "output/results")),
                Duration.ofSeconds(config.testerTimeoutSeconds()),
                Duration.ofSeconds(config.compileTimeoutSeconds()),
                config.positiveInt("execution.threads", Math.min(4, Runtime.getRuntime().availableProcessors())),
                config.maxOutputBytes(),
                new ClassAnalytics.Settings(
                        config.positiveInt("analytics.histogram.bins", 10),
                        percent(config, "analytics.pass.percent", 50)));
    }

    private static double percent(AppConfig config, String key, double fallback) {
        String value = config.optional(key, String.valueOf(fallback));
        try {
            double parsed = Double.parseDouble(value);
            if (parsed >= 0 && parsed <= 100) {
                return parsed;
            }
        } catch (NumberFormatException ignored) {
            // reported below
        }
        throw new IllegalStateException("Config value " + key + "=" + value + " must be a percentage 0-100");
    }
}
