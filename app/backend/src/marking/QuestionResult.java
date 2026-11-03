package marking;

import java.util.List;

/**
 * Marks for one question, the weighted sum of its parts (Q1 = Q1a + Q1b).
 *
 * question: question name
 * weight: multiplier applied to every part, 1 unless configured
 * parts: sub-question results in tester order
 */
public record QuestionResult(String question, double weight, List<PartResult> parts) {

    public QuestionResult {
        parts = List.copyOf(parts);
    }

    public double awarded() {
        double partMarks = parts.stream().mapToDouble(PartResult::awarded).sum();
        return MarkMath.round(partMarks * weight);
    }

    public double maxMarks() {
        double maximumMarks = parts.stream().mapToDouble(PartResult::maxMarks).sum();
        return MarkMath.round(maximumMarks * weight);
    }

    public double fraction() {
        double max = maxMarks();
        return max > 0 ? awarded() / max : 0;
    }
}
