package grading;

import java.util.List;
import java.util.Optional;

/**
 * Final marks for one student.
 *
 * @param username       student username
 * @param section        tutorial section from the roster, or {@link Roster#UNASSIGNED}
 * @param questions      per-question results in marking-scheme order
 * @param penalty        marks deducted for structural problems (never negative)
 * @param penaltyReasons one line per deduction
 * @param flags          reasons a marker should review this student, empty if none
 */
public record StudentResult(
        String username,
        String section,
        List<QuestionResult> questions,
        double penalty,
        List<String> penaltyReasons,
        List<String> flags) {

    public StudentResult {
        questions = List.copyOf(questions);
        penaltyReasons = List.copyOf(penaltyReasons);
        flags = List.copyOf(flags);
    }

    /** Sum of question marks minus penalties, never below zero. */
    public double total() {
        double raw = questions.stream().mapToDouble(QuestionResult::awarded).sum();
        return MarkMath.round(Math.max(0, raw - penalty));
    }

    public double maxTotal() {
        return MarkMath.round(questions.stream().mapToDouble(QuestionResult::maxMarks).sum());
    }

    /** Total as a percentage of the maximum, 0..100. */
    public double percent() {
        double max = maxTotal();
        return max > 0 ? total() / max * 100.0 : 0;
    }

    public boolean needsReview() {
        return !flags.isEmpty();
    }

    public Optional<QuestionResult> question(String name) {
        return questions.stream().filter(q -> q.question().equals(name)).findFirst();
    }

    public Optional<PartResult> part(String name) {
        return parts().stream().filter(p -> p.part().equals(name)).findFirst();
    }

    public List<PartResult> parts() {
        return questions.stream().flatMap(q -> q.parts().stream()).toList();
    }
}
