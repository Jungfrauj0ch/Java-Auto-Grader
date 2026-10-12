package analytics;

/**
 * How the class did on one test case of one tester.
 *
 * @param part        sub-question, e.g. Q2a
 * @param number      test number within the tester
 * @param description call under test, as printed by the tester
 * @param attempts    students whose code reached a verdict on this test
 * @param passed      students who passed it
 */
public record TestCaseStat(String part, int number, String description, int attempts, int passed) {

    /** Fraction of attempts that passed, NaN when nobody reached the test. */
    public double passRate() {
        return attempts == 0 ? Double.NaN : (double) passed / attempts;
    }

    public String label() {
        return part + " test " + number;
    }
}
