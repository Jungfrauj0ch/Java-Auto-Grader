package grading;

import java.nio.file.Path;

/**
 * What the grading engine knows about one tester before any student is run.
 *
 * @param testerName tester class name, e.g. {@code Q1aTester}
 * @param part       sub-question it grades, e.g. {@code Q1a}
 * @param question   question the part belongs to, e.g. {@code Q1}
 * @param testerFile tester source file
 * @param testCount  number of test cases found in the source (0 if unknown)
 * @param maxMarks   marks available, from the source or a config override (NaN if unknown)
 */
public record TesterSpec(
        String testerName,
        String part,
        String question,
        Path testerFile,
        int testCount,
        double maxMarks) {

    /** Marks one passed test case is worth, assuming every test carries equal weight. */
    public double marksPerTest() {
        return testCount > 0 && !Double.isNaN(maxMarks) ? maxMarks / testCount : 1.0;
    }

    TesterSpec withMaxMarks(double marks) {
        return new TesterSpec(testerName, part, question, testerFile, testCount, marks);
    }
}
