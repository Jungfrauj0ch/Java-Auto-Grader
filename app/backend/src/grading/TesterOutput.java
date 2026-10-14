package grading;

import java.util.List;
import java.util.OptionalDouble;

/**
 * Structured view of a tester's standard output.
 *
 * @param testCases     test cases in the order they were printed
 * @param reportedScore score the tester printed on its last line, if it got that far
 */
public record TesterOutput(List<TestCaseResult> testCases, OptionalDouble reportedScore) {

    public TesterOutput {
        testCases = List.copyOf(testCases);
    }

    public long passedCount() {
        return testCases.stream().filter(TestCaseResult::passed).count();
    }

    /** True when the tester printed its final score, i.e. it ran to the end of {@code main}. */
    public boolean finished() {
        return reportedScore.isPresent();
    }
}
