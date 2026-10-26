package grading;

import java.util.*;

/*
 * Final marks for one student.
 *
 * username: student username
 * section: tutorial section, or UNASSIGNED_SECTION when unavailable
 * questions: per-question results in marking-scheme order
 * penalty: marks deducted for structural problems (never negative)
 * penaltyReasons: one line per deduction
 * flags: reasons a marker should review this student, empty if
 *                       none
 * details: student identity fields from source comments or the submission name
 */
public record StudentResult(
        String username,
        String section,
        List<QuestionResult> questions,
        double penalty,
        List<String> penaltyReasons,
        List<String> flags,
        StudentDetails details) {

    public static final String UNASSIGNED_SECTION = "Unassigned";

    public StudentResult {
        questions = List.copyOf(questions);
        penaltyReasons = List.copyOf(penaltyReasons);
        flags = List.copyOf(flags);
    }

    public StudentResult(String username, String section, List<QuestionResult> questions, double penalty,
            List<String> penaltyReasons, List<String> flags) {
        this(username, section, questions, penalty, penaltyReasons, flags, StudentDetails.EMPTY);
    }

    public StudentResult withDetails(StudentDetails studentDetails) {
        return new StudentResult(username, section, questions, penalty, penaltyReasons, flags, studentDetails);
    }

    /* Sum of question marks minus penalties, never below zero. */
    public double total() {
        DoubleSummaryStatistics marks = new DoubleSummaryStatistics();
        for (QuestionResult question : questions) {
            marks.accept(question.awarded());
        }
        return MarkMath.round(Math.max(0, marks.getSum() - penalty));
    }

    public double maxTotal() {
        DoubleSummaryStatistics marks = new DoubleSummaryStatistics();
        for (QuestionResult question : questions) {
            marks.accept(question.maxMarks());
        }
        return MarkMath.round(marks.getSum());
    }

    /* Total as a percentage of the maximum, 0..100. */
    public double percent() {
        double max = maxTotal();
        return max > 0 ? total() / max * 100.0 : 0;
    }

    public boolean needsReview() {
        return !flags.isEmpty();
    }

    public Optional<QuestionResult> question(String name) {
        for (QuestionResult question : questions) {
            if (question.question().equals(name)) {
                return Optional.of(question);
            }
        }
        return Optional.empty();
    }

    public Optional<PartResult> part(String name) {
        for (QuestionResult question : questions) {
            for (PartResult part : question.parts()) {
                if (part.part().equals(name)) {
                    return Optional.of(part);
                }
            }
        }
        return Optional.empty();
    }

    public List<PartResult> parts() {
        List<PartResult> result = new ArrayList<>();
        for (QuestionResult question : questions) {
            result.addAll(question.parts());
        }
        return List.copyOf(result);
    }
}
