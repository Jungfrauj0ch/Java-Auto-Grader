package pipeline;

import java.io.IOException;

/** AI-assisted with Codex: infrastructure failures retain both stage context and their cause. */
public final class PipelineException extends IOException {
    private static final long serialVersionUID = 1L;
    private final PipelineStage stage;
    PipelineException(PipelineStage stage, Throwable cause) {
        super(stage.displayName() + " failed: " + (cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage()), cause);
        this.stage = stage;
    }
    public PipelineStage stage() { return stage; }
}
