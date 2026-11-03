package marking;

/*
 * One test case as reported by a tester.
 *
 * number: test number printed by the tester ("Test 3: ...")
 * description: call under test, e.g. getIsogramWords([alice, ben])
 * expected: expected value, empty if the tester did not print one
 * actual: value the student's code returned, empty if not printed
 * outcome: verdict
 * detail: extra text after the verdict, e.g. "Expecting a Data Exception"
 */
public record TestCaseResult(
        int number,
        String description,
        String expected,
        String actual,
        Outcome outcome,
        String detail) {

    /** Verdict for one test case inside a tester. */
    public enum Outcome {
        PASSED, FAILED, EXCEPTION, NOT_RUN
    }

    public TestCaseResult {
        description = description == null ? "" : description;
        expected = expected == null ? "" : expected;
        actual = actual == null ? "" : actual;
        detail = detail == null ? "" : detail;
    }

    public boolean passed() {
        return outcome == Outcome.PASSED;
    }

    static TestCaseResult notRun(int number, String detail) {
        return new TestCaseResult(number, "", "", "", Outcome.NOT_RUN, detail);
    }
}
