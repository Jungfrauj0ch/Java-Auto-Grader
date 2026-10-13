package execution;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Validation shared by configured and directly constructed tester executors. */
public final class JavaHeapSize {
    private static final Pattern SIZE = Pattern.compile("([1-9][0-9]*)([kKmMgG]?)");

    private JavaHeapSize() {
    }

    // AI-assisted with Codex: reject invalid JVM heap values before grading starts.
    public static String validate(String value) {
        String normalized = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        Matcher match = SIZE.matcher(normalized);
        try {
            if (match.matches()) {
                long multiplier = switch (match.group(2)) {
                    case "k" -> 1024L;
                    case "m" -> 1024L * 1024;
                    case "g" -> 1024L * 1024 * 1024;
                    default -> 1L;
                };
                long bytes = Math.multiplyExact(Long.parseLong(match.group(1)), multiplier);
                if (bytes >= 2L * 1024 * 1024 && bytes % 1024 == 0) {
                    return normalized;
                }
            }
        } catch (ArithmeticException | NumberFormatException ignored) {
            // Report the same useful error for malformed and overflowing values.
        }
        throw new IllegalArgumentException(
                "tester.max.heap must be a positive JVM heap size of at least 2 MiB"
                + " in whole KiB, for example 256m; was: " + value);
    }
}
