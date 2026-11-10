package plagiarism;

import java.nio.file.*;

import config.AppConfig;

// AI-generated (Claude Code): reads and validates the plagiarism.* settings.
/**
 * The {@code plagiarism.*} settings.
 *
 * @param outputDir   where report folders are written
 * @param kgram       tokens per fingerprint; smaller finds shorter matches but more noise
 * @param window      winnowing window; any shared run of {@code kgram + window - 1} tokens is found
 * @param threshold   similarity percentage at or above which a pair is flagged
 * @param minTokens   answers where the student wrote fewer tokens than this, not counting starter code,
 *                    are not compared, so unattempted work is not "100% similar"
 * @param top         pairs listed per question even when below the threshold
 * @param templateDir starter code with one folder per question, ignored in every student; null for none
 */
public record PlagiarismSettings(Path outputDir, int kgram, int window, double threshold, int minTokens,
        int top, Path templateDir) {

    // AI-generated (Claude Code): applies defaults and rejects thresholds outside 0 to 100.
    public static PlagiarismSettings from(AppConfig config) {
        String thresholdText = config.optional("plagiarism.threshold", "60");
        double threshold;
        try {
            threshold = Double.parseDouble(thresholdText);
        } catch (NumberFormatException e) {
            threshold = Double.NaN;
        }
        if (!(threshold >= 0 && threshold <= 100)) {
            throw new IllegalStateException(
                    "Config value 'plagiarism.threshold' must be a percentage from 0 to 100, but was: " + thresholdText);
        }
        return new PlagiarismSettings(
                Path.of(config.optional("plagiarism.dir", "output/plagiarism")),
                config.positiveInt("plagiarism.kgram", 12),
                config.positiveInt("plagiarism.window", 8),
                threshold,
                config.positiveInt("plagiarism.min.tokens", 50),
                config.positiveInt("plagiarism.top", 20),
                templateDir(config));
    }

    // AI-generated (Claude Code): uses the configured starter folder, else the placeholder folder, or none.
    /** {@code plagiarism.template.dir}, else the placeholder folder next to the testers when it exists; "none" turns it off. */
    private static Path templateDir(AppConfig config) {
        String configured = config.optional("plagiarism.template.dir", "");
        if (configured.equalsIgnoreCase("none")) {
            return null;
        }
        if (!configured.isEmpty()) {
            return Path.of(configured);
        }
        try {
            Path placeholder = config.testerSearchDir().resolve(config.placeholderFolder());
            return Files.isDirectory(placeholder) ? placeholder : null;
        } catch (IllegalStateException missingKeys) {
            return null;
        }
    }
}
