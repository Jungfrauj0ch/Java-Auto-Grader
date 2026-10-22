package grading;

import java.util.*;


/**
 * Marks for one question, the weighted sum of its parts (Q1 = Q1a + Q1b).
 *
 * @param question question name
 * @param weight   multiplier applied to every part, 1 unless configured
 * @param parts    sub-question results in tester order
 */
public record QuestionResult(String question, double weight, List<PartResult> parts) {

    public QuestionResult {
        parts = List.copyOf(parts);
    }

    public double awarded() {
        return MarkMath.round(parts.stream().mapToDouble(PartResult::awarded).sum() * weight);
    }

    public double maxMarks() {
        return MarkMath.round(parts.stream().mapToDouble(PartResult::maxMarks).sum() * weight);
    }

    public double fraction() {
        double max = maxMarks();
        return max > 0 ? awarded() / max : 0;
    }

    /** True if any part could not be graded normally. */
    public boolean hasProblem() {
        for (PartResult part : parts) {
            if (part.status().isProblem()) {
                return true;
            }
        }
        return false;
    }
}
