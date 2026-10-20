package ai;

import java.util.Locale;

/** Instructor-requested assistance; none of these tasks awards or changes marks. */
public enum AiTask {
    STUDENT_FEEDBACK("Student feedback", "student"),
    CLASS_REVIEW("Class review", "class"),
    TEST_IDEAS("Test ideas", "tests");

    private final String label;
    private final String option;
    AiTask(String label, String option) { this.label = label; this.option = option; }
    public String label() { return label; }
    public String option() { return option; }

    public static AiTask parse(String value) {
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "student" -> STUDENT_FEEDBACK;
            case "class" -> CLASS_REVIEW;
            case "tests" -> TEST_IDEAS;
            default -> throw new IllegalArgumentException("AI mode must be student, class or tests.");
        };
    }
}
