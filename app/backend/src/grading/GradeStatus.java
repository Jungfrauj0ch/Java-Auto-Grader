package grading;

/** How a sub-question was graded. The first three mean the tester ran normally. */
public enum GradeStatus {
    FULL_MARKS("Full marks", false),
    PARTIAL("Partial", false),
    ZERO("Zero", false),
    TIMEOUT("Timed out", true),
    RUNTIME_ERROR("Runtime error", true),
    COMPILE_ERROR("Compile error", true),
    MISSING("Missing", true),
    NOT_GRADED("Not graded", true);

    private final String label;
    private final boolean problem;

    GradeStatus(String label, boolean problem) {
        this.label = label;
        this.problem = problem;
    }

    public String label() {
        return label;
    }

    /** True when the tester could not grade the part normally and a human may want to look. */
    public boolean isProblem() {
        return problem;
    }

    /** Status for a tester that finished and reported {@code awarded} out of {@code max}. */
    static GradeStatus forScore(double awarded, double max) {
        if (awarded <= MarkMath.EPSILON) {
            return ZERO;
        }
        return awarded >= max - MarkMath.EPSILON ? FULL_MARKS : PARTIAL;
    }
}
