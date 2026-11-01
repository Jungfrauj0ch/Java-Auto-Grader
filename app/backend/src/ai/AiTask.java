package ai;

import java.util.Locale;
import java.util.List;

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

    /** Test ideas remains readable in saved history, but is no longer offered for new reviews. */
    public static List<AiTask> available() { return List.of(CLASS_REVIEW, STUDENT_FEEDBACK); }

    public static AiTask parse(String value) {
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "student" -> STUDENT_FEEDBACK;
            case "class" -> CLASS_REVIEW;
            case "tests" -> TEST_IDEAS;
            default -> throw new IllegalArgumentException("AI mode must be student, class or tests.");
        };
    }
}
