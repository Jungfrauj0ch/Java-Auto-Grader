package pipeline;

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
 * roster.file=                          optional username,section CSV
 * compile.timeout.seconds=30
 * execution.threads=4                   students graded in parallel
 * execution.max.output.kb=512           cap on captured tester output
 * analytics.histogram.bins=10
 * analytics.pass.percent=50
 * </pre>
 */
public record GraderSettings(
        Path resultsDir,
        Path rosterFile,
        Duration runTimeout,
        Duration compileTimeout,
        int threads,
        int maxOutputBytes,
        ClassAnalytics.Settings analytics) {

    public static GraderSettings from(AppConfig config) {
        String roster = config.optional("roster.file", "");
        return new GraderSettings(
                Path.of(config.optional("results.dir", "output/results")),
                roster.isEmpty() ? null : Path.of(roster),
                Duration.ofSeconds(positiveInt(config, "tester.timeout.seconds", 3)),
                Duration.ofSeconds(positiveInt(config, "compile.timeout.seconds", 30)),
                positiveInt(config, "execution.threads", Math.min(4, Runtime.getRuntime().availableProcessors())),
                positiveInt(config, "execution.max.output.kb", 512) * 1024,
                new ClassAnalytics.Settings(
                        positiveInt(config, "analytics.histogram.bins", 10),
                        percent(config, "analytics.pass.percent", 50)));
    }

    private static int positiveInt(AppConfig config, String key, int fallback) {
        String value = config.optional(key, String.valueOf(fallback));
        try {
            int parsed = Integer.parseInt(value);
            if (parsed > 0) {
                return parsed;
            }
        } catch (NumberFormatException ignored) {
            // reported below
        }
        throw new IllegalStateException("Config value " + key + "=" + value + " must be a whole number above 0");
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
