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
        DoubleSummaryStatistics marks = new DoubleSummaryStatistics();
        for (PartResult part : parts) {
            marks.accept(part.awarded());
        }
        return MarkMath.round(marks.getSum() * weight);
    }

    public double maxMarks() {
        DoubleSummaryStatistics marks = new DoubleSummaryStatistics();
        for (PartResult part : parts) {
            marks.accept(part.maxMarks());
        }
        return MarkMath.round(marks.getSum() * weight);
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
