package pipeline;

import grading.GradingRun;
import java.io.IOException;
import java.nio.file.Path;

/** AI-assisted with Codex: the controller publishes through this small, testable boundary. */
@FunctionalInterface
public interface RunPersistence {
    /** Returns the completed run directory; throws if publication failed. */
    Path save(GradingRun run, Path arrangementReport) throws IOException;
}
