package grading;

import java.util.*;
import execution.ExecutionResult;


/**
 * Reads a score from tester output.
 * Testers print one "Passed" line per passing case and the total score as their last line.
 */
public class ScoreParser {

    public record ScoreResult(double score, boolean complete) { }

    private static final String PASSED_LINE = "Passed";

    public ScoreResult parse(ExecutionResult result) {
        List<String> lines = nonBlankLines(result.stdout());
        // Only trust the last line if the program finished.
        if (!result.timedOut()) {
            OptionalDouble total = lastLineScore(lines);
            if (total.isPresent()) {
                return new ScoreResult(total.getAsDouble(), true);
            }
        }
        // The tester stopped before printing its total: fall back to counting passes.
        return new ScoreResult(countPassed(lines), false);
    }

    /** Splits output into trimmed lines and drops blank ones. */
    private static List<String> nonBlankLines(String output) {
        List<String> result = new ArrayList<>();
        for (String line : output.split("\\r\\n|\\r|\\n")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                result.add(trimmed);
            }
        }
        return result;
    }

    /** The total printed on the last line, or empty if the tester crashed before printing it. */
    private static OptionalDouble lastLineScore(List<String> lines) {
        if (lines.isEmpty()) {
            return OptionalDouble.empty();
        }
        try {
            return OptionalDouble.of(Double.parseDouble(lines.get(lines.size() - 1)));
        } catch (NumberFormatException e) {
            return OptionalDouble.empty();
        }
    }

    /** Counts lines that are exactly "Passed"; failure lines are not counted. */
    private static long countPassed(List<String> lines) {
        long passed = 0;
        for (String line : lines) {
            if (PASSED_LINE.equals(line)) {
                passed++;
            }
        }
        return passed;
    }
}
