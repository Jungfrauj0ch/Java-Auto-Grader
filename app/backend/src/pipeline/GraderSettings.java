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
 * tester.max.output.bytes=524288        cap per captured stream; legacy execution.max.output.kb fallback
 * tester.max.heap=256m                  maximum heap for a tester JVM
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
        String maxHeap,
        ClassAnalytics.Settings analytics) {

    /** Compatibility for callers that use the original default tester heap. */
    public GraderSettings(Path resultsDir, Path rosterFile, Duration runTimeout, Duration compileTimeout,
            int threads, int maxOutputBytes, ClassAnalytics.Settings analytics) {
        this(resultsDir, rosterFile, runTimeout, compileTimeout, threads, maxOutputBytes, "256m", analytics);
    }

    // AI-assisted with Codex: share execution limits across the controller and legacy configuration API.
    public static GraderSettings from(AppConfig config) {
        String roster = config.optional("roster.file", "");
        return new GraderSettings(
                Path.of(config.optional("results.dir", "output/results")),
                roster.isEmpty() ? null : Path.of(roster),
                Duration.ofSeconds(config.testerTimeoutSeconds()),
                Duration.ofSeconds(config.compileTimeoutSeconds()),
                positiveInt(config, "execution.threads", Math.min(4, Runtime.getRuntime().availableProcessors())),
                config.maxOutputBytes(),
                config.testerMaxHeap(),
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
