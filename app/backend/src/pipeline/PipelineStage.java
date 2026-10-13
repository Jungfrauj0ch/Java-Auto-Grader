package pipeline;

/** AI-assisted with Codex: stable lifecycle stages shared by CLI, GUI and controller tests. */
public enum PipelineStage {
    PREPARING("Preparing inputs"), ARRANGING("Arranging submissions"), TESTING("Running testers"),
    SAVING("Saving results"), COMPLETED("Grading completed"), CANCELLED("Grading cancelled"), FAILED("Grading failed");

    private final String displayName;
    PipelineStage(String displayName) { this.displayName = displayName; }
    public String displayName() { return displayName; }
    public boolean terminal() { return this == COMPLETED || this == CANCELLED || this == FAILED; }
}
