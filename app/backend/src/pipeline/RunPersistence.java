package pipeline;

import grading.GradingRun;
import java.io.IOException;
import java.nio.file.Path;
import report.diagnostics.RunDiagnostics;

/** AI-assisted with Codex: the controller publishes through this small, testable boundary. */
@FunctionalInterface
public interface RunPersistence {
    /** Returns the completed run directory; throws if publication failed. */
    Path save(GradingRun run, Path arrangementReport) throws IOException;

    /** Additive boundary: legacy injected stores still work; production overrides to publish diagnostics. */
    default Path save(GradingRun run, Path arrangementReport, RunDiagnostics diagnostics) throws IOException {
        return save(run, arrangementReport);
    }
}
