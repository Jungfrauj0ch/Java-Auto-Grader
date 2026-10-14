package analytics;

import grading.StudentResult;

/**
 * Where one student sits in the class.
 *
 * @param student        the student's result
 * @param rank           1 = top; tied totals share a rank (1, 2, 2, 4)
 * @param percentileRank share of the class scoring below, counting half of ties, 0..100
 * @param zScore         standard deviations from the class mean
 */
public record StudentStanding(StudentResult student, int rank, double percentileRank, double zScore) {
}
