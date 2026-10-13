package grading;

/** A tester's score, and whether it is complete or only counts the cases that ran before a timeout or crash. */
public record ScoreResult(double score, boolean complete) {
}
