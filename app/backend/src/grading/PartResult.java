package grading;

import java.util.*;


/**
 * Marks for one sub-question (one tester), e.g. Q1a.
 *
 * @param part       sub-question, e.g. {@code Q1a}
 * @param question   question it belongs to, e.g. {@code Q1}
 * @param testerName tester that produced it
 * @param maxMarks   marks available
 * @param awarded    marks given, already clamped to [0, maxMarks]
 * @param status     how it was graded
 * @param testCases  every test case, including ones that never ran
 * @param remarks    human-readable notes explaining the mark
 * @param rawOutput  tester output kept for review (may be truncated)
 */
public record PartResult(
        String part,
        String question,
        String testerName,
        double maxMarks,
        double awarded,
        GradeStatus status,
        List<TestCaseResult> testCases,
        List<String> remarks,
        String rawOutput) {

    public PartResult {
        testCases = List.copyOf(testCases);
        remarks = List.copyOf(remarks);
        rawOutput = rawOutput == null ? "" : rawOutput;
    }

    public long passedTests() {
        long passed = 0;
        for (TestCaseResult test : testCases) {
            if (test.passed()) {
                passed++;
            }
        }
        return passed;
    }

    public int totalTests() {
        return testCases.size();
    }

    /** Fraction of the available marks earned, 0..1. */
    public double fraction() {
        return maxMarks > 0 ? awarded / maxMarks : 0;
    }
}
