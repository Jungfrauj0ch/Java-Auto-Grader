package grading;

import execution.ExecutionResult;

import java.util.List;

/**
 * Reads a score from tester output.
 * Testers print one "Passed" line per passing case and the total score as their last line.
 */
public class ScoreParser {

    private static final String PASSED_LINE = "Passed";

    public ScoreResult parse(ExecutionResult result) {
        // splits the output into lines, remove spaces at each end, drop blank lines
        List<String> lines = result.stdout().lines().map(String::trim).filter(l -> !l.isEmpty()).toList();
        // only trust the last line if the program finished
        if (!result.timedOut() && !lines.isEmpty()) {
            try {
                // if last line is not a number, the tester crashed before the end
                return new ScoreResult(Double.parseDouble(lines.get(lines.size() - 1)), true);
            } catch (NumberFormatException e) {
                // tester stopped before printing its total: fall back to counting passes
            }
        }
        // countes line that are exactly Passed. failed and failed -> exception lines arent't counted
        long passed = lines.stream().filter(PASSED_LINE::equals).count();
        return new ScoreResult(passed, false);
    }
}
