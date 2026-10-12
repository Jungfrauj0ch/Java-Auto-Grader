package grading;

/**
 * One test case as reported by a tester.
 *
 * @param number      test number printed by the tester ("Test 3: ...")
 * @param description call under test, e.g. {@code getIsogramWords([alice, ben])}
 * @param expected    expected value, empty if the tester did not print one
 * @param actual      value the student's code returned, empty if not printed
 * @param outcome     verdict
 * @param detail      extra text after the verdict, e.g. "Expecting a Data Exception"
 */
public record TestCaseResult(
        int number,
        String description,
        String expected,
        String actual,
        TestOutcome outcome,
        String detail) {

    public TestCaseResult {
        description = description == null ? "" : description;
        expected = expected == null ? "" : expected;
        actual = actual == null ? "" : actual;
        detail = detail == null ? "" : detail;
    }

    public boolean passed() {
        return outcome == TestOutcome.PASSED;
    }

    static TestCaseResult notRun(int number, String detail) {
        return new TestCaseResult(number, "", "", "", TestOutcome.NOT_RUN, detail);
    }
}
