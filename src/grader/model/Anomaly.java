package grader.model;

public record Anomaly(AnomalyType type, String detail, boolean autoFixed) {
}
