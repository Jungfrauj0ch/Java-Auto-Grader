package analytics;

import java.util.List;
import java.util.Map;

import grading.GradeStatus;

/**
 * Class performance on one question or sub-question.
 *
 * @param name           Q1, or Q1a for a sub-question
 * @param question       question the item belongs to (same as name for a question)
 * @param isPart         true for a sub-question
 * @param maxMarks       marks available
 * @param stats          distribution of marks awarded
 * @param facility       mean mark / max mark, 0..1 (classical difficulty index: higher is easier)
 * @param discrimination upper-27% facility minus lower-27% facility, -1..1: how well
 *                       the item separates strong students from weak ones (NaN under 2 students)
 * @param fullMarksRate  fraction of students with full marks
 * @param zeroRate       fraction of students with zero
 * @param statusCounts   how many sub-questions ended in each grade status (pooled over parts for a question)
 * @param testCases      per-test-case pass rates (pooled over parts for a question)
 */
public record ItemAnalytics(
        String name,
        String question,
        boolean isPart,
        double maxMarks,
        Statistics stats,
        double facility,
        double discrimination,
        double fullMarksRate,
        double zeroRate,
        Map<GradeStatus, Integer> statusCounts,
        List<TestCaseStat> testCases) {

    public ItemAnalytics {
        statusCounts = Map.copyOf(statusCounts);
        testCases = List.copyOf(testCases);
    }

    public String difficulty() {
        if (Double.isNaN(facility)) {
            return "-";
        }
        if (facility >= 0.85) {
            return "Easy";
        }
        if (facility >= 0.6) {
            return "Moderate";
        }
        return facility >= 0.35 ? "Hard" : "Very hard";
    }

    public String discriminationQuality() {
        if (Double.isNaN(discrimination)) {
            return "-";
        }
        if (discrimination >= 0.4) {
            return "Good";
        }
        if (discrimination >= 0.2) {
            return "Fair";
        }
        return discrimination >= 0 ? "Poor" : "Negative";
    }

    public int count(GradeStatus status) {
        return statusCounts.getOrDefault(status, 0);
    }
}
