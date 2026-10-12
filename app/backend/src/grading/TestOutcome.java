package grading;

/** Verdict for one test case inside a tester. */
public enum TestOutcome {
    PASSED("Passed"),
    FAILED("Failed"),
    EXCEPTION("Exception"),
    NOT_RUN("Not run");

    private final String label;

    TestOutcome(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
